package com.securelogin.client;

import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;
import org.junit.After;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceProofs.*;
import static org.junit.Assert.*;

/** Only temporary identities. Exercise the real DPAPI envelope with a controlled TPM provider. */
public class DeviceProtectionStatusTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String SERVER = "bd".repeat(32);
    private final UUID account = UUID.randomUUID();
    private final Provider hardware = new Provider();

    @After public void clearProvider() { hardware.clear(); }

    private DeviceKeyStore store(WindowsDeviceProtection protection) {
        return new DeviceKeyStore(temp.getRoot().toPath().resolve("devices"), protection);
    }

    private static final class Provider implements WindowsDeviceProtection.HardwareKey {
        boolean available;
        int unlocks;
        byte[] value;

        void clear() {
            if (value != null) Arrays.fill(value, (byte) 0);
            value = null;
        }

        @Override public byte[] wrap(byte[] secret) throws IOException {
            if (!available) throw new WindowsTpm.Unavailable("No TPM");
            clear();
            value = secret.clone();
            return new byte[]{7};
        }

        @Override public byte[] unwrap(byte[] blob) throws IOException {
            unlocks++;
            if (!available) throw new IOException("Unavailable");
            assertArrayEquals(new byte[]{7}, blob);
            return value.clone();
        }
    }

    @Test public void portableLoginAndPendingKeyReportFilePermissions() throws Exception {
        var store = store(null);
        var login = active(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.FILE, login.protection());
        var next = rotate(store, SERVER, account, login.key());
        var staged = pending(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.FILE, staged.protection());
        assertArrayEquals(next, staged.key());
    }

    @Test public void migrationReportsVerifiedProtectionWithoutExtraUnlocks() throws Exception {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        byte[] original = active(store(null), SERVER, account).key();
        var store = store(new WindowsDeviceProtection(hardware));
        var migrated = active(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.DPAPI, migrated.protection());
        assertArrayEquals(original, migrated.key());
        assertEquals(DeviceKeyStore.Protection.DPAPI, active(store, SERVER, account).protection());
        assertEquals(0, hardware.unlocks);
        hardware.available = true;
        var upgraded = active(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.TPM, upgraded.protection());
        assertArrayEquals(original, upgraded.key());
        assertEquals(1, hardware.unlocks);
        assertEquals(DeviceKeyStore.Protection.TPM, active(store, SERVER, account).protection());
        assertEquals(2, hardware.unlocks);
    }

    @Test public void selectingOriginalDefersRewrappingUntilPendingFilesAreRetired() throws Exception {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        var store = store(new WindowsDeviceProtection(hardware));
        var current = active(store, SERVER, account);
        var next = rotate(store, SERVER, account, current.key());
        var file = temp.getRoot().toPath().resolve("devices").resolve(SERVER).resolve(account + ".device");
        byte[] before = java.nio.file.Files.readAllBytes(file);
        var observed = prompt(store, SERVER, account);
        hardware.available = true;
        var proof = login(store, SERVER, account, DeviceKeyStore.Source.ORIGINAL, observed);
        assertEquals(DeviceKeyStore.Protection.DPAPI, proof.protection());
        assertArrayEquals(current.key(), proof.key());
        assertArrayEquals(before, java.nio.file.Files.readAllBytes(file));
        assertArrayEquals(next, pending(store, SERVER, account).key());
        store.keepOriginal(SERVER, account, proof.key(), observed.sidecars);
        var upgraded = active(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.TPM, upgraded.protection());
        assertArrayEquals(current.key(), upgraded.key());
    }

    @Test public void pendingAndRecoveryReportSelectedKeyEvenWhenOriginalDiffers() throws Exception {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        var store = store(new WindowsDeviceProtection(hardware));
        var current = active(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.DPAPI, current.protection());
        hardware.available = true;
        byte[] next = rotate(store, SERVER, account, current.key());
        var staged = pending(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.TPM, staged.protection());
        assertArrayEquals(next, staged.key());
        assertEquals(2, hardware.unlocks);
        store.promote(SERVER, account, next);
        hardware.available = false;
        var locked = assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
        var recovered = recover(store, SERVER, account, locked);
        assertEquals(DeviceKeyStore.Protection.DPAPI, recovered.protection());
        var resumed = pending(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.DPAPI, resumed.protection());
        assertArrayEquals(recovered.key(), resumed.key());
    }
}
