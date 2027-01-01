package com.securelogin.client;

import java.io.IOException;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.*;

/** Synthetic input and real Windows DPAPI. Retain provider buffers only to inspect cleanup. */
public class WindowsDeviceProtectionCleanupTest {
    private final byte[] secret = {1, 2, 3, 4};
    private final byte[] scope = {5, 6, 7};

    @Before public void windowsOnly() {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
    }

    private static final class ObservedKey implements WindowsDeviceProtection.HardwareKey {
        byte[] wrapped;
        byte[] received;
        boolean failRead;

        @Override public byte[] wrap(byte[] secret) {
            wrapped = new byte[]{8, 9};
            return wrapped;
        }

        @Override public byte[] unwrap(byte[] ciphertext) throws IOException {
            received = ciphertext;
            assertArrayEquals(new byte[]{8, 9}, ciphertext);
            if (failRead) throw new IOException("Unavailable during read");
            return new byte[]{1, 2, 3, 4};
        }
    }

    @Test public void clearsBothIntermediateBuffersWithoutModifyingInputsOrResult() throws Exception {
        var key = new ObservedKey();
        var protection = new WindowsDeviceProtection(key);
        byte[] data = protection.protect(secret, scope);
        byte[] original = data.clone();
        assertArrayEquals(new byte[2], key.wrapped);
        assertFalse(protection.usesMachineDpapi(data));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, protection.unprotect(data, scope));
        assertArrayEquals(new byte[2], key.received);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, secret);
        assertArrayEquals(new byte[]{5, 6, 7}, scope);
        assertArrayEquals(original, data);
    }

    @Test public void failedUnwrapClearsIntermediateAndAllowsRetry() throws Exception {
        var key = new ObservedKey();
        var protection = new WindowsDeviceProtection(key);
        byte[] data = protection.protectWithTpm(secret, scope);
        key.failRead = true;
        assertThrows(IOException.class, () -> protection.unprotect(data, scope));
        assertArrayEquals(new byte[2], key.received);
        key.failRead = false;
        assertArrayEquals(secret, protection.unprotect(data, scope));
    }

    @Test public void providerReturningItsInputPreservesCallerAndReturnedSecret() throws Exception {
        var protection = new WindowsDeviceProtection(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] input) { return input; }
            @Override public byte[] unwrap(byte[] input) { return input; }
        });
        byte[] data = protection.protectWithTpm(secret, scope);
        assertArrayEquals(new byte[]{1, 2, 3, 4}, secret);
        assertArrayEquals(secret, protection.unprotect(data, scope));
        assertArrayEquals(new byte[]{5, 6, 7}, scope);
    }

    @Test public void noTpmFallbackPreservesInputsOnSuccessfulAndFailedReads() throws Exception {
        var protection = new WindowsDeviceProtection(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] input) throws IOException { throw new WindowsTpm.Unavailable("No TPM"); }
            @Override public byte[] unwrap(byte[] input) { throw new AssertionError(); }
        });
        byte[] data = protection.protect(secret, scope);
        byte[] original = data.clone();
        assertTrue(protection.usesMachineDpapi(data));
        assertThrows(IOException.class, () -> protection.unprotect(data, new byte[]{7, 6, 5}));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, protection.unprotect(data, scope));
        assertArrayEquals(new byte[]{1, 2, 3, 4}, secret);
        assertArrayEquals(new byte[]{5, 6, 7}, scope);
        assertArrayEquals(original, data);
    }
}
