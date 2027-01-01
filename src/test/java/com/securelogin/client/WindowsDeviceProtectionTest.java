package com.securelogin.client;

import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceProofs.active;
import static org.junit.Assert.*;

/** Real Windows DPAPI, with controlled provider states for failure and migration tests. */
public class WindowsDeviceProtectionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String SERVER = "b2".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root;
    private Path file;

    @Before public void setUp() {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        root = temp.getRoot().toPath().resolve("devices");
        file = root.resolve(SERVER).resolve(account + ".device");
    }

    private static final WindowsDeviceProtection.HardwareKey NO_TPM = new WindowsDeviceProtection.HardwareKey() {
        @Override public byte[] wrap(byte[] secret) throws IOException { throw new WindowsTpm.Unavailable("No TPM"); }
        @Override public byte[] unwrap(byte[] data) throws IOException { throw new IOException("No TPM"); }
    };

    private DeviceKeyStore store(WindowsDeviceProtection.HardwareKey hardware) {
        return new DeviceKeyStore(root, new WindowsDeviceProtection(hardware));
    }

    // Observe only synthetic test keys at the provider boundary.
    private static final class ObservedKey implements WindowsDeviceProtection.HardwareKey, AutoCloseable {
        private final boolean available;
        private byte[] expected;
        private byte[] input;

        ObservedKey(boolean available) { this.available = available; }

        @Override public byte[] wrap(byte[] secret) throws IOException {
            if (expected == null) expected = secret.clone();
            else {
                assertFalse("A TPM-protected key should not be rewrapped", available);
                assertTrue(Arrays.equals(expected, secret));
            }
            input = secret;
            if (!available) throw new WindowsTpm.Unavailable("No TPM");
            return new byte[]{5};
        }

        @Override public byte[] unwrap(byte[] ciphertext) {
            assertTrue(available);
            assertArrayEquals(new byte[]{5}, ciphertext);
            return expected.clone();
        }

        void assertProtected(byte[] stored) {
            assertEquals(0x534c4b02, ByteBuffer.wrap(stored).getInt());
            assertNotNull(expected);
            assertTrue(expected.length > 0 && expected.length < stored.length);
            assertTrue("Provider input was not cleared", Arrays.equals(new byte[expected.length], input));
            for (int i = 0; i <= stored.length - expected.length; i++)
                assertFalse(Arrays.equals(stored, i, i + expected.length, expected, 0, expected.length));
        }

        @Override public void close() {
            if (expected != null) Arrays.fill(expected, (byte) 0);
            if (input != null) Arrays.fill(input, (byte) 0);
        }
    }

    @Test public void noTpmCreatesEncryptedStableKeyForSameWindowsUser() throws Exception {
        try (var hardware = new ObservedKey(false)) {
            var original = active(store(hardware), SERVER, account);
            assertEquals(DeviceKeyStore.Protection.DPAPI, original.protection());
            byte[] encrypted = Files.readAllBytes(file);
            hardware.assertProtected(encrypted);
            assertArrayEquals(original.key(), active(store(NO_TPM), SERVER, account).key());
            assertArrayEquals(encrypted, Files.readAllBytes(file));
            assertThrows(DeviceKeyStore.Locked.class, () -> active(new DeviceKeyStore(root, null), SERVER, account));
            assertArrayEquals(encrypted, Files.readAllBytes(file));
        }
    }

    @Test public void legacyMigrationKeepsIdentityUnderConcurrentFirstLogin() throws Exception {
        var original = active(new DeviceKeyStore(root, null), SERVER, account);
        try (var in = new DataInputStream(Files.newInputStream(file))) {
            assertEquals(0x534c4b01, in.readInt());
        }
        var pool = Executors.newFixedThreadPool(2);
        try (var hardware = new ObservedKey(false)) {
            var first = pool.submit(() -> active(store(hardware), SERVER, account));
            var second = pool.submit(() -> active(store(hardware), SERVER, account));
            assertArrayEquals(original.key(), first.get(15, TimeUnit.SECONDS).key());
            assertArrayEquals(original.key(), second.get(15, TimeUnit.SECONDS).key());
            hardware.assertProtected(Files.readAllBytes(file));
        } finally {
            pool.shutdownNow();
        }
        try (var entries = Files.list(file.getParent())) {
            assertTrue(entries.allMatch(p -> p.equals(file) || p.getFileName().toString().equals(".create.lock")));
        }
    }

    @Test public void wrongAccountServerModeAndModifiedDataAreRejected() throws Exception {
        var store = store(NO_TPM);
        var proof = active(store, SERVER, account);
        byte[] encrypted = Files.readAllBytes(file);
        UUID other = UUID.randomUUID();
        Path otherFile = file.resolveSibling(other + ".device");
        Files.copy(file, otherFile);
        assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, other));
        assertArrayEquals(encrypted, Files.readAllBytes(otherFile));
        String otherServer = "a3".repeat(32);
        Files.copy(file, Files.createDirectory(root.resolve(otherServer)).resolve(file.getFileName()));
        assertThrows(DeviceKeyStore.Locked.class, () -> active(store, otherServer, account));
        for (int index : new int[]{8 + proof.key().length, encrypted.length - 1}) {
            byte[] altered = encrypted.clone();
            altered[index] ^= 3;
            Files.write(file, altered);
            assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
            assertArrayEquals(altered, Files.readAllBytes(file));
        }
    }

    @Test public void failedProtectionOrReadbackDoesNotReplaceLegacyOrCreatePlaintext() throws Exception {
        var broken = store(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] data) throws IOException { throw new IOException("Access denied"); }
            @Override public byte[] unwrap(byte[] data) { throw new AssertionError(); }
        });
        assertThrows(IOException.class, () -> active(broken, SERVER, account));
        assertTrue(Files.notExists(file));
        active(new DeviceKeyStore(root, null), SERVER, account);
        byte[] before = Files.readAllBytes(file);
        try {
            assertThrows(IOException.class, () -> active(broken, SERVER, account));
            assertLegacyUnchanged(before);
            var cannotReopen = store(new WindowsDeviceProtection.HardwareKey() {
                @Override public byte[] wrap(byte[] data) { return new byte[256]; }
                @Override public byte[] unwrap(byte[] data) throws IOException { throw new IOException("Failed readback"); }
            });
            var error = assertThrows(IOException.class, () -> active(cannotReopen, SERVER, account));
            assertFalse(error instanceof DeviceKeyStore.Locked);
            assertLegacyUnchanged(before);
        } finally {
            Arrays.fill(before, (byte) 0);
        }
        try (var paths = Files.list(file.getParent())) {
            assertFalse(paths.anyMatch(p -> p.toString().endsWith(".tmp")));
        }
    }

    private void assertLegacyUnchanged(byte[] before) throws IOException {
        byte[] current = Files.readAllBytes(file);
        try {
            assertTrue(Arrays.equals(before, current));
        } finally {
            Arrays.fill(current, (byte) 0);
        }
    }

    @Test public void failedOptionalUpgradeKeepsVerifiedMachineBoundIdentity() throws Exception {
        var original = active(store(NO_TPM), SERVER, account);
        byte[] before = Files.readAllBytes(file);
        var failingUpgrade = store(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] data) { return new byte[256]; }
            @Override public byte[] unwrap(byte[] data) throws IOException { throw new IOException("TPM not ready"); }
        });
        var reopened = active(failingUpgrade, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.DPAPI, reopened.protection());
        assertArrayEquals(original.key(), reopened.key());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test public void dpapiUpgradesOnceAndMissingTpmCannotCauseDowngrade() throws Exception {
        var original = active(store(NO_TPM), SERVER, account);
        byte[] before = Files.readAllBytes(file);
        // Stand-in for a provider becoming available. WindowsTpmTest uses actual TPM keys.
        try (var hardware = new ObservedKey(true)) {
            var upgraded = active(store(hardware), SERVER, account);
            assertEquals(DeviceKeyStore.Protection.TPM, upgraded.protection());
            assertArrayEquals(original.key(), upgraded.key());
            byte[] after = Files.readAllBytes(file);
            assertFalse(Arrays.equals(before, after));
            hardware.assertProtected(after);
            assertThrows(DeviceKeyStore.Locked.class, () -> active(store(NO_TPM), SERVER, account));
            assertArrayEquals(after, Files.readAllBytes(file));
            assertArrayEquals(original.key(), active(store(hardware), SERVER, account).key());
        }
    }
}
