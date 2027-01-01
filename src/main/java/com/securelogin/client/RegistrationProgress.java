package com.securelogin.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** A progress hint can only reorder names found in this scan. It never
 * supplies a path or authorizes deletion. */
final class RegistrationProgress {
    private static final String ATTRIBUTE = "SecureLogin.registration.v1";
    private static final int MAGIC = 0x534c5001;
    private static final int HASH = 32;
    private static final int SIZE = Integer.BYTES + 3 * HASH;

    private RegistrationProgress() {}

    static UserDefinedFileAttributeView attributes(Path directory) {
        try {
            return Files.getFileAttributeView(directory, UserDefinedFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        } catch (RuntimeException | LinkageError unsupported) {
            return null;
        }
    }

    static int advance(UserDefinedFileAttributeView attributes, String server, List<String> sortedNames,
                       int limit, String memoryAfter) {
        int count = sortedNames.size();
        int fallback = 0;
        if (count > limit && memoryAfter != null) {
            int index = Collections.binarySearch(sortedNames, memoryAfter);
            fallback = (index < 0 ? -index - 1 : index + 1) % count;
        }
        if (attributes == null) return fallback;
        try {
            int start = fallback;
            if (attributes.list().contains(ATTRIBUTE)) {
                // Preserve unknown or incomplete metadata. Never allocate based on its size.
                if (attributes.size(ATTRIBUTE) != SIZE) return fallback;
                var data = ByteBuffer.allocate(SIZE);
                if (attributes.read(ATTRIBUTE, data) != SIZE || data.position() != SIZE) return fallback;
                if (data.flip().getInt() != MAGIC) return fallback;
                byte[] last = new byte[HASH], next = new byte[HASH], check = new byte[HASH];
                data.get(last).get(next).get(check);
                if (!Arrays.equals(check, checksum(server, last, next))) return fallback;
                if (count <= limit) {
                    attributes.delete(ATTRIBUTE);
                    return 0;
                }
                start = resume(sortedNames, last, next, fallback);
            }
            if (count <= limit) return 0;
            var hash = MessageDigest.getInstance("SHA-256");
            int after = (start + limit) % count;
            byte[] last = hash.digest(sortedNames.get((after + count - 1) % count).getBytes(StandardCharsets.US_ASCII));
            byte[] next = hash.digest(sortedNames.get(after).getBytes(StandardCharsets.US_ASCII));
            var record = ByteBuffer.allocate(SIZE).putInt(MAGIC).put(last).put(next).put(checksum(server, last, next));
            return attributes.write(ATTRIBUTE, record.flip()) == SIZE ? start : fallback;
        } catch (IOException | NoSuchAlgorithmException | RuntimeException | LinkageError unavailable) {
            // A read-only directory must not pin all attempts to the same batch.
            return fallback;
        }
    }

    private static int resume(List<String> names, byte[] last, byte[] next, int fallback)
            throws NoSuchAlgorithmException {
        // The previous pass may have removed its last record. Try its successor too.
        var hash = MessageDigest.getInstance("SHA-256");
        int found = fallback;
        for (int i = 0; i < names.size(); i++) {
            byte[] id = hash.digest(names.get(i).getBytes(StandardCharsets.US_ASCII));
            if (Arrays.equals(id, last)) return (i + 1) % names.size();
            if (Arrays.equals(id, next)) found = i;
        }
        return found;
    }

    private static byte[] checksum(String server, byte[] last, byte[] next) throws NoSuchAlgorithmException {
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(server.getBytes(StandardCharsets.US_ASCII));
        hash.update(last);
        return hash.digest(next);
    }
}
