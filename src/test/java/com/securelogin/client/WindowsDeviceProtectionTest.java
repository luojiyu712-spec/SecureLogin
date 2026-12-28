package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.Signature;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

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

    private void checkProof(KeyPair pair, byte[] originalPublicKey) throws Exception {
        var challenge = DeviceChallenge.create(SERVER, account, DeviceChallenge.Mode.LOGIN, System.currentTimeMillis() + 30000);
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(challenge.signingBytes(originalPublicKey));
        assertTrue(challenge.verify(originalPublicKey, signer.sign()));
    }

    private static void assertProtected(byte[] stored, KeyPair pair) {
        assertEquals(0x534c4b02, ByteBuffer.wrap(stored).getInt());
        byte[] secret = pair.getPrivate().getEncoded();
        for (int i = 0; i <= stored.length - secret.length; i++)
            assertFalse(Arrays.equals(stored, i, i + secret.length, secret, 0, secret.length));
    }

    @Test public void noTpmCreatesEncryptedStableKeyForSameWindowsUser() throws Exception {
        var original = store(NO_TPM).loadOrCreate(SERVER, account);
        byte[] encrypted = Files.readAllBytes(file);
        assertProtected(encrypted, original);
        var reopened = store(NO_TPM).loadOrCreate(SERVER, account);
        checkProof(reopened, original.getPublic().getEncoded());
        assertArrayEquals(encrypted, Files.readAllBytes(file));
        assertThrows(DeviceKeyStore.Locked.class, () -> new DeviceKeyStore(root, null).loadOrCreate(SERVER, account));
        assertArrayEquals(encrypted, Files.readAllBytes(file));
    }

    @Test public void legacyMigrationKeepsIdentityUnderConcurrentFirstLogin() throws Exception {
        KeyPair original = new DeviceKeyStore(root, null).loadOrCreate(SERVER, account);
        assertEquals(0x534c4b01, ByteBuffer.wrap(Files.readAllBytes(file)).getInt());
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> store(NO_TPM).loadOrCreate(SERVER, account));
            var second = pool.submit(() -> store(NO_TPM).loadOrCreate(SERVER, account));
            checkProof(first.get(15, TimeUnit.SECONDS), original.getPublic().getEncoded());
            checkProof(second.get(15, TimeUnit.SECONDS), original.getPublic().getEncoded());
        } finally {
            pool.shutdownNow();
        }
        assertProtected(Files.readAllBytes(file), original);
        try (var entries = Files.list(file.getParent())) {
            assertTrue(entries.allMatch(p -> p.equals(file) || p.getFileName().toString().equals(".create.lock")));
        }
    }

    @Test public void wrongAccountServerModeAndModifiedDataAreRejected() throws Exception {
        var store = store(NO_TPM);
        var key = store.loadOrCreate(SERVER, account);
        byte[] encrypted = Files.readAllBytes(file);
        UUID other = UUID.randomUUID();
        Path otherFile = file.resolveSibling(other + ".device");
        Files.copy(file, otherFile);
        assertThrows(DeviceKeyStore.Locked.class, () -> store.loadOrCreate(SERVER, other));
        assertArrayEquals(encrypted, Files.readAllBytes(otherFile));
        String otherServer = "a3".repeat(32);
        Files.copy(file, Files.createDirectory(root.resolve(otherServer)).resolve(file.getFileName()));
        assertThrows(DeviceKeyStore.Locked.class, () -> store.loadOrCreate(otherServer, account));
        for (int index : new int[]{8 + key.getPublic().getEncoded().length, encrypted.length - 1}) {
            byte[] altered = encrypted.clone();
            altered[index] ^= 3;
            Files.write(file, altered);
            assertThrows(DeviceKeyStore.Locked.class, () -> store.loadOrCreate(SERVER, account));
            assertArrayEquals(altered, Files.readAllBytes(file));
        }
    }

    @Test public void failedProtectionOrReadbackDoesNotReplaceLegacyOrCreatePlaintext() throws Exception {
        var broken = store(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] data) throws IOException { throw new IOException("Access denied"); }
            @Override public byte[] unwrap(byte[] data) { throw new AssertionError(); }
        });
        assertThrows(IOException.class, () -> broken.loadOrCreate(SERVER, account));
        assertTrue(Files.notExists(file));
        new DeviceKeyStore(root, null).loadOrCreate(SERVER, account);
        byte[] before = Files.readAllBytes(file);
        assertThrows(IOException.class, () -> broken.loadOrCreate(SERVER, account));
        assertArrayEquals(before, Files.readAllBytes(file));
        var cannotReopen = store(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] data) { return new byte[256]; }
            @Override public byte[] unwrap(byte[] data) throws IOException { throw new IOException("Failed readback"); }
        });
        var error = assertThrows(IOException.class, () -> cannotReopen.loadOrCreate(SERVER, account));
        assertFalse(error instanceof DeviceKeyStore.Locked);
        assertArrayEquals(before, Files.readAllBytes(file));
        try (var paths = Files.list(file.getParent())) {
            assertFalse(paths.anyMatch(p -> p.toString().endsWith(".tmp")));
        }
    }

    @Test public void failedOptionalUpgradeKeepsVerifiedMachineBoundIdentity() throws Exception {
        var original = store(NO_TPM).loadOrCreate(SERVER, account);
        byte[] before = Files.readAllBytes(file);
        var failingUpgrade = store(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] data) { return new byte[256]; }
            @Override public byte[] unwrap(byte[] data) throws IOException { throw new IOException("TPM not ready"); }
        });
        checkProof(failingUpgrade.loadOrCreate(SERVER, account), original.getPublic().getEncoded());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test public void dpapiUpgradesOnceAndMissingTpmCannotCauseDowngrade() throws Exception {
        var original = store(NO_TPM).loadOrCreate(SERVER, account);
        byte[] before = Files.readAllBytes(file);
        // Stand-in for a provider becoming available. WindowsTpmTest uses actual TPM keys.
        var hardware = new WindowsDeviceProtection.HardwareKey() {
            private byte[] value;
            @Override public byte[] wrap(byte[] secret) {
                assertNull(value);
                value = secret.clone();
                return new byte[]{5};
            }
            @Override public byte[] unwrap(byte[] ciphertext) {
                assertArrayEquals(new byte[]{5}, ciphertext);
                return value.clone();
            }
        };
        checkProof(store(hardware).loadOrCreate(SERVER, account), original.getPublic().getEncoded());
        byte[] after = Files.readAllBytes(file);
        assertFalse(Arrays.equals(before, after));
        assertProtected(after, original);
        assertThrows(DeviceKeyStore.Locked.class, () -> store(NO_TPM).loadOrCreate(SERVER, account));
        assertArrayEquals(after, Files.readAllBytes(file));
        checkProof(store(hardware).loadOrCreate(SERVER, account), original.getPublic().getEncoded());
    }
}
