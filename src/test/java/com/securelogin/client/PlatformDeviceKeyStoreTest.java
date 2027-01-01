package com.securelogin.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Protection.*;
import static com.securelogin.client.DeviceProofs.*;
import static org.junit.Assert.*;

/** Real file/Ed25519/AES operations, with only the Android system key service substituted. */
public class PlatformDeviceKeyStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "7b".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path file() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path appKey() { return root().getParent().resolve(".android-wrap-v1"); }
    private DeviceKeyStore portable() { return new DeviceKeyStore(root(), null); }
    private DeviceKeyStore android(AndroidDeviceProtector.SystemKeys keys) {
        return new DeviceKeyStore(root(), null, new AndroidDeviceProtector(root(), keys), 5000);
    }
    private static class Keys implements AndroidDeviceProtector.SystemKeys {
        SecretKey key;
        int created;
        boolean hardware = true;
        boolean locked;
        @Override public SecretKey open(boolean create) throws GeneralSecurityException {
            if (locked) throw new GeneralSecurityException("locked");
            if (key == null && create) {
                key = KeyGenerator.getInstance("AES").generateKey();
                created++;
            }
            if (key == null) throw new GeneralSecurityException("absent");
            return key;
        }
        @Override public boolean hardware(SecretKey key) { return hardware; }
    }

    @Test public void migrationKeepsOriginalIdentityAndDoesNotRepeat() throws Exception {
        var first = active(portable(), SERVER, account);
        var plain = Files.readAllBytes(file());
        var keys = new Keys();
        var migrated = active(android(keys), SERVER, account);
        assertEquals(ANDROID_HARDWARE, migrated.protection());
        assertArrayEquals(first.key(), migrated.key());
        assertNotNull(migrated.fileDigest());
        var after = Files.readAllBytes(file());
        assertNotEquals(ByteBuffer.wrap(plain).getInt(), ByteBuffer.wrap(after).getInt());
        assertEquals(PlatformProtector.ANDROID, ByteBuffer.wrap(after).getInt());
        assertArrayEquals(first.key(), active(android(keys), SERVER, account).key());
        assertArrayEquals(after, Files.readAllBytes(file()));
        assertEquals(1, keys.created);
        assertFalse(Files.exists(appKey()));
    }

    @Test public void keystoreWithoutHardwareIsNeverLabelledHardware() throws Exception {
        var keys = new Keys();
        keys.hardware = false;
        assertEquals(ANDROID_KEYSTORE, active(android(keys), SERVER, account).protection());
        assertEquals(ANDROID_KEYSTORE, active(android(keys), SERVER, account).protection());
    }

    @Test public void lockedOrUnavailableStoreNeverCreatesOrReplacesAnExistingKey() throws Exception {
        var keys = new Keys();
        var first = active(android(keys), SERVER, account);
        var original = Files.readAllBytes(file());
        var other = new Keys();
        keys.locked = true;
        for (var unavailable : new DeviceKeyStore[]{android(keys), android(other), android(null), portable()}) {
            assertEquals(DeviceKeyStore.Check.LOCKED, unavailable.inspect(SERVER, account, first.key()));
            assertThrows(DeviceKeyStore.Locked.class, () -> active(unavailable, SERVER, account));
            assertArrayEquals(original, Files.readAllBytes(file()));
            assertFalse(Files.exists(appKey()));
            assertFalse(unavailable.hasPending(SERVER, account));
        }
        assertEquals(0, other.created);
        keys.locked = false;
        assertArrayEquals(first.key(), active(android(keys), SERVER, account).key());
    }

    @Test public void failedMigrationRetainsExactPortableBytesAndCanRetry() throws Exception {
        var first = active(portable(), SERVER, account);
        var original = Files.readAllBytes(file());
        var failed = new Keys() {
            @Override public SecretKey open(boolean create) throws GeneralSecurityException {
                if (!create) throw new GeneralSecurityException("staged readback failed");
                return super.open(true);
            }
        };
        var stillWorks = active(android(failed), SERVER, account);
        assertEquals(FILE, stillWorks.protection());
        assertArrayEquals(first.key(), stillWorks.key());
        assertArrayEquals(original, Files.readAllBytes(file()));
        var retried = active(android(new Keys()), SERVER, account);
        assertEquals(ANDROID_HARDWARE, retried.protection());
        assertArrayEquals(first.key(), retried.key());
    }

    @Test public void crossServerOrAccountCopyAndCiphertextChangeFailClosed() throws Exception {
        var keys = new Keys();
        var store = android(keys);
        var signed = active(store, SERVER, account);
        var bytes = Files.readAllBytes(file());
        var foreign = UUID.randomUUID();
        Files.copy(file(), file().resolveSibling(foreign + ".device"));
        assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, foreign));
        var server = "86".repeat(32);
        Files.createDirectories(root().resolve(server));
        Files.copy(file(), root().resolve(server).resolve(account + ".device"));
        assertThrows(DeviceKeyStore.Locked.class, () -> active(store, server, account));
        bytes[bytes.length - 1] ^= 1;
        Files.write(file(), bytes);
        assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
        assertEquals(DeviceKeyStore.Check.LOCKED, store.inspect(SERVER, account, signed.key()));
        assertArrayEquals(bytes, Files.readAllBytes(file()));
    }

    @Test public void openJdkFallbackRejectsCopyOfWholeDevicesFolderWithoutAppKey() throws Exception {
        var signed = active(android(null), SERVER, account);
        assertEquals(ANDROID_APP, signed.protection());
        assertEquals(32, Files.size(appKey()));
        assertFalse(appKey().startsWith(root()));
        assertArrayEquals(signed.key(), active(android(null), SERVER, account).key());
        Path other = folder.newFolder().toPath().resolve("devices");
        Path copy = Files.createDirectories(other.resolve(SERVER)).resolve(file().getFileName());
        Files.copy(file(), copy);
        var otherStore = new DeviceKeyStore(other, null, new AndroidDeviceProtector(other, null), 5000);
        assertThrows(DeviceKeyStore.Locked.class, () -> active(otherStore, SERVER, account));
        assertFalse(Files.exists(other.getParent().resolve(".android-wrap-v1")));
        active(otherStore, SERVER, UUID.randomUUID());
        assertThrows(DeviceKeyStore.Locked.class, () -> active(otherStore, SERVER, account));
        assertEquals(-1L, Files.mismatch(file(), copy));
    }

    @Test public void corruptAppKeyIsNotReplacedByLoginOrInspection() throws Exception {
        var signed = active(android(null), SERVER, account);
        var original = Files.readAllBytes(file());
        Files.write(appKey(), new byte[5]);
        assertThrows(DeviceKeyStore.Locked.class, () -> active(android(null), SERVER, account));
        assertEquals(DeviceKeyStore.Check.LOCKED, android(null).inspect(SERVER, account, signed.key()));
        assertEquals(5, Files.size(appKey()));
        assertArrayEquals(original, Files.readAllBytes(file()));
    }

    @Test public void verifiedBackupRepairRequiresServerAcceptance() throws Exception {
        var keys = new Keys();
        var store = android(keys);
        var first = active(store, SERVER, account);
        store.refreshBackup(SERVER, account, first.key(), first.fileDigest());
        var original = Files.readAllBytes(file());
        var damaged = original.clone();
        damaged[damaged.length - 1] ^= 1;
        Files.write(file(), damaged);
        var choice = assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
        assertTrue(choice.hasBackup());
        var verified = login(store, SERVER, account, DeviceKeyStore.Source.BACKUP, choice);
        assertArrayEquals(first.key(), verified.key());
        assertArrayEquals(damaged, Files.readAllBytes(file()));
        store.restoreBackup(SERVER, account, verified.key(), choice);
        assertArrayEquals(original, Files.readAllBytes(file()));
        assertEquals(DeviceKeyStore.Check.MATCH, store.inspect(SERVER, account, first.key()));
    }

    @Test public void recoveryBindsOriginalWhileMovingToAnotherSystem() throws Exception {
        var first = active(android(new Keys()), SERVER, account);
        var old = Files.readAllBytes(file());
        var store = android(null);
        var problem = assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
        var replacement = recover(store, SERVER, account, problem);
        assertFalse(Arrays.equals(first.key(), replacement.key()));
        assertArrayEquals(old, Files.readAllBytes(file()));
        assertArrayEquals(replacement.key(), pending(store, SERVER, account).key());
        assertNotNull(store.promote(SERVER, account, replacement.key()));
        assertArrayEquals(replacement.key(), active(store, SERVER, account).key());
        try (var list = Files.list(file().getParent())) {
            var archive = list.filter(p -> p.toString().endsWith(".locked.bak")).findFirst().orElseThrow();
            assertArrayEquals(old, Files.readAllBytes(archive));
        }
    }

    @Test public void rotationUpgradesAppProtectionAndSurvivesRestart() throws Exception {
        var current = active(android(null), SERVER, account);
        var keys = new Keys();
        var next = rotate(android(keys), SERVER, account, current.key());
        assertArrayEquals(current.key(), active(android(keys), SERVER, account).key());
        assertArrayEquals(next, pending(android(keys), SERVER, account).key());
        android(keys).promote(SERVER, account, next);
        assertEquals(ANDROID_HARDWARE, active(android(keys), SERVER, account).protection());
    }

    @Test public void protectedRotationCannotSilentlyFallBack() throws Exception {
        var keys = new Keys() {
            boolean rotating;
            boolean unlocked;
            @Override public SecretKey open(boolean create) throws GeneralSecurityException {
                // Rotation must open the original once, then seal without provisioning a new alias.
                if (rotating && (create || unlocked)) throw new GeneralSecurityException("cannot seal");
                if (rotating) unlocked = true;
                return super.open(create);
            }
        };
        var original = active(android(keys), SERVER, account);
        var old = Files.readAllBytes(file());
        keys.rotating = true;
        assertThrows(IOException.class, () -> rotate(android(keys), SERVER, account, original.key()));
        assertTrue(keys.unlocked);
        assertFalse(android(keys).hasPending(SERVER, account));
        assertArrayEquals(old, Files.readAllBytes(file()));
        assertFalse(ANDROID_APP.canReplace(ANDROID_HARDWARE));
        assertFalse(MAC_KEYCHAIN.canReplace(MAC_ENCLAVE));
        assertFalse(FILE.canReplace(LINUX_TPM));
        assertFalse(DPAPI.canReplace(TPM));
    }

    @Test public void oldPortablePendingChangeCanStillFinishBeforeMigration() throws Exception {
        var old = active(portable(), SERVER, account);
        var next = rotate(portable(), SERVER, account, old.key());
        var store = android(null);
        assertArrayEquals(old.key(), active(store, SERVER, account).key());
        assertArrayEquals(next, pending(store, SERVER, account).key());
        store.promote(SERVER, account, next);
        var upgraded = active(store, SERVER, account);
        assertArrayEquals(next, upgraded.key());
        assertEquals(ANDROID_APP, upgraded.protection());
    }

    @Test public void appDirectoryRejectsNonDirectoryPathsBeforeKeyCreation() throws Exception {
        Path app = folder.newFolder().toPath();
        assertEquals(app.toRealPath().resolve("no_backup"), DeviceStorage.privateAndroidBase(app));
        Files.createFile(app.resolve("no_backup"));
        assertThrows(IOException.class, () -> DeviceStorage.privateAndroidBase(app));
    }
}
