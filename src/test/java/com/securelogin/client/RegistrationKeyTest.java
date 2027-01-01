package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Protection.*;
import static com.securelogin.client.DeviceKeyStore.Source.*;
import static com.securelogin.network.DeviceChallenge.Mode.*;
import static org.junit.Assert.*;

/** Real login challenges and device files, confined to disposable launcher directories. */
public class RegistrationKeyTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "6e".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path file() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path sidecar(String suffix) { return file().resolveSibling(file().getFileName() + suffix); }
    private Path backup() { return sidecar(".verified.bak"); }
    private Path appKey() { return root().getParent().resolve(".android-wrap-v1"); }
    private DeviceKeyStore portable() { return new DeviceKeyStore(root(), null); }
    private DeviceKeyStore android() {
        return new DeviceKeyStore(root(), null, new AndroidDeviceProtector(root(), null), 5000);
    }

    private List<Path> staged() throws IOException {
        try (var paths = Files.list(file().getParent())) {
            return paths.filter(p -> p.toString().endsWith(".registering")).toList();
        }
    }

    private Path temporary() throws IOException {
        var paths = staged();
        assertEquals(1, paths.size());
        var path = paths.get(0);
        String name = path.getFileName().toString();
        String prefix = file().getFileName() + ".";
        assertTrue(name.startsWith(prefix));
        String id = name.substring(prefix.length(), name.length() - ".registering".length());
        assertEquals(id, UUID.fromString(id).toString());
        assertTrue(Files.isRegularFile(path));
        assertTrue(Files.notExists(file()));
        assertTrue(Files.notExists(backup()));
        return path;
    }

    private DeviceKeyStore.LoginProof sign(DeviceKeyStore store, DeviceChallenge.Mode mode) throws Exception {
        var challenge = DeviceChallenge.create(SERVER, account, mode, System.currentTimeMillis() + 60_000);
        var signed = store.signLogin(challenge, ACTIVE, null);
        assertTrue(challenge.verify(signed.key(), signed.signature()));
        return signed;
    }

    private static void reject(DeviceKeyStore.Registration registration) {
        try {
            registration.confirm();
            fail("Registration committed without a verified, unoccupied destination");
        } catch (IOException | GeneralSecurityException expected) {
            registration.discard();
        }
    }

    @Test public void registrationBecomesAnOrdinaryIdentityOnlyAfterConfirmation() throws Exception {
        var store = portable();
        var proof = sign(store, REGISTER);
        assertNotNull(proof.registration());
        assertEquals(FILE, proof.protection());
        var before = Files.readAllBytes(temporary());
        assertEquals(DeviceKeyStore.Check.MISSING, store.inspect(SERVER, account, proof.key()));
        assertFalse(store.hasPending(SERVER, account));
        proof.registration().confirm();
        proof.registration().discard();
        assertTrue(staged().isEmpty());
        assertArrayEquals(before, Files.readAllBytes(file()));
        var accepted = sign(portable(), LOGIN);
        assertNull(accepted.registration());
        assertArrayEquals(proof.key(), accepted.key());
        store.refreshBackup(SERVER, account, proof.key(), proof.fileDigest());
        assertTrue(Files.notExists(backup()));
    }

    @Test public void confirmedInvitationRetainsItsSignedEncryptedFileAndCanBeBackedUp() throws Exception {
        var store = android();
        var proof = sign(store, INVITE);
        assertEquals(ANDROID_APP, proof.protection());
        assertNotNull(proof.fileDigest());
        var encrypted = Files.readAllBytes(temporary());
        proof.registration().confirm();
        proof.registration().discard();
        assertTrue(staged().isEmpty());
        assertArrayEquals(encrypted, Files.readAllBytes(file()));
        var signed = sign(android(), LOGIN);
        assertArrayEquals(proof.key(), signed.key());
        assertEquals(proof.fileDigest(), signed.fileDigest());
        assertEquals(ANDROID_APP, signed.protection());
        store.refreshBackup(SERVER, account, proof.key(), proof.fileDigest());
        assertArrayEquals(encrypted, Files.readAllBytes(backup()));
        Files.write(file(), new byte[]{1});
        var damaged = assertThrows(DeviceKeyStore.Damaged.class, () -> sign(store, LOGIN));
        var restored = DeviceProofs.login(store, SERVER, account, BACKUP, damaged);
        assertNull(restored.registration());
        assertArrayEquals(proof.key(), restored.key());
    }

    @Test public void cancellingAnInvitationAllowsFreshRegistrationWithoutReusingItsKey() throws Exception {
        var first = sign(android(), INVITE);
        Path cancelled = temporary();
        var app = Files.readAllBytes(appKey());
        first.registration().discard();
        first.registration().discard();
        assertTrue(Files.notExists(cancelled));
        assertTrue(Files.notExists(file()));
        assertTrue(Files.notExists(backup()));
        var second = sign(android(), INVITE);
        assertNotEquals(cancelled, temporary());
        assertFalse(Arrays.equals(first.key(), second.key()));
        first.registration().discard();
        second.registration().confirm();
        assertArrayEquals(second.key(), sign(android(), LOGIN).key());
        assertArrayEquals(app, Files.readAllBytes(appKey()));
    }

    @Test public void cancellingOneAttemptLeavesTheOtherAttemptIntact() throws Exception {
        var one = sign(portable(), REGISTER);
        var first = temporary();
        var two = sign(portable(), REGISTER);
        assertEquals(2, staged().size());
        one.registration().discard();
        assertNotEquals(first, temporary());
        two.registration().confirm();
        assertArrayEquals(two.key(), sign(portable(), LOGIN).key());
        assertTrue(staged().isEmpty());
    }

    @Test public void concurrentAttemptsCannotReplaceTheFirstConfirmedKey() throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> { start.await(); return sign(android(), REGISTER); });
            var second = pool.submit(() -> { start.await(); return sign(android(), INVITE); });
            start.countDown();
            var a = first.get(15, TimeUnit.SECONDS);
            var b = second.get(15, TimeUnit.SECONDS);
            assertEquals(2, staged().size());
            assertFalse(Arrays.equals(a.key(), b.key()));
            assertTrue(Files.notExists(file()));
            b.registration().confirm();
            var winner = Files.readAllBytes(file());
            reject(a.registration());
            assertTrue(staged().isEmpty());
            assertArrayEquals(winner, Files.readAllBytes(file()));
            assertArrayEquals(b.key(), sign(android(), LOGIN).key());
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test public void missingTemporaryFileCannotBeRegeneratedAtConfirmation() throws Exception {
        var proof = sign(portable(), REGISTER);
        Files.delete(temporary());
        reject(proof.registration());
        assertTrue(Files.notExists(file()));
        assertTrue(staged().isEmpty());
    }

    @Test public void corruptTemporaryFileCannotBeCommittedOrDeletedByItsFormerOwner() throws Exception {
        var proof = sign(android(), REGISTER);
        var path = temporary();
        byte[] changed = Files.readAllBytes(path);
        changed[changed.length - 1] ^= 1;
        Files.write(path, changed);
        reject(proof.registration());
        assertArrayEquals(changed, Files.readAllBytes(path));
        assertTrue(Files.notExists(file()));
    }

    @Test public void replacementByAnotherValidKeyForTheSameAccountIsRejected() throws Exception {
        var proof = sign(android(), INVITE);
        assertEquals(ANDROID_APP, proof.protection());
        var path = temporary();
        var other = sign(portable(), INVITE);
        assertEquals(FILE, other.protection());
        var alternate = staged().stream().filter(p -> !p.equals(path)).findFirst().orElseThrow();
        var bytes = Files.readAllBytes(alternate);
        Files.write(path, bytes);
        reject(proof.registration());
        assertTrue(Files.notExists(file()));
        assertArrayEquals(bytes, Files.readAllBytes(path));
        other.registration().discard();
        assertArrayEquals(bytes, Files.readAllBytes(path));
    }

    @Test public void losingTheWrappingKeyPreventsCommitAndDoesNotRecreateIt() throws Exception {
        var proof = sign(android(), INVITE);
        assertEquals(ANDROID_APP, proof.protection());
        Files.delete(appKey());
        reject(proof.registration());
        assertTrue(Files.notExists(appKey()));
        assertTrue(Files.notExists(file()));
        assertTrue(staged().isEmpty());
    }

    private void conflict(String suffix) throws Exception {
        var proof = sign(android(), REGISTER);
        var path = sidecar(suffix);
        byte[] existing = {1, 2, 3};
        Files.write(path, existing);
        reject(proof.registration());
        assertArrayEquals(existing, Files.readAllBytes(path));
        if (!suffix.isEmpty()) assertTrue(Files.notExists(file()));
        assertTrue(staged().isEmpty());
    }

    @Test public void newlyPresentDeviceIsNotOverwritten() throws Exception { conflict(""); }
    @Test public void newlyPresentBackupIsNotOverwritten() throws Exception { conflict(".verified.bak"); }
    @Test public void newlyPendingRotationBlocksConfirmation() throws Exception { conflict(".pending"); }
    @Test public void newlyPresentOriginBlocksConfirmation() throws Exception { conflict(".pending.origin"); }

    private void changeWhileUnlocking(boolean editTemporary) throws Exception {
        var key = KeyGenerator.getInstance("AES").generateKey();
        byte[] changed = {7, 8, 9};
        var provider = new AndroidDeviceProtector.SystemKeys() {
            Path target;
            @Override public SecretKey open(boolean create) throws IOException {
                if (target != null) Files.write(target, changed);
                return key;
            }
            @Override public boolean hardware(SecretKey ignored) { return false; }
        };
        var store = new DeviceKeyStore(root(), null, new AndroidDeviceProtector(root(), provider), 5000);
        var proof = sign(store, REGISTER);
        assertEquals(ANDROID_KEYSTORE, proof.protection());
        provider.target = editTemporary ? temporary() : backup();
        reject(proof.registration());
        assertTrue(Files.notExists(file()));
        assertArrayEquals(changed, Files.readAllBytes(provider.target));
        if (!editTemporary) assertTrue(staged().isEmpty());
    }

    @Test public void backupAppearingDuringUnlockIsPreserved() throws Exception { changeWhileUnlocking(false); }
    @Test public void editsDuringUnlockPreventPublicationAndDeletion() throws Exception { changeWhileUnlocking(true); }

    private void immediate(DeviceChallenge.Mode mode) throws Exception {
        var proof = sign(android(), mode);
        assertNull(proof.registration());
        assertTrue(Files.isRegularFile(file()));
        assertTrue(staged().isEmpty());
        assertArrayEquals(proof.key(), sign(android(), LOGIN).key());
    }

    @Test public void ordinaryLoginStillCreatesImmediately() throws Exception { immediate(LOGIN); }
    @Test public void migrationStillCreatesImmediately() throws Exception { immediate(MIGRATE); }

    @Test public void existingDeviceAndBackupNeverBecomeDisposable() throws Exception {
        var store = android();
        var first = sign(store, LOGIN);
        store.refreshBackup(SERVER, account, first.key(), first.fileDigest());
        var original = Files.readAllBytes(file());
        for (var mode : DeviceChallenge.Mode.values()) {
            var signed = sign(android(), mode);
            assertNull(signed.registration());
            assertArrayEquals(first.key(), signed.key());
            assertArrayEquals(original, Files.readAllBytes(file()));
            assertArrayEquals(original, Files.readAllBytes(backup()));
            assertTrue(staged().isEmpty());
        }
    }
}
