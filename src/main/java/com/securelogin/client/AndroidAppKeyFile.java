package com.securelogin.client;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Application-private wrapping key. Creation is serialized by the caller's .android-wrap.lock. */
final class AndroidAppKeyFile {
    private static final System.Logger LOG = System.getLogger("SecureLogin");
    private static final int SIZE = 32;

    private AndroidAppKeyFile() {}

    static SecretKey load(Path file, boolean create) throws IOException {
        if (create && Files.notExists(file, LinkOption.NOFOLLOW_LINKS))
            create(file, AndroidAppKeyFile::write, Files::createLink);
        byte[] bytes = new byte[SIZE];
        try {
            read(file, bytes);
            return new SecretKeySpec(bytes, "AES");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static void read(Path file, byte[] bytes) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing app key");
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            if (input.readNBytes(bytes, 0, SIZE) != SIZE || input.read() != -1)
                throw new IOException("Invalid app key");
        }
    }

    @FunctionalInterface
    interface Writer { void write(Path staged, ByteBuffer bytes) throws IOException; }

    @FunctionalInterface
    interface Linker { void link(Path file, Path staged) throws IOException; }

    static void create(Path file, Writer writer, Linker linker) throws IOException {
        if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(file.toString());
        Path staged = Files.createTempFile(file.getParent(), ".android-wrap-", ".tmp");
        byte[] bytes = new byte[SIZE];
        byte[] check = new byte[SIZE];
        boolean moved = false;
        try {
            DeviceKeyStore.restrict(staged, false);
            new SecureRandom().nextBytes(bytes);
            writer.write(staged, ByteBuffer.wrap(bytes).asReadOnlyBuffer());
            read(staged, check);
            if (!MessageDigest.isEqual(bytes, check)) throw new IOException("App key verification failed");
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            // A hard link installs the complete file only if its name is still free.
            // ATOMIC_MOVE can replace a key another instance has already published.
            try {
                linker.link(file, staged);
            } catch (FileAlreadyExistsException exists) {
                throw exists;
            } catch (UnsupportedOperationException | FileSystemException unavailable) {
                // Some launchers use filesystems without hard links. Keep the directory
                // lock and use a same-directory move without REPLACE_EXISTING.
                if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(file.toString());
                Files.move(staged, file);
                moved = true;
            }
        } finally {
            Arrays.fill(bytes, (byte) 0);
            Arrays.fill(check, (byte) 0);
            if (!moved) {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException | SecurityException cleanup) {
                    // A cleanup failure must not turn a published key into a failed enrollment.
                    LOG.log(System.Logger.Level.WARNING, "Unable to remove temporary Android app key file.");
                }
            }
        }
    }

    private static void write(Path staged, ByteBuffer bytes) throws IOException {
        try (var out = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            while (bytes.hasRemaining()) out.write(bytes);
            out.force(true);
        }
    }
}
