package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Protection.*;
import static com.securelogin.client.DeviceProofs.*;
import static org.junit.Assert.*;

/** Exercise Windows DPAPI with independent TPM read and write availability. */
public class DeviceRotationProtectionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String SERVER = "ac".repeat(32);
    private final UUID account = UUID.randomUUID();
    private final Provider hardware = new Provider();
    private DeviceKeyStore store;
    private Path file;

    @Before public void setUp() {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        Path root = temp.getRoot().toPath().resolve("devices");
        store = new DeviceKeyStore(root, new WindowsDeviceProtection(hardware));
        file = root.resolve(SERVER).resolve(account + ".device");
    }

    @After public void clear() {
        for (byte[] key : hardware.keys) Arrays.fill(key, (byte) 0);
        hardware.keys.clear();
    }

    private static final class Provider implements WindowsDeviceProtection.HardwareKey {
        final ArrayList<byte[]> keys = new ArrayList<>();
        boolean canWrap = true, canUnwrap = true;
        int failedWraps;

        @Override public byte[] wrap(byte[] secret) throws IOException {
            if (!canWrap) {
                failedWraps++;
                throw new WindowsTpm.Unavailable("TPM temporarily unavailable");
            }
            keys.add(secret.clone());
            return new byte[]{(byte) (keys.size() - 1)};
        }

        @Override public byte[] unwrap(byte[] blob) throws IOException {
            if (!canUnwrap) throw new IOException("Original TPM unavailable");
            assertEquals(1, blob.length);
            return keys.get(Byte.toUnsignedInt(blob[0])).clone();
        }
    }

    private void assertNoPendingFiles() {
        assertTrue(Files.notExists(file.resolveSibling(account + ".device.pending")));
        assertTrue(Files.notExists(file.resolveSibling(account + ".device.pending.origin")));
    }

    @Test public void lostTpmDuringRotationLeavesOriginalIntactAndCanRetry() throws Exception {
        var original = active(store, SERVER, account);
        assertEquals(TPM, original.protection());
        byte[] before = Files.readAllBytes(file);
        // Reading the original succeeds. Only wrapping the new private key fails.
        hardware.canWrap = false;
        assertThrows(IOException.class, () -> rotate(store, SERVER, account, original.key()));
        assertEquals(1, hardware.failedWraps);
        assertNoPendingFiles();
        assertArrayEquals(before, Files.readAllBytes(file));
        assertArrayEquals(original.key(), active(store, SERVER, account).key());

        hardware.canWrap = true;
        assertRotation(original);
    }

    @Test public void dpapiDeviceStillRotatesWithoutTpm() throws Exception {
        hardware.canWrap = hardware.canUnwrap = false;
        var original = active(store, SERVER, account);
        assertEquals(DPAPI, original.protection());
        assertRotation(original);
    }

    private void assertRotation(DeviceKeyStore.LoginProof original) throws Exception {
        byte[] next = rotate(store, SERVER, account, original.key());
        assertFalse(Arrays.equals(original.key(), next));
        var staged = pending(store, SERVER, account);
        assertEquals(original.protection(), staged.protection());
        assertArrayEquals(next, staged.key());
        store.promote(SERVER, account, next);
        assertNoPendingFiles();
        var login = active(store, SERVER, account);
        assertEquals(original.protection(), login.protection());
        assertArrayEquals(next, login.key());
    }

    @Test public void explicitRecoveryOnAnotherDeviceCanStillUseDpapi() throws Exception {
        var original = active(store, SERVER, account);
        assertEquals(TPM, original.protection());
        byte[] before = Files.readAllBytes(file);
        hardware.canWrap = hardware.canUnwrap = false;
        var locked = assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
        var replacement = recover(store, SERVER, account, locked);
        assertEquals(DPAPI, replacement.protection());
        assertFalse(Arrays.equals(original.key(), replacement.key()));
        assertArrayEquals(before, Files.readAllBytes(file));
        store.promote(SERVER, account, replacement.key());
        assertNoPendingFiles();
        var login = active(store, SERVER, account);
        assertEquals(DPAPI, login.protection());
        assertArrayEquals(replacement.key(), login.key());
        try (var files = Files.list(file.getParent())) {
            var backups = files.filter(p -> p.toString().endsWith(".locked.bak")).toList();
            assertEquals(1, backups.size());
            assertArrayEquals(before, Files.readAllBytes(backups.get(0)));
        }
    }
}
