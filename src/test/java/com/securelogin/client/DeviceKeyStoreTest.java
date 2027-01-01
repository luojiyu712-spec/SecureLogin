package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static com.securelogin.client.DeviceProofs.active;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static org.junit.Assert.*;

public class DeviceKeyStoreTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static final String SERVER = "ac".repeat(32);
    private final UUID account = UUID.randomUUID();
    // Exercise the original cross-platform format without creating a real Windows user key.
    private static DeviceKeyStore portable(Path path) { return new DeviceKeyStore(path, null); }
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path key() { return root().resolve(SERVER).resolve(account + ".device"); }

    @Test public void desktopPathsUseSystemDataDirectories() throws Exception {
        Path home = folder.getRoot().toPath();
        Path custom = home.resolve("custom");
        var env = java.util.Map.of("HOME",home.toString(),"LOCALAPPDATA",custom.toString(),"XDG_DATA_HOME",custom.toString());
        assertEquals(custom, DeviceStorage.desktopBase("Windows 11",home.toString(),env));
        assertEquals(home.resolve("AppData/Local"), DeviceStorage.desktopBase("Windows 11",home.toString(),java.util.Map.of()));
        assertEquals(home.resolve("Library/Application Support"), DeviceStorage.desktopBase("Mac OS X","",env));
        assertEquals(custom, DeviceStorage.desktopBase("Linux","",env));
        assertEquals(home.resolve(".local/share"), DeviceStorage.desktopBase("Linux",home.toString(),
                java.util.Map.of("XDG_DATA_HOME","relative")));
    }

    @Test public void fclUsesPrivateLauncherDirectoryAndIgnoresSharedStorage() {
        assertEquals("/data/user/10/com.tungsten.fcl", DeviceStorage.androidSandbox("/data/user/10/com.tungsten.fcl/cache/tmp"));
        assertEquals("/data/data/com.tungsten.fcl", DeviceStorage.androidSandbox("/data/data/com.tungsten.fcl/files/runtime/java17"));
        assertNull(DeviceStorage.androidSandbox("/storage/emulated/0/FCL/.minecraft"));
        assertNull(DeviceStorage.androidSandbox("/storage/emulated/0/Android/data/com.tungsten.fcl/files"));
        assertNull(DeviceStorage.androidSandbox("/data/user/0/com.tungsten.fcl/../shared"));
    }

    @Test public void copiedPackGetsFreshKeyWhileInstancesOfSameUserShareOne() throws Exception {
        Path first = Files.createDirectories(folder.getRoot().toPath().resolve("pack/.minecraft/versions/one"));
        Path second = Files.createDirectories(folder.getRoot().toPath().resolve("other/.minecraft/versions/two"));
        Path user = root().resolve("user-a/SecureLogin/devices");
        var legacy = portable(Files.createDirectories(second.resolve("securelogin/devices")));
        byte[] oldKey = active(legacy, SERVER, account).key();
        byte[] keyA = active(portable(DeviceStorage.outsideGame(user, first)), SERVER, account).key();
        byte[] same = active(portable(DeviceStorage.outsideGame(user, second)), SERVER, account).key();
        var otherUser = portable(DeviceStorage.outsideGame(root().resolve("user-b/SecureLogin/devices"), second));
        byte[] other = active(otherUser, SERVER, account).key();
        assertArrayEquals(keyA, same);
        assertFalse(Arrays.equals(keyA, other));
        assertFalse(Arrays.equals(oldKey, other));
        assertThrows(IOException.class, () -> DeviceStorage.outsideGame(first.resolve("local/devices"),first));
        assertThrows(IOException.class, () -> DeviceStorage.outsideGame(first.getParent().getParent().resolve("local/devices"),first));
    }

    @Test public void stableAcrossRestartsAndIsolatedPerServerAndAccount() throws Exception {
        byte[] expected = active(portable(root()), SERVER, account).key();
        var store = portable(root());
        assertArrayEquals(expected, active(store, SERVER, account).key());
        assertFalse(Arrays.equals(expected, active(store, "bd".repeat(32), account).key()));
        assertFalse(Arrays.equals(expected, active(store, SERVER, UUID.randomUUID()).key()));
        assertThrows(IllegalArgumentException.class, () -> active(store, "../invalid", account));
        assertThrows(IOException.class, () -> store.hasPending("../invalid", account));
    }

    @Test public void everyLoginModeSignsItsOwnChallengeWithTheSameIdentity() throws Exception {
        var store = portable(root());
        byte[] key = active(store, SERVER, account).key();
        for (var mode : DeviceChallenge.Mode.values()) {
            long expiry = System.currentTimeMillis() + 60_000;
            var challenge = DeviceChallenge.create(SERVER, account, mode, expiry);
            var proof = store.signLogin(challenge, DeviceKeyStore.Source.ACTIVE, null);
            assertArrayEquals(key, proof.key());
            assertTrue(challenge.verify(key, proof.signature()));
            assertFalse(DeviceChallenge.create(SERVER, account, mode, expiry).verify(key, proof.signature()));
        }
    }

    @Test public void concurrentCreationReturnsTheSinglePersistedWinner() throws Exception {
        var pool = Executors.newFixedThreadPool(4);
        var start = new CountDownLatch(1);
        try {
            Callable<byte[]> create = () -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return active(portable(root()), SERVER, account).key();
            };
            var first = pool.submit(create);
            var second = pool.submit(create);
            var third = pool.submit(create);
            var fourth = pool.submit(create);
            start.countDown();
            byte[] winner = first.get(15, TimeUnit.SECONDS);
            assertArrayEquals(winner, second.get(15, TimeUnit.SECONDS));
            assertArrayEquals(winner, third.get(15, TimeUnit.SECONDS));
            assertArrayEquals(winner, fourth.get(15, TimeUnit.SECONDS));
            assertArrayEquals(winner, active(portable(root()), SERVER, account).key());
            try (var files = Files.list(key().getParent())) {
                assertEquals(1, files.filter(f -> f.toString().endsWith(".device")).count());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void corruptOrMismatchedKeyIsNeverReplaced() throws Exception {
        var store = portable(root());
        active(store, SERVER, account);
        byte[] otherPublic = active(store, SERVER, UUID.randomUUID()).key();
        try (var file = new java.io.RandomAccessFile(key().toFile(), "rw")) {
            file.seek(6); // Replace only the public key, keeping the private key and lengths intact.
            file.write(otherPublic);
        }
        Path mismatched = Files.copy(key(), folder.newFile().toPath(), REPLACE_EXISTING);
        assertThrows(IOException.class, () -> active(store, SERVER, account));
        assertEquals(-1L, Files.mismatch(mismatched, key()));
        byte[] corrupt = {1, 2, 3};
        Files.write(key(), corrupt);
        assertThrows(IOException.class, () -> active(store, SERVER, account));
        assertArrayEquals(corrupt, Files.readAllBytes(key()));
    }

    @Test public void portableFileCarriesIdentityAndMissingFileCreatesANewIdentity() throws Exception {
        var store = portable(root());
        byte[] original = active(store, SERVER, account).key();
        Path copyRoot = folder.newFolder("other-instance").toPath().resolve("devices");
        var otherInstance = portable(copyRoot);
        active(otherInstance, SERVER, account);
        Path clone = copyRoot.resolve(SERVER).resolve(key().getFileName());
        Files.copy(key(), clone, REPLACE_EXISTING);
        assertArrayEquals(original, active(otherInstance, SERVER, account).key());
        assertEquals(-1L, Files.mismatch(key(), clone));
        Files.delete(key());
        assertFalse(Arrays.equals(original, active(store, SERVER, account).key()));
    }

    @Test public void installedKeyHasRestrictedAccess() throws Exception {
        active(portable(root()), SERVER, account);
        for (Path path : new Path[]{root(), key().getParent(), key()}) {
            var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class);
            if (posix != null) {
                assertEquals(PosixFilePermissions.fromString(Files.isDirectory(path) ? "rwx------" : "rw-------"),
                        posix.readAttributes().permissions());
            } else {
                var acl = Files.getFileAttributeView(path, AclFileAttributeView.class);
                assertNotNull(acl);
                var owner = acl.getOwner();
                assertTrue(acl.getAcl().stream().anyMatch(entry -> entry.type() == AclEntryType.ALLOW && entry.principal().equals(owner)));
                assertFalse(acl.getAcl().stream().anyMatch(entry -> entry.type() == AclEntryType.ALLOW && !entry.principal().equals(owner)));
            }
        }
    }
}
