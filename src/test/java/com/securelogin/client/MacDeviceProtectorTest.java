package com.securelogin.client;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.junit.Test;

import static com.securelogin.client.MacDeviceProtector.ENCLAVE;
import static com.securelogin.client.MacDeviceProtector.KEYCHAIN;
import static org.junit.Assert.*;

/** Synthetic native boundary. Never provision or read the developer's actual Keychain. */
public class MacDeviceProtectorTest {
    private static final byte[] SCOPE = {4, 5, 6};

    // Use the same authenticated test key for both modes so that a header change
    // is caught by the protection envelope even when the provider would accept it.
    private static final class FakeKeys implements MacDeviceProtector.Keys {
        final SecretKey key;
        final List<String> operations = new ArrayList<>();
        final List<byte[]> temporaries = new ArrayList<>();
        boolean noHardware, locked, denyRead, wrongRead;

        FakeKeys() throws GeneralSecurityException {
            key = KeyGenerator.getInstance("AES").generateKey();
        }

        @Override public byte[] crypt(byte mode, boolean encrypt, byte[] input)
                throws IOException, GeneralSecurityException {
            operations.add((encrypt ? "write" : "read") + mode);
            temporaries.add(input);
            if (noHardware && mode == ENCLAVE) throw new MacDeviceProtector.Unavailable("Unsupported");
            if (locked || (!encrypt && denyRead)) throw new IOException("Locked");
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            if (encrypt) {
                cipher.init(Cipher.ENCRYPT_MODE, key);
                byte[] cipherText = cipher.doFinal(input);
                byte[] iv = cipher.getIV();
                assertEquals(12, iv.length);
                byte[] result = Arrays.copyOf(iv, iv.length + cipherText.length);
                System.arraycopy(cipherText, 0, result, iv.length, cipherText.length);
                return result;
            }
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, input, 0, 12));
            byte[] result = cipher.doFinal(input, 12, input.length - 12);
            temporaries.add(result);
            if (wrongRead) result[result.length - 1] ^= 1;
            return result;
        }

        void assertCleared() {
            for (var bytes : temporaries) assertArrayEquals(new byte[bytes.length], bytes);
        }
    }

    @Test public void nativeKeyChoiceAndVerifiedRoundTrip() throws Exception {
        var nativeKeys = new FakeKeys();
        var mac = new MacDeviceProtector(nativeKeys);
        byte[] secret = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate().getEncoded();
        byte[] original = secret.clone();
        byte[] scope = SCOPE.clone();
        byte[] blob = mac.protect(secret, scope);
        byte[] saved = blob.clone();
        assertEquals(PlatformProtector.MAC, mac.format());
        assertEquals(ENCLAVE, blob[0]);
        assertEquals(DeviceKeyStore.Protection.MAC_ENCLAVE, mac.protection(blob));
        assertEquals(List.of("write1", "read1"), nativeKeys.operations);
        assertArrayEquals(original, new MacDeviceProtector(nativeKeys).unprotect(blob, scope));
        assertArrayEquals(original, secret);
        assertArrayEquals(saved, blob);
        assertArrayEquals(SCOPE, scope);
        nativeKeys.assertCleared();
    }

    @Test public void softwareFallbackOnlyWhenUnsupportedAndReadUsesStoredMode() throws Exception {
        var nativeKeys = new FakeKeys();
        nativeKeys.noHardware = true;
        var mac = new MacDeviceProtector(nativeKeys);
        byte[] blob = mac.protect(new byte[]{7}, SCOPE);
        assertEquals(KEYCHAIN, blob[0]);
        assertEquals(DeviceKeyStore.Protection.MAC_KEYCHAIN, mac.protection(blob));
        nativeKeys.noHardware = false;
        assertArrayEquals(new byte[]{7}, mac.unprotect(blob, SCOPE));
        assertEquals(List.of("write1", "write2", "read2", "read2"), nativeKeys.operations);
        nativeKeys.assertCleared();
    }

    @Test public void deviceTransferScopeTamperAndModeSwapAreRejected() throws Exception {
        var nativeKeys = new FakeKeys();
        var mac = new MacDeviceProtector(nativeKeys);
        for (boolean software : new boolean[]{false, true}) {
            nativeKeys.noHardware = software;
            byte[] blob = mac.protect(new byte[]{1, 2}, SCOPE);
            nativeKeys.noHardware = false;
            assertThrows(GeneralSecurityException.class, () -> mac.unprotect(blob, new byte[]{4, 5, 7}));
            var otherDevice = new MacDeviceProtector(new FakeKeys());
            assertThrows(GeneralSecurityException.class, () -> otherDevice.unprotect(blob, SCOPE));
            byte[] altered = blob.clone();
            altered[0] = software ? ENCLAVE : KEYCHAIN;
            assertThrows(GeneralSecurityException.class, () -> mac.unprotect(altered, SCOPE));
            blob[blob.length - 1] ^= 1;
            assertThrows(GeneralSecurityException.class, () -> mac.unprotect(blob, SCOPE));
        }
        nativeKeys.assertCleared();
    }

    @Test public void missingHardwareOrLockedKeychainOnReadNeverCreatesAnyKey() throws Exception {
        var nativeKeys = new FakeKeys();
        var mac = new MacDeviceProtector(nativeKeys);
        byte[] hardware = mac.protect(new byte[]{42}, SCOPE);
        nativeKeys.noHardware = true;
        byte[] software = mac.protect(new byte[]{42}, SCOPE);
        nativeKeys.operations.clear();
        assertThrows(IOException.class, () -> mac.unprotect(hardware, SCOPE));
        nativeKeys.locked = true;
        assertThrows(IOException.class, () -> mac.unprotect(software, SCOPE));
        assertEquals(List.of("read1", "read2"), nativeKeys.operations);
        nativeKeys.assertCleared();
    }

    @Test public void denialAndFailedReadbackNeverFallThroughToSoftware() throws Exception {
        var nativeKeys = new FakeKeys();
        var mac = new MacDeviceProtector(nativeKeys);
        nativeKeys.locked = true;
        assertThrows(IOException.class, () -> mac.protect(new byte[]{6}, SCOPE));
        nativeKeys.locked = false;
        nativeKeys.denyRead = true;
        assertThrows(IOException.class, () -> mac.protect(new byte[]{6}, SCOPE));
        nativeKeys.denyRead = false;
        nativeKeys.wrongRead = true;
        assertThrows(GeneralSecurityException.class, () -> mac.protect(new byte[]{6}, SCOPE));
        assertEquals(List.of("write1", "write1", "read1", "write1", "read1"), nativeKeys.operations);
        nativeKeys.assertCleared();
    }

    @Test public void rejectMalformedBlobsAndInvalidInputsBeforeUsingNativeServices() throws Exception {
        var mac = new MacDeviceProtector((mode, encrypt, input) -> { throw new AssertionError("Native call"); });
        for (byte[] blob : new byte[][]{null, {}, {1}, {2, 1}, new byte[200], new byte[8193]}) {
            assertThrows(IOException.class, () -> mac.unprotect(blob, SCOPE));
        }
        assertThrows(GeneralSecurityException.class, () -> mac.protect(new byte[0], SCOPE));
        assertThrows(GeneralSecurityException.class, () -> mac.protect(new byte[8192], SCOPE));
        assertThrows(GeneralSecurityException.class, () -> mac.protect(new byte[]{1}, new byte[0]));
        byte[] validHeader = new byte[140];
        validHeader[0] = ENCLAVE;
        assertThrows(GeneralSecurityException.class, () -> mac.unprotect(validHeader, null));
    }
}
