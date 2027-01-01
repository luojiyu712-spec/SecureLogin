package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Source.BACKUP;
import static com.securelogin.client.DeviceProofs.*;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.Assert.*;

/** Only synthetic identities in the test folder, with real Windows DPAPI and a stand-in TPM. */
public class DeviceVerifiedBackupTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String SERVER = "6a".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root() { return temp.getRoot().toPath().resolve("devices"); }
    private Path file() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path backup() { return file().resolveSibling(account + ".device.verified.bak"); }

    private DeviceKeyStore windows(Path root, boolean tpm) {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        return new DeviceKeyStore(root, new WindowsDeviceProtection(new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] secret) throws IOException {
                if (!tpm) throw new WindowsTpm.Unavailable("No TPM in test profile");
                return secret.clone();
            }
            @Override public byte[] unwrap(byte[] ciphertext) { return ciphertext.clone(); }
        }));
    }

    private DeviceKeyStore.Damaged damage(DeviceKeyStore store) {
        return assertThrows(DeviceKeyStore.Damaged.class, () -> active(store, SERVER, account));
    }

    private byte[] replaceWithAnotherDpapiKey(Path target) throws Exception {
        Path other = temp.newFolder().toPath().resolve("devices");
        byte[] key = active(windows(other, false), SERVER, account).key();
        Files.copy(other.resolve(SERVER).resolve(account + ".device"), target, REPLACE_EXISTING);
        return key;
    }

    private long archives() throws IOException {
        try (var paths = Files.list(file().getParent())) {
            return paths.filter(p -> p.toString().endsWith(".damaged.bak")).count();
        }
    }

    @Test public void portablePrivateKeyIsNeverDuplicated() throws Exception {
        var store = new DeviceKeyStore(root(), null);
        var accepted = active(store, SERVER, account);
        byte[] key = accepted.key();
        store.refreshBackup(SERVER, account, key, accepted.fileDigest());
        assertTrue(Files.notExists(backup()));
        assertArrayEquals(key, active(store, SERVER, account).key());
    }

    @Test public void tpmBackupRestoresTheAcceptedIdentityOnlyAfterJoin() throws Exception {
        var store = windows(root(), true);
        var accepted = active(store, SERVER, account);
        byte[] key = accepted.key();
        byte[] encrypted = Files.readAllBytes(file());
        assertTrue(Files.notExists(backup()));
        store.refreshBackup(SERVER, account, key, accepted.fileDigest());
        assertArrayEquals(encrypted, Files.readAllBytes(backup()));
        Files.setLastModifiedTime(backup(), FileTime.fromMillis(1_600_000_000_000L));
        var modified = Files.getLastModifiedTime(backup());
        store.refreshBackup(SERVER, account, key, accepted.fileDigest());
        assertEquals(modified, Files.getLastModifiedTime(backup()));

        byte[] truncated = {0x53, 0x4c};
        Files.write(file(), truncated);
        var observed = damage(store);
        assertTrue(observed.hasBackup());
        var proof = login(store, SERVER, account, BACKUP, observed);
        assertArrayEquals(key, proof.key());
        assertEquals(DeviceKeyStore.Protection.TPM, proof.protection());
        assertThrows(IOException.class, () -> store.restoreBackup(SERVER, account, new byte[key.length], observed));
        assertArrayEquals(truncated, Files.readAllBytes(file()));
        assertEquals(0, archives());
        assertFalse(store.hasPending(SERVER, account));

        store.restoreBackup(SERVER, account, proof.key(), observed);
        assertEquals(1, archives());
        assertArrayEquals(encrypted, Files.readAllBytes(file()));
        assertArrayEquals(encrypted, Files.readAllBytes(backup()));
        assertArrayEquals(key, active(store, SERVER, account).key());
    }

    @Test public void oldLoginCannotBackUpTheReplacementKey() throws Exception {
        var store = windows(root(), false);
        var original = active(store, SERVER, account);
        assertEquals(DeviceKeyStore.Protection.DPAPI, original.protection());
        store.refreshBackup(SERVER, account, original.key(), original.fileDigest());
        byte[] saved = Files.readAllBytes(backup());
        byte[] replacement = replaceWithAnotherDpapiKey(file());
        assertFalse(Arrays.equals(original.key(), replacement));
        assertThrows(IOException.class, () -> store.refreshBackup(SERVER, account, original.key(), original.fileDigest()));
        assertArrayEquals(saved, Files.readAllBytes(backup()));
        store.refreshBackup(SERVER, account, replacement, active(store, SERVER, account).fileDigest());
        assertEquals(-1L, Files.mismatch(file(), backup()));
    }

    @Test public void foreignAndPortableCopiesAreNeverOfferedOrSigned() throws Exception {
        var store = windows(root(), true);
        UUID foreign = UUID.randomUUID();
        active(store, SERVER, foreign);
        var portableRoot = temp.newFolder().toPath().resolve("devices");
        active(new DeviceKeyStore(portableRoot, null), SERVER, account);
        Files.createFile(file());
        for (Path source : List.of(file().resolveSibling(foreign + ".device"),
                portableRoot.resolve(SERVER).resolve(account + ".device"))) {
            Files.copy(source, backup(), REPLACE_EXISTING);
            var observed = damage(store);
            assertFalse(observed.hasBackup());
            assertThrows(IOException.class, () -> login(store, SERVER, account, BACKUP, observed));
            assertEquals(-1L, Files.mismatch(source, backup()));
            assertEquals(0L, Files.size(file()));
        }
    }

    @Test public void mainFileChangeInvalidatesSelectionAndSignedRestore() throws Exception {
        changedAfterPrompt(false);
    }

    @Test public void evenAnotherUsableBackupInvalidatesSelectionAndSignedRestore() throws Exception {
        changedAfterPrompt(true);
    }

    @Test public void interruptedReenrollmentCanUseTheBackupAndArchiveBothSidecarsOnJoin() throws Exception {
        var store = windows(root(), true);
        var accepted = active(store, SERVER, account);
        byte[] key = accepted.key();
        store.refreshBackup(SERVER, account, key, accepted.fileDigest());
        byte[] encrypted = Files.readAllBytes(backup());
        Files.write(file(), new byte[0]);
        var observed = damage(store);
        assertTrue(observed.hasBackup());
        var replacement = login(store, SERVER, account, DeviceKeyStore.Source.RECOVER, observed);
        assertFalse(Arrays.equals(key, replacement.key()));
        Path candidate = file().resolveSibling(account + ".device.pending");
        Path origin = file().resolveSibling(account + ".device.pending.origin");
        byte[] staged = Files.readAllBytes(candidate), binding = Files.readAllBytes(origin);
        assertEquals(2, binding[0]);

        var reconnected = windows(root(), true);
        var choice = prompt(reconnected, SERVER, account);
        assertTrue(choice.hasBackup());
        var proof = login(reconnected, SERVER, account, BACKUP, choice);
        assertArrayEquals(key, proof.key());
        assertEquals(0, Files.size(file()));
        assertEquals(0, archives());
        assertArrayEquals(staged, Files.readAllBytes(candidate));
        assertArrayEquals(binding, Files.readAllBytes(origin));

        reconnected.restoreBackup(SERVER, account, proof.key(), choice);
        assertEquals(1, archives());
        assertTrue(Files.notExists(candidate));
        assertTrue(Files.notExists(origin));
        try (var files = Files.list(file().getParent())) {
            var archived = files.toList();
            for (var entry : java.util.Map.of(".pending.bak", staged, ".pending.origin.bak", binding).entrySet()) {
                var copies = archived.stream().filter(p -> p.toString().endsWith(entry.getKey())).toList();
                assertEquals(1, copies.size());
                assertArrayEquals(entry.getValue(), Files.readAllBytes(copies.get(0)));
            }
        }
        assertArrayEquals(encrypted, Files.readAllBytes(file()));
        assertArrayEquals(encrypted, Files.readAllBytes(backup()));
        assertArrayEquals(key, active(reconnected, SERVER, account).key());
    }

    @Test public void alteredOrRemovedRecoverySidecarsInvalidateBackupSigningAndRestore() throws Exception {
        var store = windows(root(), false);
        var accepted = active(store, SERVER, account);
        byte[] key = accepted.key();
        store.refreshBackup(SERVER, account, key, accepted.fileDigest());
        byte[] encrypted = Files.readAllBytes(backup());
        byte[] broken = {0x53};
        Files.write(file(), broken);
        login(store, SERVER, account, DeviceKeyStore.Source.RECOVER, damage(store));
        var choice = prompt(store, SERVER, account);
        assertTrue(choice.hasBackup());
        var proof = login(store, SERVER, account, BACKUP, choice);
        Path candidate = file().resolveSibling(account + ".device.pending");
        Path origin = file().resolveSibling(account + ".device.pending.origin");
        byte[] staged = Files.readAllBytes(candidate), binding = Files.readAllBytes(origin);
        for (Path changed : List.of(candidate, origin)) {
            for (boolean remove : List.of(false, true)) {
                if (remove) Files.delete(changed);
                else Files.write(changed, new byte[]{7});
                assertThrows(IOException.class, () -> login(store, SERVER, account, BACKUP, choice));
                assertThrows(IOException.class, () -> store.restoreBackup(SERVER, account, proof.key(), choice));
                assertArrayEquals(broken, Files.readAllBytes(file()));
                assertArrayEquals(encrypted, Files.readAllBytes(backup()));
                assertEquals(0, archives());
                if (remove) assertTrue(Files.notExists(changed));
                else assertArrayEquals(new byte[]{7}, Files.readAllBytes(changed));
                Files.write(changed, changed.equals(candidate) ? staged : binding);
                assertArrayEquals(staged, Files.readAllBytes(candidate));
                assertArrayEquals(binding, Files.readAllBytes(origin));
            }
        }
    }

    private void changedAfterPrompt(boolean replaceBackup) throws Exception {
        var store = windows(root(), false);
        var accepted = active(store, SERVER, account);
        byte[] key = accepted.key();
        store.refreshBackup(SERVER, account, key, accepted.fileDigest());
        Files.write(file(), new byte[0]);
        var observed = damage(store);
        var proof = login(store, SERVER, account, BACKUP, observed);
        if (replaceBackup) {
            replaceWithAnotherDpapiKey(backup());
            assertTrue(damage(store).hasBackup());
        } else {
            Files.write(file(), new byte[]{1});
        }
        byte[] current = Files.readAllBytes(file()), saved = Files.readAllBytes(backup());
        assertThrows(IOException.class, () -> login(store, SERVER, account, BACKUP, observed));
        assertThrows(IOException.class, () -> store.restoreBackup(SERVER, account, proof.key(), observed));
        assertArrayEquals(current, Files.readAllBytes(file()));
        assertArrayEquals(saved, Files.readAllBytes(backup()));
        assertEquals(0, archives());
    }

    @Test public void backupMustMatchTheExactCiphertextPreviouslyVerifiedForLogin() throws Exception {
        var store = windows(root(), false);
        var signed = active(store, SERVER, account);
        byte[] changed = Files.readAllBytes(file());
        changed[changed.length - 1] ^= 1;
        Files.write(file(), changed);
        assertThrows(DeviceKeyStore.Changed.class,
                () -> store.refreshBackup(SERVER, account, signed.key(), signed.fileDigest()));
        assertTrue(Files.notExists(backup()));
        assertArrayEquals(changed, Files.readAllBytes(file()));
    }

    @Test public void lockedCiphertextCanUseOnlyAVerifiedBackupWithTheSameHeader() throws Exception {
        var store = windows(root(), false);
        var signed = active(store, SERVER, account);
        store.refreshBackup(SERVER, account, signed.key(), signed.fileDigest());
        byte[] pristine = Files.readAllBytes(file());
        byte[] damaged = pristine.clone();
        damaged[damaged.length - 1] ^= 1;
        Files.write(file(), damaged);
        var locked = assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account));
        assertTrue(locked.hasBackup());
        var proof = login(store, SERVER, account, BACKUP, locked);
        assertArrayEquals(signed.key(), proof.key());
        assertArrayEquals(damaged, Files.readAllBytes(file()));
        store.restoreBackup(SERVER, account, proof.key(), locked);
        assertArrayEquals(pristine, Files.readAllBytes(file()));
        Files.write(file(), damaged);
        replaceWithAnotherDpapiKey(backup());
        assertFalse(assertThrows(DeviceKeyStore.Locked.class, () -> active(store, SERVER, account)).hasBackup());
    }

    @Test public void aBlockedBackupDestinationLeavesTheActiveLoginAlone() throws Exception {
        var store = windows(root(), true);
        var signed = active(store, SERVER, account);
        byte[] before = Files.readAllBytes(file());
        Files.createDirectory(backup());
        assertThrows(IOException.class, () -> store.refreshBackup(SERVER, account, signed.key(), signed.fileDigest()));
        assertTrue(Files.isDirectory(backup()));
        assertArrayEquals(before, Files.readAllBytes(file()));
        assertArrayEquals(signed.key(), active(store, SERVER, account).key());
    }
}
