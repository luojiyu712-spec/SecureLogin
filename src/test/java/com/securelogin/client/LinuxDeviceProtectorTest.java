package com.securelogin.client;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static org.junit.Assert.*;

/** Synthetic systemd process responses. Never calls a real credential service. */
public class LinuxDeviceProtectorTest {
    private static final String SCOPED = "ef4ac13679a9480ea7db68897f9f165d";
    private static final String PINNED = "2a1f877a4275431ab3f9ed1f5d8f6601";
    private static final byte[] SCOPE = {0, 12, 3, 4};
    private static final byte[] SECRET = {8, 0, -1, 30, 10};

    private static byte[] envelope(String id) {
        // Only the public header is interpreted by the adapter. Real authentication is systemd's job.
        return ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
                .put(HexFormat.of().parseHex(id)).putInt(32).putInt(1).putInt(12).putInt(16).array();
    }

    private static final class Stub extends Process {
        final ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        final InputStream stdout;
        final int exit;
        final CountDownLatch stopped = new CountDownLatch(1);
        volatile boolean destroyed;

        Stub(byte[] output, int exit) {
            stdout = new ByteArrayInputStream(output);
            this.exit = exit;
        }

        @Override public OutputStream getOutputStream() { return stdin; }
        @Override public InputStream getInputStream() { return stdout; }
        @Override public InputStream getErrorStream() { return InputStream.nullInputStream(); }
        @Override public int waitFor() throws InterruptedException {
            if (exit == -1) stopped.await();
            return exit;
        }
        @Override public int exitValue() {
            if (exit == -1 && !destroyed) throw new IllegalThreadStateException();
            return exit;
        }
        @Override public void destroy() {
            destroyed = true;
            stopped.countDown();
        }
    }

    private static LinuxDeviceProtector returning(byte[] bytes) {
        return new LinuxDeviceProtector(command -> new Stub(bytes, 0), 2000);
    }

    @Test public void userAndTpmAreRequiredAndOnlyPipesCarryThePayload() throws Exception {
        var blob = envelope(SCOPED);
        var encrypt = new Stub(Base64.getMimeEncoder().encode(blob), 0);
        var protector = new LinuxDeviceProtector(command -> {
            assertEquals(List.of("/usr/bin/systemd-creds", "--user", "--no-ask-password",
                    "--name=securelogin-device-v1", "--with-key=host+tpm2", "--tpm2-pcrs=",
                    "encrypt", "-", "-"), command.command());
            assertTrue(command.environment().isEmpty());
            assertEquals(ProcessBuilder.Redirect.DISCARD, command.redirectError());
            return encrypt;
        }, 2000);
        assertEquals(PlatformProtector.LINUX, protector.format());
        assertArrayEquals(blob, protector.protect(SECRET, SCOPE));
        var decrypt = new Stub(encrypt.stdin.toByteArray(), 0);
        var reader = new LinuxDeviceProtector(command -> {
            assertEquals(List.of("/usr/bin/systemd-creds", "--user", "--no-ask-password",
                    "--name=securelogin-device-v1", "--newline=no", "decrypt", "-", "-"), command.command());
            assertTrue(command.environment().isEmpty());
            assertEquals(ProcessBuilder.Redirect.DISCARD, command.redirectError());
            return decrypt;
        }, 2000);
        assertArrayEquals(SECRET, reader.unprotect(blob, SCOPE));
        assertArrayEquals(blob, Base64.getDecoder().decode(decrypt.stdin.toByteArray()));
        assertArrayEquals(new byte[] {8, 0, -1, 30, 10}, SECRET);
        assertArrayEquals(new byte[] {0, 12, 3, 4}, SCOPE);
    }

    @Test public void bothKnownUserScopedHostAndTpmModesAreAccepted() throws Exception {
        for (var id : List.of(SCOPED, PINNED)) {
            var blob = envelope(id);
            var provider = returning(Base64.getEncoder().encode(blob));
            assertArrayEquals(blob, provider.protect(SECRET, SCOPE));
            assertEquals(DeviceKeyStore.Protection.LINUX_TPM, provider.protection(blob));
        }
    }

    @Test public void wrongScopeFailsEvenIfTheProcessSucceeds() throws Exception {
        var blob = envelope(PINNED);
        var encrypt = new Stub(Base64.getEncoder().encode(blob), 0);
        new LinuxDeviceProtector(command -> encrypt, 2000).protect(SECRET, SCOPE);
        var decrypted = returning(encrypt.stdin.toByteArray());
        assertThrows(GeneralSecurityException.class, () -> decrypted.unprotect(blob, new byte[] {0, 12, 3, 5}));
        assertArrayEquals(SECRET, decrypted.unprotect(blob, SCOPE));
    }

    @Test public void automaticHostFallbackUnscopedAndNullModesAreNeverAccepted() {
        var attempts = new AtomicInteger();
        var reader = new LinuxDeviceProtector(command -> {
            attempts.incrementAndGet();
            throw new IOException();
        }, 2000);
        for (var id : List.of("55b9ed1d38594d43a8319d2ebb332ac6", "93a894094874449090caf2fc93cab553",
                "0c7cc07b117645919c4b0bea08bc20fe", "058469daf6f54324800549da0f8ea2fb",
                "00000000000000000000000000000000")) {
            var blob = envelope(id);
            assertThrows(IOException.class, () -> reader.protection(blob));
            assertThrows(IOException.class, () -> reader.unprotect(blob, SCOPE));
            assertThrows(IOException.class, () -> returning(Base64.getEncoder().encode(blob)).protect(SECRET, SCOPE));
        }
        assertEquals(0, attempts.get());
    }

    @Test public void pcrPoliciesAndUnknownHeaderLayoutsAreExcludedInBothDirections() {
        for (int offset : new int[] {16, 24, 28, 48, 55}) {
            var blob = envelope(SCOPED);
            blob[offset] ^= 1;
            var provider = returning(Base64.getEncoder().encode(blob));
            assertThrows(IOException.class, () -> provider.protect(SECRET, SCOPE));
            assertThrows(IOException.class, () -> provider.unprotect(blob, SCOPE));
        }
    }

    @Test public void truncatedOversizedAndMisencodedInputsFailClosed() {
        var blob = envelope(SCOPED);
        for (int size : new int[] {0, 15, 16, 56, 8193}) {
            assertThrows(IOException.class, () -> returning(SECRET).unprotect(Arrays.copyOf(blob, size), SCOPE));
        }
        for (int size : new int[] {0, 129}) {
            assertThrows(IOException.class, () -> returning(blob).protect(new byte[size], SCOPE));
        }
        var malformed = Base64.getEncoder().encode(blob);
        malformed[99] = '!';
        for (var response : List.of(new byte[0], malformed, new byte[12289])) {
            assertThrows(IOException.class, () -> returning(response).protect(SECRET, SCOPE));
        }
        for (int size : new int[] {0, 32, 161}) {
            assertThrows(IOException.class, () -> returning(new byte[size]).unprotect(blob, SCOPE));
        }
    }

    @Test public void failedProcessNeverReturnsPartialOutputOrRetriesAnotherMode() {
        var count = new AtomicInteger();
        var provider = new LinuxDeviceProtector(command -> {
            count.incrementAndGet();
            return new Stub(Base64.getEncoder().encode(envelope(SCOPED)), 1);
        }, 2000);
        assertThrows(IOException.class, () -> provider.protect(SECRET, SCOPE));
        assertEquals(1, count.get());
        assertThrows(IOException.class, () -> provider.unprotect(envelope(SCOPED), SCOPE));
        assertEquals(2, count.get());
    }

    @Test(timeout = 3000) public void stalledProcessIsTerminated() {
        var process = new Stub(SECRET, -1);
        var provider = new LinuxDeviceProtector(command -> process, 100);
        assertThrows(IOException.class, () -> provider.unprotect(envelope(SCOPED), SCOPE));
        assertTrue(process.destroyed);
        assertFalse(process.isAlive());
    }

    @Test public void interruptedCallPreservesTheInterruptAndStopsTheProcess() {
        var process = new Stub(SECRET, -1);
        var provider = new LinuxDeviceProtector(command -> process, 2000);
        try {
            Thread.currentThread().interrupt();
            assertThrows(IOException.class, () -> provider.unprotect(envelope(SCOPED), SCOPE));
            assertTrue(Thread.currentThread().isInterrupted());
            assertTrue(process.destroyed);
        } finally {
            Thread.interrupted();
        }
    }
}
