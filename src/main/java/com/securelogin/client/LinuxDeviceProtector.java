package com.securelogin.client;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** User-scoped systemd credentials, requiring both the host secret and TPM 2.0. */
final class LinuxDeviceProtector implements PlatformProtector {
    private static final String TOOL = "/usr/bin/systemd-creds";
    private static final String NAME = "--name=securelogin-device-v1";
    private static final int MAX_BLOB = 8192, MAX_SECRET = 128, HASH_BYTES = 32;
    // systemd src/shared/creds-util.h: CRED_AES256_GCM_BY_HOST_AND_TPM2_HMAC_SCOPED
    // and its pinned SRK successor. In particular, reject host-only and unscoped envelopes.
    private static final byte[] SCOPED = HexFormat.of().parseHex("ef4ac13679a9480ea7db68897f9f165d");
    private static final byte[] PINNED = HexFormat.of().parseHex("2a1f877a4275431ab3f9ed1f5d8f6601");

    interface Launcher {
        Process start(ProcessBuilder command) throws IOException;
    }

    private final Launcher launcher;
    private final long timeoutMillis;

    LinuxDeviceProtector() {
        this(LinuxDeviceProtector::trustedStart, 5000);
    }

    LinuxDeviceProtector(Launcher launcher, long timeoutMillis) {
        this.launcher = launcher;
        this.timeoutMillis = timeoutMillis;
    }

    @Override public int format() { return LINUX; }

    @Override public byte[] protect(byte[] secret, byte[] scope) throws GeneralSecurityException, IOException {
        if (secret.length == 0 || secret.length > MAX_SECRET) throw new IOException("Invalid device key size");
        // Keep the server/account scope inside the authenticated payload, never on the command line.
        byte[] frame = new byte[HASH_BYTES + secret.length];
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(scope);
            digest.digest(frame, 0, HASH_BYTES);
            System.arraycopy(secret, 0, frame, HASH_BYTES, secret.length);
            byte[] encoded = exchange(true, frame, 12288);
            try {
                // Accept base64 line wrapping, but not arbitrary text ignored by the MIME decoder.
                int length = 0;
                for (byte b : encoded) {
                    if (b != '\r' && b != '\n' && b != ' ' && b != '\t') encoded[length++] = b;
                }
                byte[] blob = Base64.getDecoder().decode(Arrays.copyOf(encoded, length));
                protection(blob);
                return blob;
            } catch (IllegalArgumentException malformed) {
                throw new IOException("Invalid systemd credential encoding");
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } finally {
            Arrays.fill(frame, (byte) 0);
        }
    }

    @Override public byte[] unprotect(byte[] blob, byte[] scope) throws GeneralSecurityException, IOException {
        protection(blob);
        byte[] frame = exchange(false, Base64.getEncoder().encode(blob), HASH_BYTES + MAX_SECRET);
        try {
            if (frame.length <= HASH_BYTES) throw new IOException("Empty Linux device key");
            byte[] expected = MessageDigest.getInstance("SHA-256").digest(scope);
            if (!MessageDigest.isEqual(expected, Arrays.copyOf(frame, HASH_BYTES)))
                throw new GeneralSecurityException("Linux device key scope mismatch");
            return Arrays.copyOfRange(frame, HASH_BYTES, frame.length);
        } finally {
            Arrays.fill(frame, (byte) 0);
        }
    }

    @Override public DeviceKeyStore.Protection protection(byte[] blob) throws IOException {
        // Unprivileged encryption delegates policy to systemd-creds. Decryption always uses
        // the embedded key type. Check the actual result in both directions, before use.
        if (blob.length < 128 || blob.length > MAX_BLOB
                || !(Arrays.equals(blob, 0, 16, SCOPED, 0, 16) || Arrays.equals(blob, 0, 16, PINNED, 0, 16)))
            throw new IOException("Expected user-scoped Linux TPM credentials");
        // systemd src/shared/creds-util.c: 32-byte header, 12-byte GCM IV aligned to 8,
        // followed by tpm2_credential_header.pcr_mask. Do not pin login to boot measurements.
        var header = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN);
        if (header.getInt(16) != 32 || header.getInt(24) != 12 || header.getInt(28) != 16
                || header.getLong(48) != 0)
            throw new IOException("Unsupported Linux TPM credential policy");
        return DeviceKeyStore.Protection.LINUX_TPM;
    }

    private static Process trustedStart(ProcessBuilder command) throws IOException {
        Path tool = Path.of(TOOL);
        try {
            for (Path path = tool; path != null; path = path.getParent()) {
                var attrs = Files.readAttributes(path, "unix:uid,mode", LinkOption.NOFOLLOW_LINKS);
                int mode = (int) attrs.get("mode");
                boolean file = path.equals(tool);
                if ((int) attrs.get("uid") != 0 || (mode & 0022) != 0
                        || (mode & 0170000) != (file ? 0100000 : 0040000) || (file && (mode & 06000) != 0))
                    throw new IOException("Untrusted systemd-creds installation");
            }
            if (!Files.isExecutable(tool)) throw new IOException("Missing executable systemd-creds");
            return command.start();
        } catch (UnsupportedOperationException | SecurityException ex) {
            throw new IOException("Cannot verify systemd-creds installation", ex);
        }
    }

    private byte[] exchange(boolean encrypt, byte[] input, int limit) throws IOException {
        // TPM-only is incompatible with --user. A user-scoped host+TPM credential requires
        // no interactive agent. All credential data travels via the two anonymous pipes.
        ProcessBuilder command = encrypt
                ? new ProcessBuilder(TOOL, "--user", "--no-ask-password", NAME,
                        "--with-key=host+tpm2", "--tpm2-pcrs=", "encrypt", "-", "-")
                : new ProcessBuilder(TOOL, "--user", "--no-ask-password", NAME, "--newline=no", "decrypt", "-", "-");
        command.environment().clear();
        command.directory(new File("/"));
        command.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = launcher.start(command);
        byte[] output = new byte[limit + 1];
        var abandoned = new AtomicBoolean();
        // Cover blocked pipes as well as a hung TPM. The worker never handles game state.
        var transfer = new FutureTask<Integer>(() -> {
            try {
                try (var stdin = process.getOutputStream()) { stdin.write(input); }
                int length;
                try (var stdout = process.getInputStream()) {
                    length = stdout.readNBytes(output, 0, output.length);
                }
                if (length == 0 || length > limit || process.waitFor() != 0)
                    throw new IOException("Linux credential operation failed");
                return length;
            } finally {
                // A pipe may complete a final read after the calling thread has timed out.
                if (abandoned.get()) Arrays.fill(output, (byte) 0);
            }
        });
        var worker = new Thread(transfer, "SecureLogin-systemd-creds");
        worker.setDaemon(true);
        try {
            worker.start();
            int length = transfer.get(timeoutMillis, TimeUnit.MILLISECONDS);
            return Arrays.copyOf(output, length);
        } catch (TimeoutException ex) {
            throw new IOException("Linux credential operation timed out");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("Linux credential operation interrupted");
        } catch (ExecutionException ex) {
            throw new IOException("Linux credential operation failed");
        } finally {
            abandoned.set(true);
            Arrays.fill(output, (byte) 0);
            transfer.cancel(true);
            if (process.isAlive()) {
                process.destroyForcibly();
                try {
                    process.waitFor(200, TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
