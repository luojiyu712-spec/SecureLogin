package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Protection.*;
import static com.securelogin.client.DeviceKeyStore.Source.*;
import static com.securelogin.client.DeviceProofs.*;
import static com.securelogin.client.MacDeviceProtector.ENCLAVE;
import static com.securelogin.client.MacDeviceProtector.KEYCHAIN;
import static org.junit.Assert.*;

/** Exercise actual login files and signatures. Only the native key providers are simulated. */
public class PlatformUpgradeTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "7c".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path file() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path sidecar(String suffix) { return file().resolveSibling(file().getFileName() + suffix); }
    private Path appKey() { return root().getParent().resolve(".android-wrap-v1"); }
    private DeviceKeyStore android(AndroidKeys keys) {
        return new DeviceKeyStore(root(), null, new AndroidDeviceProtector(root(), keys), 5000);
    }
    private DeviceKeyStore mac(MacKeys keys) {
        return new DeviceKeyStore(root(), null, new MacDeviceProtector(keys), 5000);
    }

    private static class AndroidKeys implements AndroidDeviceProtector.SystemKeys {
        SecretKey key;
        boolean hardware = true, failWrite, failRead;
        int provisions, writes, reads;

        @Override public SecretKey open(boolean create) throws GeneralSecurityException {
            if (create) {
                writes++;
                if (failWrite) throw new GeneralSecurityException("Cannot seal");
                if (key == null) {
                    key = KeyGenerator.getInstance("AES").generateKey();
                    provisions++;
                }
            } else {
                reads++;
                if (failRead) throw new GeneralSecurityException("Cannot reopen");
            }
            if (key == null) throw new GeneralSecurityException("Missing test key");
            return key;
        }

        @Override public boolean hardware(SecretKey key) { return hardware; }
    }

    private static final class MacKeys implements MacDeviceProtector.Keys {
        boolean available, failEnclaveRead, failKeychainRead;
        int softwareWrites, hardwareWrites;
        final SecretKey software, hardware;

        MacKeys() throws GeneralSecurityException {
            var generator = KeyGenerator.getInstance("AES");
            software = generator.generateKey();
            hardware = generator.generateKey();
        }

        @Override public byte[] crypt(byte mode, boolean encrypt, byte[] input)
                throws GeneralSecurityException, IOException {
            assertTrue(mode == KEYCHAIN || mode == ENCLAVE);
            if (mode == ENCLAVE && !available) throw new MacDeviceProtector.Unavailable("No Secure Enclave");
            var key = mode == ENCLAVE ? hardware : software;
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            if (encrypt) {
                if (mode == ENCLAVE) hardwareWrites++;
                else softwareWrites++;
                cipher.init(Cipher.ENCRYPT_MODE, key);
                byte[] encrypted = cipher.doFinal(input);
                byte[] iv = cipher.getIV();
                return ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array();
            }
            if (mode == ENCLAVE ? failEnclaveRead : failKeychainRead) throw new IOException("Access denied");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, input, 0, 12));
            return cipher.doFinal(input, 12, input.length - 12);
        }
    }

    private static void envelope(byte[] file, int format, byte[] publicKey, int mode) {
        var in = ByteBuffer.wrap(file);
        assertEquals(format, in.getInt());
        assertEquals(publicKey.length, in.getShort());
        byte[] stored = new byte[publicKey.length];
        in.get(stored);
        assertArrayEquals(publicKey, stored);
        int length = Short.toUnsignedInt(in.getShort());
        assertEquals(length, in.remaining());
        assertEquals(mode, Byte.toUnsignedInt(in.get()));
    }

    private DeviceKeyStore.LoginProof ordinary(DeviceKeyStore store) throws Exception {
        return login(store, SERVER, account, ACTIVE, null);
    }

    @Test public void newEnrollmentUsesAppKeyIfSystemProvisioningFails() throws Exception {
        var keys = new AndroidKeys();
        keys.failWrite = true;
        var first = ordinary(android(keys));
        assertEquals(ANDROID_APP, first.protection());
        envelope(Files.readAllBytes(file()), PlatformProtector.ANDROID, first.key(), 2);
        assertArrayEquals(first.key(), ordinary(android(null)).key());
        keys.failWrite = false;
        assertArrayEquals(first.key(), ordinary(android(keys)).key());
        assertEquals(ANDROID_HARDWARE, ordinary(android(keys)).protection());
    }

    @Test public void failedSystemKeyCheckOnEnrollmentStillStoresEncryptedIdentity() throws Exception {
        var keys = new AndroidKeys();
        keys.failRead = true;
        var first = ordinary(android(keys));
        assertEquals(ANDROID_APP, first.protection());
        assertNotNull(first.fileDigest());
        assertArrayEquals(first.key(), ordinary(android(null)).key());
        keys.failRead = false;
        assertEquals(ANDROID_HARDWARE, ordinary(android(keys)).protection());
        assertEquals(1, keys.provisions);
    }

    @Test public void unavailableKeystoreWhenMigratingPortableIdentityUsesAppKey() throws Exception {
        var old = ordinary(new DeviceKeyStore(root(), null));
        var keys = new AndroidKeys();
        keys.failWrite = true;
        var migrated = ordinary(android(keys));
        assertEquals(ANDROID_APP, migrated.protection());
        assertArrayEquals(old.key(), migrated.key());
        assertNotNull(migrated.fileDigest());
        assertArrayEquals(old.key(), ordinary(android(null)).key());
    }

    @Test public void verifiedSystemIdentityUsesOneKeyLookupForDecryptionAndStatus() throws Exception {
        var keys = new AndroidKeys();
        var old = ordinary(android(keys));
        keys.reads = 0;
        var next = ordinary(android(keys));
        assertEquals(1, keys.reads);
        assertEquals(ANDROID_HARDWARE, next.protection());
        assertArrayEquals(old.key(), next.key());
        keys.failRead = true;
        assertThrows(DeviceKeyStore.Locked.class, () -> ordinary(android(keys)));
        assertFalse(Files.exists(appKey()));
    }

    @Test public void encryptedUpgradeIsNotRunForRegistrationInviteOrAccountMigration() throws Exception {
        var old = ordinary(android(null));
        byte[] before = Files.readAllBytes(file());
        var keys = new AndroidKeys();
        for (var purpose : DeviceChallenge.Mode.values()) {
            if (purpose == DeviceChallenge.Mode.LOGIN) continue;
            var challenge = DeviceChallenge.create(SERVER, account, purpose, System.currentTimeMillis() + 60000);
            var signed = android(keys).signLogin(challenge, ACTIVE, null);
            assertTrue(challenge.verify(old.key(), signed.signature()));
            assertEquals(ANDROID_APP, signed.protection());
            assertArrayEquals(before, Files.readAllBytes(file()));
        }
        assertEquals(0, keys.writes);
    }

    private AndroidKeys changing(Path path, byte[] replacement) {
        return new AndroidKeys() {
            @Override public SecretKey open(boolean create) throws GeneralSecurityException {
                if (!create) {
                    try {
                        Files.write(path, replacement);
                    } catch (IOException error) {
                        throw new AssertionError(error);
                    }
                }
                return super.open(create);
            }
        };
    }

    @Test public void concurrentEditDuringVerificationIsNotOverwritten() throws Exception {
        ordinary(android(null));
        byte[] update = {1, 8, 2};
        var store = android(changing(file(), update));
        assertThrows(DeviceKeyStore.Changed.class, () -> ordinary(store));
        assertArrayEquals(update, Files.readAllBytes(file()));
    }

    @Test public void concurrentPendingFileStopsUpgradeAndSigning() throws Exception {
        ordinary(android(null));
        byte[] before = Files.readAllBytes(file());
        byte[] pendingBytes = {8, 6};
        var store = android(changing(sidecar(".pending"), pendingBytes));
        assertThrows(DeviceKeyStore.Changed.class, () -> ordinary(store));
        assertArrayEquals(before, Files.readAllBytes(file()));
        assertArrayEquals(pendingBytes, Files.readAllBytes(sidecar(".pending")));
    }

    private void androidUpgrade(boolean hardware) throws Exception {
        var first = ordinary(android(null));
        assertEquals(ANDROID_APP, first.protection());
        var old = Files.readAllBytes(file());
        envelope(old, 0x534c4b11, first.key(), 2);
        var keys = new AndroidKeys();
        keys.hardware = hardware;
        var signed = ordinary(android(keys));
        assertEquals(hardware ? ANDROID_HARDWARE : ANDROID_KEYSTORE, signed.protection());
        assertArrayEquals(first.key(), signed.key());
        assertNotEquals(first.fileDigest(), signed.fileDigest());
        var updated = Files.readAllBytes(file());
        envelope(updated, 0x534c4b11, first.key(), 1);
        assertArrayEquals(first.key(), ordinary(android(keys)).key());
        assertArrayEquals(updated, Files.readAllBytes(file()));
        assertEquals(1, keys.provisions);
        assertEquals(1, keys.writes);
    }

    @Test public void appToHardwareKeepsIdentityAndDoesNotRewrapAgain() throws Exception {
        androidUpgrade(true);
    }

    @Test public void appToSoftwareKeystoreDoesNotClaimHardwareOrReplaceTheAlias() throws Exception {
        androidUpgrade(false);
    }

    @Test public void failedAndroidWriteAndFailedReadbackPreserveTheExactOriginalAndRetry() throws Exception {
        var first = ordinary(android(null));
        var old = Files.readAllBytes(file());
        var keys = new AndroidKeys();
        for (boolean write : new boolean[] {true, false}) {
            keys.failWrite = write;
            keys.failRead = !write;
            var signed = ordinary(android(keys));
            assertEquals(ANDROID_APP, signed.protection());
            assertEquals(first.fileDigest(), signed.fileDigest());
            assertArrayEquals(first.key(), signed.key());
            assertArrayEquals(old, Files.readAllBytes(file()));
        }
        keys.failRead = false;
        var upgraded = ordinary(android(keys));
        assertEquals(ANDROID_HARDWARE, upgraded.protection());
        assertArrayEquals(first.key(), upgraded.key());
        assertEquals(1, keys.provisions);
    }

    @Test public void missingAppKeyCannotTriggerNewKeystoreProvisioning() throws Exception {
        var first = ordinary(android(null));
        var old = Files.readAllBytes(file());
        Files.delete(appKey());
        var keys = new AndroidKeys();
        var store = android(keys);
        assertThrows(DeviceKeyStore.Locked.class, () -> ordinary(store));
        assertEquals(DeviceKeyStore.Check.LOCKED, store.inspect(SERVER, account, first.key()));
        assertFalse(Files.exists(appKey()));
        assertEquals(0, keys.writes);
        assertArrayEquals(old, Files.readAllBytes(file()));
    }

    @Test public void missingSystemAliasAfterUpgradeCannotRevertToTheAppKey() throws Exception {
        var first = ordinary(android(null));
        var keys = new AndroidKeys();
        assertEquals(ANDROID_HARDWARE, ordinary(android(keys)).protection());
        var updated = Files.readAllBytes(file());
        var other = new AndroidKeys();
        assertThrows(DeviceKeyStore.Locked.class, () -> ordinary(android(other)));
        assertThrows(DeviceKeyStore.Locked.class, () -> ordinary(android(null)));
        assertEquals(0, other.writes);
        assertArrayEquals(updated, Files.readAllBytes(file()));
        assertArrayEquals(first.key(), ordinary(android(keys)).key());
    }

    @Test public void keychainToEnclaveRetainsTheExistingFormatAndIdentity() throws Exception {
        var keys = new MacKeys();
        var first = ordinary(mac(keys));
        assertEquals(MAC_KEYCHAIN, first.protection());
        envelope(Files.readAllBytes(file()), 0x534c4b13, first.key(), 2);
        keys.available = true;
        var upgraded = ordinary(mac(keys));
        assertEquals(MAC_ENCLAVE, upgraded.protection());
        assertArrayEquals(first.key(), upgraded.key());
        assertNotEquals(first.fileDigest(), upgraded.fileDigest());
        var updated = Files.readAllBytes(file());
        envelope(updated, 0x534c4b13, first.key(), 1);
        assertArrayEquals(first.key(), ordinary(mac(keys)).key());
        assertArrayEquals(updated, Files.readAllBytes(file()));
        assertEquals(1, keys.hardwareWrites);
        assertEquals(1, keys.softwareWrites);
    }

    @Test public void noEnclaveNeverReencryptsTheSameKeyInSoftware() throws Exception {
        var keys = new MacKeys();
        var first = ordinary(mac(keys));
        var old = Files.readAllBytes(file());
        for (int i = 0; i < 3; i++) {
            var signed = ordinary(mac(keys));
            assertEquals(MAC_KEYCHAIN, signed.protection());
            assertArrayEquals(first.key(), signed.key());
            assertArrayEquals(old, Files.readAllBytes(file()));
        }
        assertEquals(1, keys.softwareWrites);
        assertEquals(0, keys.hardwareWrites);
    }

    @Test public void failedEnclaveReadbackLeavesTheOldKeychainFileUsable() throws Exception {
        var keys = new MacKeys();
        var first = ordinary(mac(keys));
        var old = Files.readAllBytes(file());
        keys.available = true;
        keys.failEnclaveRead = true;
        var fallback = ordinary(mac(keys));
        assertEquals(MAC_KEYCHAIN, fallback.protection());
        assertEquals(first.fileDigest(), fallback.fileDigest());
        assertArrayEquals(first.key(), fallback.key());
        assertArrayEquals(old, Files.readAllBytes(file()));
        assertEquals(1, keys.softwareWrites);
        keys.failEnclaveRead = false;
        assertEquals(MAC_ENCLAVE, ordinary(mac(keys)).protection());
    }

    @Test public void unreadableMacOriginalNeverTriggersAReplacementInEitherDirection() throws Exception {
        var keys = new MacKeys();
        var first = ordinary(mac(keys));
        var old = Files.readAllBytes(file());
        keys.available = true;
        keys.failKeychainRead = true;
        assertThrows(DeviceKeyStore.Locked.class, () -> ordinary(mac(keys)));
        assertEquals(0, keys.hardwareWrites);
        assertArrayEquals(old, Files.readAllBytes(file()));
        keys.failKeychainRead = false;
        assertEquals(MAC_ENCLAVE, ordinary(mac(keys)).protection());
        var updated = Files.readAllBytes(file());
        keys.available = false;
        assertThrows(DeviceKeyStore.Locked.class, () -> ordinary(mac(keys)));
        assertEquals(1, keys.softwareWrites);
        assertArrayEquals(updated, Files.readAllBytes(file()));
        keys.available = true;
        assertArrayEquals(first.key(), ordinary(mac(keys)).key());
    }

    private void inspectionAndPending(DeviceKeyStore initial, DeviceKeyStore improved, Runnable enable,
                                      DeviceKeyStore.Protection expected) throws Exception {
        var first = ordinary(initial);
        var old = Files.readAllBytes(file());
        var next = rotate(initial, SERVER, account, first.key());
        var staged = Files.readAllBytes(sidecar(".pending"));
        var binding = Files.readAllBytes(sidecar(".pending.origin"));
        enable.run();
        assertEquals(DeviceKeyStore.Check.PENDING, improved.inspect(SERVER, account, first.key()));
        var choice = prompt(improved, SERVER, account);
        var original = login(improved, SERVER, account, ORIGINAL, choice);
        var pending = login(improved, SERVER, account, PENDING, choice);
        assertEquals(first.protection(), original.protection());
        assertEquals(first.protection(), pending.protection());
        assertArrayEquals(first.key(), original.key());
        assertArrayEquals(next, pending.key());
        assertArrayEquals(old, Files.readAllBytes(file()));
        assertArrayEquals(staged, Files.readAllBytes(sidecar(".pending")));
        assertArrayEquals(binding, Files.readAllBytes(sidecar(".pending.origin")));
        improved.discard(SERVER, account, next);
        assertEquals(DeviceKeyStore.Check.MATCH, improved.inspect(SERVER, account, first.key()));
        assertArrayEquals(old, Files.readAllBytes(file()));
        var upgraded = ordinary(improved);
        assertEquals(expected, upgraded.protection());
        assertArrayEquals(first.key(), upgraded.key());
    }

    @Test public void androidDefersUpgradeDuringInspectionAndPendingRotation() throws Exception {
        var keys = new AndroidKeys();
        inspectionAndPending(android(null), android(keys), () -> {}, ANDROID_HARDWARE);
        assertEquals(1, keys.writes);
    }

    @Test public void macDefersUpgradeDuringInspectionAndPendingRotation() throws Exception {
        var keys = new MacKeys();
        inspectionAndPending(mac(keys), mac(keys), () -> keys.available = true, MAC_ENCLAVE);
        assertEquals(1, keys.hardwareWrites);
    }

    private void refreshAndRepair(DeviceKeyStore initial, DeviceKeyStore improved, Runnable enable,
                                  DeviceKeyStore.Protection expected) throws Exception {
        var first = ordinary(initial);
        initial.refreshBackup(SERVER, account, first.key(), first.fileDigest());
        var backup = sidecar(".verified.bak");
        var old = Files.readAllBytes(backup);
        enable.run();
        var upgraded = ordinary(improved);
        assertEquals(expected, upgraded.protection());
        assertArrayEquals(first.key(), upgraded.key());
        var current = Files.readAllBytes(file());
        assertArrayEquals(old, Files.readAllBytes(backup));
        assertThrows(DeviceKeyStore.Changed.class,
                () -> improved.refreshBackup(SERVER, account, first.key(), first.fileDigest()));
        assertArrayEquals(old, Files.readAllBytes(backup));
        improved.refreshBackup(SERVER, account, upgraded.key(), upgraded.fileDigest());
        assertArrayEquals(current, Files.readAllBytes(backup));
        byte[] damaged = current.clone();
        damaged[damaged.length - 1] ^= 1;
        Files.write(file(), damaged);
        var observed = assertThrows(DeviceKeyStore.Locked.class, () -> ordinary(improved));
        assertTrue(observed.hasBackup());
        var signed = login(improved, SERVER, account, BACKUP, observed);
        assertEquals(expected, signed.protection());
        assertArrayEquals(first.key(), signed.key());
        assertArrayEquals(damaged, Files.readAllBytes(file()));
        improved.restoreBackup(SERVER, account, signed.key(), observed);
        assertArrayEquals(current, Files.readAllBytes(file()));
        assertEquals(DeviceKeyStore.Check.MATCH, improved.inspect(SERVER, account, signed.key()));
    }

    @Test public void androidBackupRefreshAndRecoveryStayOnTheUpgradedProtection() throws Exception {
        refreshAndRepair(android(null), android(new AndroidKeys()), () -> {}, ANDROID_HARDWARE);
    }

    @Test public void macBackupRefreshAndRecoveryStayOnTheUpgradedProtection() throws Exception {
        var keys = new MacKeys();
        refreshAndRepair(mac(keys), mac(keys), () -> keys.available = true, MAC_ENCLAVE);
    }
}
