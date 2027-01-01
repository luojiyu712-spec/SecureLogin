package com.securelogin.client;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceProofs.*;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.Assert.*;

public class DeviceKeyRotationTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "be".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path key() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path candidate() { return key().resolveSibling(account + ".device.pending"); }
    private Path origin() { return key().resolveSibling(account + ".device.pending.origin"); }
    private DeviceKeyStore store() { return new DeviceKeyStore(root(), null); }
    private Path snapshot(Path file) throws IOException {
        return Files.copy(file, folder.newFile().toPath(), REPLACE_EXISTING);
    }

    @Test public void rotationSurvivesRestartAndPromotesOnlyTheConfirmedCandidate() throws Exception {
        assertFalse(store().hasPending(SERVER, account));
        assertFalse(Files.exists(root()));
        byte[] first = active(store(), SERVER, account).key();
        Path original = snapshot(key());
        assertThrows(IOException.class, () -> rotate(store(), SERVER, account, new byte[44]));
        assertFalse(store().hasPending(SERVER, account));
        var next = rotate(store(), SERVER, account, first);
        assertFalse(Arrays.equals(first, next));
        assertTrue(store().hasPending(SERVER, account));
        assertFalse(store().hasPending(SERVER, UUID.randomUUID()));
        assertFalse(store().hasPending("cd".repeat(32), account));
        assertArrayEquals(first, active(store(), SERVER, account).key());
        assertThrows(IOException.class, () -> rotate(store(), SERVER, account, first));
        assertThrows(IOException.class, () -> store().promote(SERVER, account, first));
        assertThrows(IOException.class, () -> store().discard(SERVER, account, first));
        assertEquals(-1L, Files.mismatch(original, key()));
        assertArrayEquals(next, pending(store(), SERVER, account).key());
        Path staged = snapshot(candidate());
        store().promote(SERVER, account, next);
        assertEquals(-1L, Files.mismatch(staged, key()));
        assertArrayEquals(next, active(store(), SERVER, account).key());
        assertFalse(store().hasPending(SERVER, account));
        assertFalse(Files.exists(origin()));
        assertTrue(backups().isEmpty());
        assertThrows(IOException.class, () -> rotate(store(), SERVER, account, first));
    }

    @Test public void cancellationAndDelayedResponsesNeverReplaceAnUnrelatedStage() throws Exception {
        byte[] first = active(store(), SERVER, account).key();
        Path original = snapshot(key());
        byte[] abandoned = rotate(store(), SERVER, account, first);
        store().discard(SERVER, account, abandoned);
        assertFalse(store().hasPending(SERVER, account));
        assertFalse(Files.exists(origin()));
        // A crash between writing the digest and publishing a candidate leaves only an inert digest.
        Files.write(origin(), new byte[33]);
        assertFalse(store().hasPending(SERVER, account));
        byte[] later = rotate(store(), SERVER, account, first);
        assertThrows(IOException.class, () -> store().discard(SERVER, account, abandoned));
        assertThrows(IOException.class, () -> store().promote(SERVER, account, abandoned));
        assertArrayEquals(later, pending(store(), SERVER, account).key());
        assertEquals(-1L, Files.mismatch(original, key()));
    }

    @Test public void anotherLauncherCanNeitherOverwriteNorForkThePendingIdentity() throws Exception {
        byte[] first = active(store(), SERVER, account).key();
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            Callable<byte[]> stage = () -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                try {
                    return rotate(store(), SERVER, account, first);
                } catch (IOException alreadyPending) {
                    assertTrue(store().hasPending(SERVER, account));
                    return null;
                }
            };
            var a = pool.submit(stage);
            var b = pool.submit(stage);
            start.countDown();
            var one = a.get(15, TimeUnit.SECONDS);
            var two = b.get(15, TimeUnit.SECONDS);
            assertTrue((one == null) != (two == null));
            assertArrayEquals(one != null ? one : two, pending(store(), SERVER, account).key());
            assertArrayEquals(first, active(store(), SERVER, account).key());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void staleOrDamagedPendingDataCannotReplaceTheOriginal() throws Exception {
        byte[] first = active(store(), SERVER, account).key();
        Path original = snapshot(key());
        byte[] next = rotate(store(), SERVER, account, first);
        byte[] binding = Files.readAllBytes(origin());
        Files.write(origin(), new byte[]{1});
        assertThrows(IOException.class, () -> pending(store(), SERVER, account));
        assertThrows(IOException.class, () -> store().promote(SERVER, account, next));
        assertArrayEquals(first, active(store(), SERVER, account).key());
        Files.write(origin(), binding);
        Files.delete(key());
        assertThrows(IOException.class, () -> active(store(), SERVER, account));
        assertFalse(Files.exists(key()));
        UUID otherId = UUID.randomUUID();
        byte[] other = active(store(), SERVER, otherId).key();
        Files.copy(key().resolveSibling(otherId + ".device"), key());
        assertThrows(IOException.class, () -> store().promote(SERVER, account, next));
        assertArrayEquals(other, active(store(), SERVER, account).key());
        Files.copy(original, key(), REPLACE_EXISTING);
        Files.write(candidate(), new byte[]{2, 3});
        assertThrows(IOException.class, () -> pending(store(), SERVER, account));
        assertThrows(IOException.class, () -> store().promote(SERVER, account, next));
        assertEquals(-1L, Files.mismatch(original, key()));
    }

    @Test public void explicitOriginalLoginPreservesDamagedCandidateAndReleasesSlot() throws Exception {
        var original = active(store(), SERVER, account).key();
        rotate(store(), SERVER, account, original);
        Files.delete(origin());
        var stale = prompt(store(), SERVER, account).sidecars;
        byte[] broken = {9, 8, 7};
        Files.write(candidate(), broken);
        assertThrows(IOException.class, () -> store().keepOriginal(SERVER, account, original, stale));
        var snapshot = prompt(store(), SERVER, account).sidecars;
        assertThrows(IOException.class, () -> store().keepOriginal(SERVER, account, new byte[44], snapshot));
        store().keepOriginal(SERVER, account, original, snapshot);
        assertFalse(store().hasPending(SERVER, account));
        assertArrayEquals(original, active(store(), SERVER, account).key());
        try (var files = Files.list(key().getParent())) {
            var backups = files.filter(p -> p.toString().endsWith(".pending.bak")).toList();
            assertEquals(1, backups.size());
            assertArrayEquals(broken, Files.readAllBytes(backups.get(0)));
        }
        assertNotNull(rotate(store(), SERVER, account, original));
    }

    private void rejectBothChoices(DeviceKeyStore.PendingChoice observed) {
        for (var source : List.of(DeviceKeyStore.Source.ORIGINAL, DeviceKeyStore.Source.PENDING))
            assertThrows(DeviceKeyStore.Changed.class, () -> login(store(), SERVER, account, source, observed));
    }

    @Test public void replacingCandidateWhileChoosingNeverSignsOrArchivesAnotherAttempt() throws Exception {
        var original = active(store(), SERVER, account).key();
        var first = rotate(store(), SERVER, account, original);
        var observed = prompt(store(), SERVER, account);
        store().discard(SERVER, account, first);
        var second = rotate(store(), SERVER, account, original);
        var staged = snapshot(candidate());
        var binding = snapshot(origin());
        rejectBothChoices(observed);
        assertThrows(DeviceKeyStore.Changed.class, () -> store().keepOriginal(SERVER, account, original, observed.sidecars));
        assertEquals(-1L, Files.mismatch(staged, candidate()));
        assertEquals(-1L, Files.mismatch(binding, origin()));
        assertArrayEquals(second, pending(store(), SERVER, account).key());
    }

    @Test public void changingOnlyTheBindingStopsSigningAndLateArchival() throws Exception {
        var original = active(store(), SERVER, account).key();
        rotate(store(), SERVER, account, original);
        var observed = prompt(store(), SERVER, account);
        var proof = login(store(), SERVER, account, DeviceKeyStore.Source.ORIGINAL, observed);
        assertArrayEquals(original, proof.key());
        var binding = snapshot(origin());
        Files.delete(origin());
        rejectBothChoices(observed);
        assertThrows(DeviceKeyStore.Changed.class, () -> store().keepOriginal(SERVER, account, proof.key(), observed.sidecars));
        var withoutBinding = prompt(store(), SERVER, account);
        Files.copy(binding, origin());
        rejectBothChoices(withoutBinding);
        Files.write(origin(), new byte[33]);
        rejectBothChoices(observed);
        assertTrue(Files.isRegularFile(candidate()));
    }

    @Test public void originalCannotRecreateFilesRemovedAfterPrompt() throws Exception {
        var original = active(store(), SERVER, account).key();
        var next = rotate(store(), SERVER, account, original);
        var observed = prompt(store(), SERVER, account);
        store().discard(SERVER, account, next);
        rejectBothChoices(observed);
        Files.delete(key());
        rejectBothChoices(observed);
        assertTrue(Files.notExists(key()));
        assertTrue(Files.notExists(candidate()));
        assertTrue(Files.notExists(origin()));
    }

    @Test public void replacingOnlyTheOriginalOrCompletingInAnotherLauncherRequiresFreshChoice() throws Exception {
        var original = active(store(), SERVER, account).key();
        var next = rotate(store(), SERVER, account, original);
        var observed = prompt(store(), SERVER, account);
        var saved = snapshot(key());
        Files.copy(candidate(), key(), REPLACE_EXISTING);
        rejectBothChoices(observed);
        Files.copy(saved, key(), REPLACE_EXISTING);
        store().promote(SERVER, account, next);
        rejectBothChoices(observed);
        assertArrayEquals(next, active(store(), SERVER, account).key());
    }

    @Test public void oversizedCandidateAllowsOnlyOriginalWithoutAutomaticArchival() throws Exception {
        var original = active(store(), SERVER, account).key();
        Files.write(candidate(), new byte[10_000]);
        var observed = prompt(store(), SERVER, account);
        assertNull(observed.sidecars);
        assertThrows(DeviceKeyStore.Changed.class,
                () -> login(store(), SERVER, account, DeviceKeyStore.Source.PENDING, observed));
        assertArrayEquals(original, login(store(), SERVER, account, DeviceKeyStore.Source.ORIGINAL, observed).key());
        assertEquals(10_000, Files.size(candidate()));
    }

    private List<Path> backups() throws IOException {
        try (var files = Files.list(key().getParent())) {
            return files.filter(p -> p.toString().endsWith(".locked.bak")).toList();
        }
    }

    private byte[] lockedFile() throws Exception {
        // Well-formed header but no decryptable ciphertext. Never use any real device file.
        byte[] publicKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded();
        try (var out = new DataOutputStream(Files.newOutputStream(key()))) {
            out.writeInt(0x534c4b02);
            out.writeShort(publicKey.length);
            out.write(publicKey);
            out.writeShort(1);
            out.writeByte(0);
        }
        return Files.readAllBytes(key());
    }

    @Test public void recoveryRequiresTheSameLockedFileAndBacksUpOnlyOnSuccess() throws Exception {
        active(store(), SERVER, account);
        Path usable = snapshot(key());
        byte[] locked = lockedFile();
        var observed = assertThrows(DeviceKeyStore.Locked.class, () -> active(store(), SERVER, account));
        lockedFile();
        assertThrows(IOException.class, () -> recover(store(), SERVER, account, observed));
        Files.copy(usable, key(), REPLACE_EXISTING);
        assertThrows(IOException.class, () -> recover(store(), SERVER, account, observed));
        assertFalse(store().hasPending(SERVER, account));
        Files.write(key(), locked);
        byte[] next = recover(store(), SERVER, account, observed).key();
        assertThrows(IOException.class, () -> recover(store(), SERVER, account, observed));
        assertArrayEquals(next, pending(store(), SERVER, account).key());
        assertTrue(backups().isEmpty());
        byte[] replaced = lockedFile();
        assertThrows(IOException.class, () -> store().promote(SERVER, account, next));
        assertArrayEquals(replaced, Files.readAllBytes(key()));
        assertTrue(backups().isEmpty());
        Files.write(key(), locked);
        store().promote(SERVER, account, next);
        assertEquals(1, backups().size());
        assertArrayEquals(locked, Files.readAllBytes(backups().get(0)));
        assertArrayEquals(next, active(store(), SERVER, account).key());
        assertFalse(store().hasPending(SERVER, account));
    }

    @Test public void windowsCandidatesStayEncryptedForRotationAndRecovery() throws Exception {
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '\\');
        try (var hardware = new MissingTpm()) {
            var store = new DeviceKeyStore(root(), new WindowsDeviceProtection(hardware));
            byte[] first = active(store, SERVER, account).key();
            byte[] next = rotate(store, SERVER, account, first);
            hardware.assertEncrypted(candidate(), next);
            var staged = pending(store, SERVER, account);
            assertEquals(DeviceKeyStore.Protection.DPAPI, staged.protection());
            assertArrayEquals(next, staged.key());
            store.promote(SERVER, account, next);
            hardware.assertEncrypted(key(), next);
            UUID foreign = UUID.randomUUID();
            active(store, SERVER, foreign);
            byte[] locked = Files.readAllBytes(key().resolveSibling(foreign + ".device"));
            Files.write(key(), locked);
            var observed = assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
            var recovery = recover(store, SERVER, account, observed);
            assertEquals(DeviceKeyStore.Protection.DPAPI, recovery.protection());
            hardware.assertEncrypted(candidate(), recovery.key());
            assertArrayEquals(locked, Files.readAllBytes(key()));
            store.promote(SERVER, account, recovery.key());
            hardware.assertEncrypted(key(), recovery.key());
            assertArrayEquals(locked, Files.readAllBytes(backups().get(0)));
            assertArrayEquals(recovery.key(), active(store, SERVER, account).key());
        }
    }

    /** Observe only the synthetic input to the missing TPM, then let Windows use real DPAPI. */
    private static final class MissingTpm implements WindowsDeviceProtection.HardwareKey, AutoCloseable {
        private byte[] secret;

        @Override public byte[] wrap(byte[] input) throws IOException {
            close();
            secret = input.clone();
            throw new WindowsTpm.Unavailable("No TPM");
        }

        @Override public byte[] unwrap(byte[] data) { throw new AssertionError(); }

        void assertEncrypted(Path path, byte[] key) throws IOException {
            assertNotNull(secret);
            byte[] bytes = Files.readAllBytes(path);
            try {
                var header = java.nio.ByteBuffer.wrap(bytes);
                assertEquals(0x534c4b02, header.getInt());
                assertEquals(key.length, header.getShort());
                assertTrue(Arrays.equals(bytes, 6, 6 + key.length, key, 0, key.length));
                for (int i = 0; i <= bytes.length - secret.length; i++)
                    assertFalse(Arrays.equals(bytes, i, i + secret.length, secret, 0, secret.length));
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

        @Override public void close() {
            if (secret != null) Arrays.fill(secret, (byte) 0);
            secret = null;
        }
    }
}
