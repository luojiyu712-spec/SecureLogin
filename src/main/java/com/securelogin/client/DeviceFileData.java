package com.securelogin.client;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

/** A bounded, owned snapshot. Even a malformed file may contain a portable private key. */
final class DeviceFileData implements AutoCloseable {
    private final byte[] bytes;

    private DeviceFileData(byte[] bytes) { this.bytes = bytes; }

    static DeviceFileData read(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid device file");
        byte[] buffer = new byte[DeviceKeyStore.MAX_FILE];
        int size;
        try {
            try (var in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                size = in.readNBytes(buffer, 0, buffer.length);
                if (in.read() != -1) throw new IOException("Oversized device file");
            }
            return new DeviceFileData(Arrays.copyOf(buffer, size));
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    DataInputStream input() { return new DataInputStream(new ByteArrayInputStream(bytes)); }

    String digest() throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    boolean sameHeader(DeviceFileData other, int length) {
        return bytes.length >= length && other.bytes.length >= length
                && Arrays.equals(bytes, 0, length, other.bytes, 0, length);
    }

    // The original can be a truncated plaintext key from a legacy installation.
    // On Windows protect the *entire* damaged input, including header fragments.
    void archive(Path target, WindowsDeviceProtection windows, byte[] scope) throws IOException {
        if (windows == null) {
            writeNew(target, bytes);
            return;
        }
        byte[] protectedData = windows.protectArchive(bytes, scope);
        try {
            writeNew(target, protectedData);
        } finally {
            Arrays.fill(protectedData, (byte) 0);
        }
    }

    @FunctionalInterface
    interface BeforePublish {
        void check() throws IOException, GeneralSecurityException;
    }

    void publish(Path target, BeforePublish beforeMove) throws IOException, GeneralSecurityException {
        if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Invalid device destination");
        Path temp = Files.createTempFile(target.getParent(), ".device-", ".tmp");
        try {
            writeChecked(temp, bytes);
            beforeMove.check();
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeNew(Path file, byte[] data) throws IOException {
        Files.createFile(file);
        try {
            writeChecked(file, data);
        } catch (IOException | RuntimeException failed) {
            Files.deleteIfExists(file);
            throw failed;
        }
    }

    private static void writeChecked(Path file, byte[] data) throws IOException {
        DeviceKeyStore.restrict(file, false);
        try (var out = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            var src = ByteBuffer.wrap(data);
            while (src.hasRemaining()) out.write(src);
            out.force(true);
        }
        byte[] check = new byte[data.length];
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            if (in.readNBytes(check, 0, check.length) != check.length || in.read() != -1 || !Arrays.equals(data, check))
                throw new IOException("Device copy verification failed");
        } finally {
            Arrays.fill(check, (byte) 0);
        }
    }

    @Override public void close() { Arrays.fill(bytes, (byte) 0); }
}
