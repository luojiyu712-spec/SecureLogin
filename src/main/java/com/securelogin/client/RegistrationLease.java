package com.securelogin.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** Optional crash cleanup for a single enrollment. Never lock the actual key file.
 * Creation, inspection and removal run under the server directory's existing lock. */
final class RegistrationLease implements AutoCloseable {
    private static final String UUID_TEXT = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern NAME = Pattern.compile(
            "(" + UUID_TEXT + ")\\.device\\." + UUID_TEXT + "\\.registering\\.lock");
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_RECORDS = 16;
    private static final int MAX_DIRECTORIES = 32;
    // Only an ordering hint, never a path to open. Each scan rediscovers its candidates.
    private static final LinkedHashMap<Path, String> RESUME_AFTER = new LinkedHashMap<>();
    private final Path marker;
    private final DeviceFileLock gate;
    private final FileChannel channel;
    private final BasicFileAttributes identity;

    // A second channel closed in this JVM can release the first channel's OS lock
    // on Unix. Take the process-local gate before even opening an existing marker.
    private RegistrationLease(Path marker, boolean create) throws IOException {
        this.marker = marker;
        gate = new DeviceFileLock(marker, 0);
        try {
            var before = create ? null : attributes(marker);
            channel = create
                    ? FileChannel.open(marker, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                            StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
                    : FileChannel.open(marker, StandardOpenOption.WRITE, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
            try {
                gate.acquire(channel, false);
                identity = attributes(marker);
                if (before != null && !sameFile(before, identity)) throw new IOException("Registration record changed");
            } catch (IOException | RuntimeException failure) {
                channel.close();
                throw failure;
            }
        } catch (IOException | RuntimeException failure) {
            gate.close();
            throw failure;
        }
    }

    private static BasicFileAttributes attributes(Path path) throws IOException {
        var attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attrs.isRegularFile()) throw new IOException("Invalid registration file");
        return attrs;
    }

    private static boolean sameFile(BasicFileAttributes before, BasicFileAttributes after) {
        // Windows providers may omit the file key. Also compare creation time.
        return Objects.equals(before.fileKey(), after.fileKey()) && before.creationTime().equals(after.creationTime());
    }

    // A fixed-size consistency check, not a source of path names or login credentials.
    private byte[] record(String digest) throws GeneralSecurityException {
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(marker.getParent().getFileName().toString().getBytes(StandardCharsets.US_ASCII));
        hash.update(marker.getFileName().toString().getBytes(StandardCharsets.US_ASCII));
        return ByteBuffer.allocate(36).putInt(0x534c5201).put(hash.digest(HexFormat.of().parseHex(digest))).array();
    }

    static RegistrationLease create(Path staged, String digest) {
        try {
            var lease = new RegistrationLease(staged.resolveSibling(staged.getFileName() + ".lock"), true);
            try {
                DeviceKeyStore.restrict(lease.marker, false);
                var bytes = ByteBuffer.wrap(lease.record(digest));
                while (bytes.hasRemaining()) {
                    if (lease.channel.write(bytes) <= 0) throw new IOException("Incomplete registration record");
                }
                lease.channel.force(true);
                return lease;
            } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                lease.close();
                throw failure;
            }
        } catch (IOException | GeneralSecurityException | RuntimeException unavailable) {
            // An unsupported file lock or a full directory must not break enrollment.
            return null;
        }
    }

    private boolean matches(String digest) throws IOException, GeneralSecurityException {
        var expected = record(digest);
        if (channel.size() != expected.length) return false;
        var bytes = ByteBuffer.allocate(expected.length);
        channel.position(0);
        while (bytes.hasRemaining()) if (channel.read(bytes) <= 0) return false;
        return Arrays.equals(bytes.array(), expected) && sameFile(identity, attributes(marker));
    }

    private static List<String> nextBatch(Path directory) throws IOException {
        var names = new ArrayList<String>();
        try (var entries = Files.newDirectoryStream(directory)) {
            var it = entries.iterator();
            for (int i = 0; i < MAX_ENTRIES && it.hasNext(); i++) {
                if (Thread.currentThread().isInterrupted()) return List.of();
                String name = it.next().getFileName().toString();
                if (name.endsWith(".registering.lock") && NAME.matcher(name).matches()) names.add(name);
            }
        }

        // Directory iteration order can change when an attempt is cancelled.
        // Resume by name, even if the last record was removed in the meantime.
        Path key = directory.toAbsolutePath().normalize();
        if (names.size() > MAX_RECORDS) names.sort(null);
        String previous;
        synchronized (RESUME_AFTER) {
            previous = RESUME_AFTER.remove(key);
        }
        // The directory lock already serializes this server. Never hold the
        // process-wide cache lock during optional filesystem operations.
        int start = RegistrationProgress.advance(RegistrationProgress.attributes(directory),
                directory.getFileName().toString(), names, MAX_RECORDS, previous);
        if (names.size() <= MAX_RECORDS) return names;
        Collections.rotate(names, -start);
        synchronized (RESUME_AFTER) {
            RESUME_AFTER.put(key, names.get(MAX_RECORDS - 1));
            if (RESUME_AFTER.size() > MAX_DIRECTORIES) RESUME_AFTER.remove(RESUME_AFTER.keySet().iterator().next());
        }
        return names.subList(0, MAX_RECORDS);
    }

    // The directory lock serializes launchers. Never wait for an active enrollment
    // and bound both the directory walk and the number of file reads on a join.
    static void cleanup(Path directory, DeviceKeyStore store) {
        try {
            for (String name : nextBatch(directory)) {
                if (Thread.currentThread().isInterrupted()) break;
                var match = NAME.matcher(name);
                if (!match.matches()) continue;
                try {
                    var path = directory.resolve(name);
                    var staged = directory.resolve(name.substring(0, name.length() - ".lock".length()));
                    try (var lease = new RegistrationLease(path, false)) {
                        var original = attributes(staged);
                        String digest;
                        try (var data = DeviceFileData.read(staged)) {
                            digest = data.digest();
                        }
                        if (!lease.matches(digest)) continue;
                        store.requireUnusedRegistration(directory.getFileName().toString(), UUID.fromString(match.group(1)));
                        try (var current = DeviceFileData.read(staged)) {
                            if (!digest.equals(current.digest()) || !sameFile(original, attributes(staged))) continue;
                        }
                        Files.delete(staged);
                        lease.removeRecord(digest);
                    }
                } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
                    // In use, incomplete, changed or unreadable. Leave it alone.
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // Ordinary registration still works without enumerating this directory.
        }
    }

    void removeRecord(String digest) {
        try {
            if (!matches(digest)) return;
            // The staged file is gone. Under the directory lock, recheck the
            // actual path in case the open marker was renamed.
            channel.close();
            byte[] expected = record(digest);
            try (var in = Files.newInputStream(marker, LinkOption.NOFOLLOW_LINKS)) {
                if (!Arrays.equals(expected, in.readNBytes(expected.length + 1))) return;
            }
            if (sameFile(identity, attributes(marker))) Files.delete(marker);
        } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
            // Failure to retire a marker cannot invalidate a saved device.
        }
    }

    @Override public void close() {
        try {
            channel.close();
        } catch (IOException ignored) {
            // Cleanup is optional. Closing the channel releases its file lock.
        } finally {
            gate.close();
        }
    }
}
