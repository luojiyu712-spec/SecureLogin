package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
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
        var oldKey = legacy.loadOrCreate(SERVER, account).getPublic().getEncoded();
        var keyA = portable(DeviceStorage.outsideGame(user,first)).loadOrCreate(SERVER,account);
        var same = portable(DeviceStorage.outsideGame(user,second)).loadOrCreate(SERVER,account);
        var other = portable(DeviceStorage.outsideGame(root().resolve("user-b/SecureLogin/devices"),second)).loadOrCreate(SERVER,account);
        assertArrayEquals(keyA.getPublic().getEncoded(),same.getPublic().getEncoded());
        assertFalse(Arrays.equals(keyA.getPublic().getEncoded(),other.getPublic().getEncoded()));
        assertFalse(Arrays.equals(oldKey,other.getPublic().getEncoded()));
        assertThrows(IOException.class, () -> DeviceStorage.outsideGame(first.resolve("local/devices"),first));
        assertThrows(IOException.class, () -> DeviceStorage.outsideGame(first.getParent().getParent().resolve("local/devices"),first));
    }

    @Test public void stableAcrossRestartsAndIsolatedPerServerAndAccount() throws Exception {
        byte[] expected = portable(root()).loadOrCreate(SERVER, account).getPublic().getEncoded();
        var store = portable(root());
        assertArrayEquals(expected, store.loadOrCreate(SERVER, account).getPublic().getEncoded());
        assertFalse(Arrays.equals(expected, store.loadOrCreate("bd".repeat(32), account).getPublic().getEncoded()));
        assertFalse(Arrays.equals(expected, store.loadOrCreate(SERVER, UUID.randomUUID()).getPublic().getEncoded()));
        assertThrows(IOException.class, () -> store.loadOrCreate("../invalid", account));
    }

    @Test public void concurrentCreationReturnsTheSinglePersistedWinner() throws Exception {
        var pool = Executors.newFixedThreadPool(4);
        var start = new CountDownLatch(1);
        try {
            Callable<byte[]> create = () -> {
                assertTrue(start.await(10, TimeUnit.SECONDS));
                return portable(root()).loadOrCreate(SERVER, account).getPublic().getEncoded();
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
            assertArrayEquals(winner, portable(root()).loadOrCreate(SERVER, account).getPublic().getEncoded());
            try (var files = Files.list(key().getParent())) {
                assertEquals(1, files.filter(f -> f.toString().endsWith(".device")).count());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test public void corruptOrMismatchedKeyIsNeverReplaced() throws Exception {
        var store = portable(root());
        store.loadOrCreate(SERVER, account);
        byte[] validFormat = Files.readAllBytes(key());
        var other = store.loadOrCreate(SERVER, UUID.randomUUID());
        byte[] otherPublic = other.getPublic().getEncoded();
        System.arraycopy(otherPublic, 0, validFormat, 6, otherPublic.length);
        Files.write(key(), validFormat);
        assertThrows(IOException.class, () -> store.loadOrCreate(SERVER, account));
        assertArrayEquals(validFormat, Files.readAllBytes(key()));
        byte[] corrupt = {1, 2, 3};
        Files.write(key(), corrupt);
        assertThrows(IOException.class, () -> store.loadOrCreate(SERVER, account));
        assertArrayEquals(corrupt, Files.readAllBytes(key()));
    }

    @Test public void portableFileCarriesIdentityAndMissingFileCreatesANewIdentity() throws Exception {
        var store = portable(root());
        KeyPair original = store.loadOrCreate(SERVER, account);
        Path copyRoot = folder.newFolder("other-instance").toPath().resolve("devices");
        var otherInstance = portable(copyRoot);
        otherInstance.loadOrCreate(SERVER, account);
        Path clone = copyRoot.resolve(SERVER).resolve(key().getFileName());
        Files.write(clone, Files.readAllBytes(key()));
        assertArrayEquals(original.getPrivate().getEncoded(), otherInstance.loadOrCreate(SERVER, account).getPrivate().getEncoded());
        Files.delete(key());
        assertFalse(Arrays.equals(original.getPublic().getEncoded(), store.loadOrCreate(SERVER, account).getPublic().getEncoded()));
    }

    @Test public void installedKeyHasRestrictedAccess() throws Exception {
        portable(root()).loadOrCreate(SERVER, account);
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
