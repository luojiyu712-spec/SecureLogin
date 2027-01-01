package com.securelogin.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Protection.*;
import static com.securelogin.client.DeviceProofs.*;
import static com.securelogin.client.MacDeviceProtector.ENCLAVE;
import static org.junit.Assert.*;

/** Only the system key services are simulated. DeviceProofs verifies each login and rotation. */
public class PlatformRotationTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "7d".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path file() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path appKey() { return root().getParent().resolve(".android-wrap-v1"); }

    private enum Fault { NONE, UNSUPPORTED, WRITE, READ, LOST }

    private final class Keys implements AndroidDeviceProtector.SystemKeys, MacDeviceProtector.Keys {
        final SecretKey system, keychain;
        Fault fault = Fault.NONE;
        boolean hardware = true;
        int failures, keychainWrites, existingWrites, creates;
        int remainingReads = -1;
        IOException stop;

        Keys() throws GeneralSecurityException {
            var generator = KeyGenerator.getInstance("AES");
            system = generator.generateKey();
            keychain = generator.generateKey();
        }

        @Override public SecretKey open(boolean create) throws IOException, GeneralSecurityException {
            if (create) creates++;
            if (create && stop != null) throw stop;
            if (!create && remainingReads >= 0 && remainingReads-- == 0)
                throw new GeneralSecurityException("Alias disappeared after original login");
            if (create && fault == Fault.LOST) Files.delete(appKey());
            if (create ? fault == Fault.WRITE || fault == Fault.LOST : fault == Fault.READ) {
                failures++;
                throw new GeneralSecurityException("Keystore unavailable");
            }
            return system;
        }

        @Override public boolean hardware(SecretKey key) { return hardware; }

        @Override public byte[] encryptExisting(byte mode, byte[] input) throws IOException, GeneralSecurityException {
            existingWrites++;
            if (mode == MacDeviceProtector.KEYCHAIN && fault == Fault.LOST)
                throw new IOException("Missing Keychain item");
            return crypt(mode, true, input);
        }

        @Override public byte[] crypt(byte mode, boolean encrypt, byte[] input)
                throws IOException, GeneralSecurityException {
            if (mode == ENCLAVE) {
                if (encrypt && stop != null) throw stop;
                if (encrypt && fault == Fault.UNSUPPORTED) throw new MacDeviceProtector.Unavailable("No enclave");
                if (encrypt ? fault == Fault.WRITE || fault == Fault.LOST : fault == Fault.READ) {
                    failures++;
                    throw new IOException("Enclave denied access");
                }
            } else if (encrypt) {
                keychainWrites++;
            }
            var key = mode == ENCLAVE ? system : keychain;
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            if (encrypt) {
                cipher.init(Cipher.ENCRYPT_MODE, key);
                byte[] payload = cipher.doFinal(input);
                return ByteBuffer.allocate(12 + payload.length).put(cipher.getIV()).put(payload).array();
            }
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, input, 0, 12));
            return cipher.doFinal(input, 12, input.length - 12);
        }
    }

    private DeviceKeyStore store(Keys keys, boolean mac) {
        PlatformProtector platform = mac ? new MacDeviceProtector(keys) : new AndroidDeviceProtector(root(), keys);
        return new DeviceKeyStore(root(), null, platform, 5000);
    }

    private void noPending() {
        for (String suffix : new String[]{".pending", ".pending.origin"})
            assertTrue(Files.notExists(file().resolveSibling(file().getFileName() + suffix)));
    }

    private DeviceKeyStore.LoginProof enroll(Keys keys, boolean mac) throws Exception {
        keys.fault = Fault.UNSUPPORTED;
        var original = active(store(mac ? keys : null, mac), SERVER, account);
        assertEquals(mac ? MAC_KEYCHAIN : ANDROID_APP, original.protection());
        keys.fault = Fault.NONE;
        return original;
    }

    private void rotation(boolean mac, Fault fault) throws Exception {
        var keys = new Keys();
        var original = enroll(keys, mac);
        var before = Files.readAllBytes(file());
        var strong = mac ? MAC_ENCLAVE : ANDROID_HARDWARE;
        var expected = fault == Fault.NONE ? strong : original.protection();
        keys.fault = fault;
        var store = store(keys, mac);
        byte[] cancelled = rotate(store, SERVER, account, original.key());
        assertEquals(expected, pending(store, SERVER, account).protection());
        store.discard(SERVER, account, cancelled);
        noPending();
        assertArrayEquals(before, Files.readAllBytes(file()));

        byte[] next = rotate(store, SERVER, account, original.key());
        assertFalse(Arrays.equals(original.key(), next));
        if (fault != Fault.NONE) assertTrue(keys.failures >= 2);
        var reopened = store(keys, mac);
        assertArrayEquals(original.key(), active(reopened, SERVER, account).key());
        var staged = pending(reopened, SERVER, account);
        assertEquals(expected, staged.protection());
        assertArrayEquals(next, staged.key());
        assertArrayEquals(before, Files.readAllBytes(file()));
        assertNotNull(reopened.promote(SERVER, account, next));
        noPending();
        var signed = active(reopened, SERVER, account);
        assertEquals(expected, signed.protection());
        assertArrayEquals(next, signed.key());
        keys.fault = Fault.NONE;
        var upgraded = active(store(keys, mac), SERVER, account);
        assertEquals(strong, upgraded.protection());
        assertArrayEquals(next, upgraded.key());
    }

    @Test public void androidWriteFailureRetainsAppProtection() throws Exception { rotation(false, Fault.WRITE); }
    @Test public void androidReadbackFailureRetainsAppProtection() throws Exception { rotation(false, Fault.READ); }
    @Test public void macWriteFailureRetainsKeychainProtection() throws Exception { rotation(true, Fault.WRITE); }
    @Test public void macReadbackFailureRetainsKeychainProtection() throws Exception { rotation(true, Fault.READ); }
    @Test public void androidPrefersKeystoreWhenAvailable() throws Exception { rotation(false, Fault.NONE); }
    @Test public void macPrefersEnclaveWhenAvailable() throws Exception { rotation(true, Fault.NONE); }

    private void stopped(boolean mac) throws Exception {
        var keys = new Keys();
        var original = enroll(keys, mac);
        var before = Files.readAllBytes(file());
        var store = store(keys, mac);
        for (var reason : new IOException[]{new DeviceKeyStore.Busy(), new java.io.InterruptedIOException()}) {
            keys.stop = reason;
            assertSame(reason, assertThrows(IOException.class, () -> rotate(store, SERVER, account, original.key())));
            noPending();
            assertArrayEquals(before, Files.readAllBytes(file()));
            assertEquals(0, keys.existingWrites);
        }
    }

    @Test public void busyOrInterruptedAndroidRotationStops() throws Exception { stopped(false); }
    @Test public void busyOrInterruptedMacRotationStops() throws Exception { stopped(true); }

    private void rejected(DeviceKeyStore store, byte[] key) throws Exception {
        var before = Files.readAllBytes(file());
        assertThrows(IOException.class, () -> rotate(store, SERVER, account, key));
        noPending();
        assertArrayEquals(before, Files.readAllBytes(file()));
    }

    private void noDowngrade(DeviceKeyStore.Protection protection) throws Exception {
        var keys = new Keys();
        keys.hardware = protection == ANDROID_HARDWARE;
        boolean mac = protection == MAC_ENCLAVE;
        var store = store(keys, mac);
        var original = active(store, SERVER, account);
        assertEquals(protection, original.protection());
        int creates = keys.creates;
        if (mac) keys.fault = Fault.UNSUPPORTED;
        else keys.remainingReads = 1; // Allow unlocking the active file, then lose access.
        rejected(store, original.key());
        assertEquals(creates, keys.creates);
        if (mac) assertEquals(1, keys.existingWrites);
        assertEquals(0, keys.keychainWrites);
        assertTrue(Files.notExists(appKey()));
        keys.fault = Fault.NONE;
        assertArrayEquals(original.key(), active(store, SERVER, account).key());
        byte[] next = rotate(store, SERVER, account, original.key());
        assertEquals(protection, pending(store, SERVER, account).protection());
        assertNotNull(store.promote(SERVER, account, next));
        assertArrayEquals(next, active(store, SERVER, account).key());
        assertEquals(creates, keys.creates);
        if (mac) assertEquals(2, keys.existingWrites);
    }

    @Test public void hardwareCannotFallBackToAppKey() throws Exception { noDowngrade(ANDROID_HARDWARE); }
    @Test public void softwareKeystoreCannotFallBackToAppKey() throws Exception { noDowngrade(ANDROID_KEYSTORE); }
    @Test public void enclaveCannotFallBackToKeychain() throws Exception { noDowngrade(MAC_ENCLAVE); }

    @Test public void missingAppKeyDuringRotationCannotBeRecreated() throws Exception {
        var keys = new Keys();
        var original = enroll(keys, false);
        keys.fault = Fault.LOST;
        rejected(store(keys, false), original.key());
        assertTrue(Files.notExists(appKey()));
    }

    @Test public void missingKeychainItemDuringRotationCannotBeRecreated() throws Exception {
        var keys = new Keys();
        var original = enroll(keys, true);
        keys.fault = Fault.LOST;
        rejected(store(keys, true), original.key());
        assertEquals(1, keys.existingWrites);
        assertEquals(1, keys.keychainWrites); // Initial enrollment only.
    }
}
