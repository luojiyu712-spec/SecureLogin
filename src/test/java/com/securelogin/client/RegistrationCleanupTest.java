package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Source.ACTIVE;
import static com.securelogin.network.DeviceChallenge.Mode.*;
import static org.junit.Assert.*;

/** Simulate a stopped registration by releasing its lease without deleting either file. */
public class RegistrationCleanupTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "4a".repeat(32);
    private static final String OTHER = "4b".repeat(32);
    private final UUID account = UUID.randomUUID();
    private final List<DeviceKeyStore.Registration> registrations = new ArrayList<>();
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path file(UUID id) { return root().resolve(SERVER).resolve(id + ".device"); }
    private DeviceKeyStore store() { return new DeviceKeyStore(root(), null); }
    private DeviceKeyStore android() {
        return new DeviceKeyStore(root(), null, new AndroidDeviceProtector(root(), null), 5000);
    }

    @After public void releaseHandles() {
        registrations.forEach(DeviceKeyStore.Registration::release);
    }

    private DeviceKeyStore.LoginProof sign(DeviceKeyStore store, String server, UUID id, DeviceChallenge.Mode mode)
            throws Exception {
        var challenge = DeviceChallenge.create(server, id, mode, System.currentTimeMillis() + 60_000);
        var proof = store.signLogin(challenge, ACTIVE, null);
        if (proof.registration() != null) registrations.add(proof.registration());
        assertTrue(challenge.verify(proof.key(), proof.signature()));
        return proof;
    }

    private static Path lock(Path staged) { return staged.resolveSibling(staged.getFileName() + ".lock"); }

    private static void gone(Path staged) {
        assertTrue(Files.notExists(staged));
        assertTrue(Files.notExists(lock(staged)));
    }

    private Path staged(UUID id) throws IOException {
        String prefix = file(id).getFileName() + ".";
        try (var paths = Files.list(file(id).getParent())) {
            var matches = paths.filter(p -> p.getFileName().toString().startsWith(prefix)
                    && p.toString().endsWith(".registering")).toList();
            assertEquals(1, matches.size());
            var path = matches.get(0);
            assertTrue(Files.isRegularFile(path));
            assertTrue(Files.isRegularFile(lock(path)));
            return path;
        }
    }

    private Path interrupted() throws Exception {
        var proof = sign(store(), SERVER, account, REGISTER);
        var path = staged(account);
        proof.registration().release();
        assertTrue(Files.size(path) > 0);
        assertTrue(Files.size(lock(path)) > 0);
        return path;
    }

    private void retry(String server) throws Exception {
        var proof = sign(store(), server, UUID.randomUUID(), INVITE);
        assertNotNull(proof.registration());
        proof.registration().discard();
    }

    private void preserved(String server, Path path) throws Exception {
        byte[] before = Files.readAllBytes(path);
        byte[] record = Files.readAllBytes(lock(path));
        retry(server);
        assertArrayEquals(before, Files.readAllBytes(path));
        assertArrayEquals(record, Files.readAllBytes(lock(path)));
    }

    @Test public void confirmationRetiresTheLeaseAndKeepsTheAcceptedFile() throws Exception {
        var proof = sign(store(), SERVER, account, REGISTER);
        var path = staged(account);
        byte[] before = Files.readAllBytes(path);
        proof.registration().confirm();
        gone(path);
        retry(SERVER);
        assertArrayEquals(before, Files.readAllBytes(file(account)));
        assertArrayEquals(proof.key(), sign(store(), SERVER, account, LOGIN).key());
    }

    @Test public void cancellationRemovesTheTemporaryKeyAndItsLeaseTogether() throws Exception {
        var proof = sign(store(), SERVER, account, INVITE);
        var path = staged(account);
        proof.registration().discard();
        proof.registration().discard();
        gone(path);
        assertTrue(Files.notExists(file(account)));
    }

    @Test public void nextInvitationReapsAnAbandonedRegistrationWithAnotherAccountId() throws Exception {
        var abandoned = interrupted();
        retry(SERVER);
        gone(abandoned);
        assertTrue(Files.notExists(file(account)));
    }

    @Test public void registrationReplacesOnlyAnAbandonedAttemptForTheSameAccount() throws Exception {
        var former = sign(store(), SERVER, account, INVITE);
        former.registration().release();
        var old = staged(account);
        var next = sign(store(), SERVER, account, REGISTER);
        gone(old);
        var current = staged(account);
        next.registration().confirm();
        gone(current);
        assertArrayEquals(next.key(), sign(store(), SERVER, account, LOGIN).key());
    }

    @Test public void overlappingAttemptsKeepIndependentLeases() throws Exception {
        var first = sign(store(), SERVER, account, INVITE);
        var left = staged(account);
        var second = sign(store(), SERVER, account, REGISTER);
        retry(SERVER);
        assertTrue(Files.isRegularFile(left));
        assertTrue(Files.isRegularFile(lock(left)));
        first.registration().release();
        retry(SERVER);
        gone(left);
        var right = staged(account);
        second.registration().confirm();
        gone(right);
        assertArrayEquals(second.key(), sign(store(), SERVER, account, LOGIN).key());
    }

    @Test public void busyRecordIsSkippedUntilAnotherHolderReleasesIt() throws Exception {
        var path = interrupted();
        try (var channel = FileChannel.open(lock(path), StandardOpenOption.WRITE);
             var held = channel.lock()) {
            retry(SERVER);
            assertTrue(held.isValid());
            assertTrue(Files.isRegularFile(path));
            assertTrue(Files.isRegularFile(lock(path)));
        }
        retry(SERVER);
        gone(path);
    }

    @Test public void replacedMarkerIsPreservedDuringNormalCancellation() throws Exception {
        var first = sign(store(), SERVER, account, REGISTER);
        var path = staged(account);
        var moved = lock(path).resolveSibling("saved-record");
        Files.move(lock(path), moved);
        byte[] replacement = new byte[(int) Files.size(moved)];
        Files.write(lock(path), replacement, StandardOpenOption.CREATE_NEW);
        first.registration().discard();
        assertTrue(Files.notExists(path));
        assertTrue(Files.isRegularFile(moved));
        assertArrayEquals(replacement, Files.readAllBytes(lock(path)));
    }

    @Test public void failedCancellationReleasesLeaseForNextAttempt() throws Exception {
        var proof = sign(new DeviceKeyStore(root(), null, 0), SERVER, account, INVITE);
        var path = staged(account);
        try (var busy = new DeviceFileLock(path.getParent(), 0)) {
            proof.registration().discard();
            assertTrue(Files.isRegularFile(path));
            assertTrue(Files.isRegularFile(lock(path)));
        }
        retry(SERVER);
        gone(path);
    }

    @Test public void rejectedWorkerReleasesWithoutTouchingTheDirectory() throws Exception {
        var proof = sign(store(), SERVER, account, INVITE);
        var path = staged(account);
        byte[] bytes = Files.readAllBytes(path);
        proof.registration().release();
        proof.registration().release();
        assertThrows(DeviceKeyStore.Changed.class, proof.registration()::confirm);
        assertArrayEquals(bytes, Files.readAllBytes(path));
        assertTrue(Files.exists(lock(path)));
        retry(SERVER);
        gone(path);
    }

    @Test public void extraBytesAndOversizedFilesAreNotRemoved() throws Exception {
        var path = interrupted();
        var record = Files.readAllBytes(lock(path));
        Files.write(lock(path), new byte[]{0}, StandardOpenOption.APPEND);
        preserved(SERVER, path);
        Files.write(lock(path), record);
        Files.write(path, new byte[DeviceKeyStore.MAX_FILE + 1]);
        preserved(SERVER, path);
    }

    @Test public void recordCreationCannotOverwriteAnExistingMarker() throws Exception {
        var staged = interrupted();
        byte[] before = Files.readAllBytes(lock(staged));
        assertNull(RegistrationLease.create(staged, "00".repeat(32)));
        assertArrayEquals(before, Files.readAllBytes(lock(staged)));
        retry(SERVER);
        gone(staged);
    }

    @Test public void legacyTemporaryFileWithoutRecordIsLeftAlone() throws Exception {
        var path = interrupted();
        byte[] before = Files.readAllBytes(path);
        Files.delete(lock(path));
        retry(SERVER);
        assertArrayEquals(before, Files.readAllBytes(path));
        assertTrue(Files.notExists(lock(path)));
    }

    @Test public void changedKeyIsKeptWhileAnIntactNeighborIsRemoved() throws Exception {
        UUID other = UUID.randomUUID();
        var active = sign(store(), SERVER, other, INVITE);
        var neighbor = staged(other);
        var changed = interrupted();
        active.registration().release();
        byte[] bytes = Files.readAllBytes(changed);
        bytes[bytes.length - 1] ^= 1;
        Files.write(changed, bytes);
        preserved(SERVER, changed);
        gone(neighbor);
    }

    @Test public void modifiedRecordCannotAuthorizeDeletion() throws Exception {
        var path = interrupted();
        var record = Files.readAllBytes(lock(path));
        record[record.length - 1] ^= 1;
        Files.write(lock(path), record);
        preserved(SERVER, path);
    }

    @Test public void truncatedRecordCannotAuthorizeDeletion() throws Exception {
        var path = interrupted();
        Files.write(lock(path), new byte[0]);
        preserved(SERVER, path);
    }

    private void relocate(Path from, Path to, String server) throws Exception {
        Files.createDirectories(to.getParent());
        Files.move(from, to);
        Files.move(lock(from), lock(to));
        preserved(server, to);
    }

    @Test public void movingThePairToAnotherAccountInvalidatesItsRecord() throws Exception {
        var old = interrupted();
        String renamed = old.getFileName().toString().replace(account.toString(), UUID.randomUUID().toString());
        relocate(old, old.resolveSibling(renamed), SERVER);
    }

    @Test public void changingOnlyTheAttemptIdInvalidatesItsRecord() throws Exception {
        var old = interrupted();
        relocate(old, old.resolveSibling(account + ".device." + UUID.randomUUID() + ".registering"), SERVER);
    }

    @Test public void movingThePairToAnotherServerInvalidatesItsRecord() throws Exception {
        var old = interrupted();
        relocate(old, root().resolve(OTHER).resolve(old.getFileName()), OTHER);
    }

    @Test public void anotherServersRegistrationDoesNotSweepThisDirectory() throws Exception {
        var old = interrupted();
        preserved(OTHER, old);
        retry(SERVER);
        gone(old);
    }

    private void occupied(String suffix) throws Exception {
        var old = interrupted();
        var guard = file(account).resolveSibling(file(account).getFileName() + suffix);
        byte[] existing = {8, 9};
        Files.write(guard, existing, StandardOpenOption.CREATE_NEW);
        preserved(SERVER, old);
        assertArrayEquals(existing, Files.readAllBytes(guard));
    }

    @Test public void existingDeviceProtectsThePair() throws Exception { occupied(""); }
    @Test public void existingBackupProtectsThePair() throws Exception { occupied(".verified.bak"); }
    @Test public void pendingKeyProtectsThePair() throws Exception { occupied(".pending"); }
    @Test public void pendingOriginProtectsThePair() throws Exception { occupied(".pending.origin"); }

    @Test public void loginMigrationAndExistingIdentityNeverRunCleanup() throws Exception {
        var old = interrupted();
        var other = UUID.randomUUID();
        var existing = sign(store(), SERVER, other, LOGIN);
        assertNull(existing.registration());
        assertNull(sign(store(), SERVER, UUID.randomUUID(), MIGRATE).registration());
        for (var mode : DeviceChallenge.Mode.values()) {
            var signed = sign(store(), SERVER, other, mode);
            assertNull(signed.registration());
            assertArrayEquals(existing.key(), signed.key());
            assertEquals(old, staged(account));
        }
        retry(SERVER);
        gone(old);
    }

    @Test public void cleanupPreservesTheSharedAppKeyAndAnotherAccountsVerifiedBackup() throws Exception {
        var other = UUID.randomUUID();
        var existing = sign(android(), SERVER, other, LOGIN);
        assertEquals(DeviceKeyStore.Protection.ANDROID_APP, existing.protection());
        android().refreshBackup(SERVER, other, existing.key(), existing.fileDigest());
        var backup = file(other).resolveSibling(other + ".device.verified.bak");
        var app = root().getParent().resolve(".android-wrap-v1");
        byte[] encrypted = Files.readAllBytes(file(other));
        byte[] key = Files.readAllBytes(app);
        var proof = sign(android(), SERVER, account, INVITE);
        proof.registration().release();
        var old = staged(account);
        var fresh = sign(android(), SERVER, UUID.randomUUID(), REGISTER);
        fresh.registration().discard();
        gone(old);
        assertArrayEquals(key, Files.readAllBytes(app));
        assertArrayEquals(encrypted, Files.readAllBytes(file(other)));
        assertArrayEquals(encrypted, Files.readAllBytes(backup));
        assertArrayEquals(existing.key(), sign(android(), SERVER, other, LOGIN).key());
    }
}
