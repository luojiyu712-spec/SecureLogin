package com.securelogin.client;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Check.*;
import static com.securelogin.client.DeviceProofs.*;
import static org.junit.Assert.*;

public class DeviceKeyInspectionTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "bd".repeat(32);
    private final UUID account = UUID.randomUUID();
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path file() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path lock() { return file().resolveSibling(".create.lock"); }
    private DeviceKeyStore store() { return new DeviceKeyStore(root(), null); }

    @Test public void absentOrInvalidIdentitiesDoNotCreateFiles() throws Exception {
        var store = store();
        byte[] key = new byte[44];
        assertEquals(MISSING, store.inspect(SERVER, account, key));
        assertEquals(UNREADABLE, store.inspect("../invalid", account, key));
        assertEquals(UNREADABLE, store.inspect(SERVER, null, key));
        assertEquals(UNREADABLE, store.inspect(SERVER, account, null));
        assertTrue(Files.notExists(root()));
        key = active(store, SERVER, account).key();
        Files.delete(file());
        assertEquals(MISSING, store.inspect(SERVER, account, key));
        assertTrue(Files.notExists(file()));
    }

    @Test public void verifiesSessionKeyWithoutRewritingPermissionsOrContent() throws Exception {
        var store = store();
        byte[] key = active(store, SERVER, account).key();
        byte[] other = active(store, SERVER, UUID.randomUUID()).key();
        Path saved = Files.copy(file(), root().resolve("before"));
        var modified = Files.getLastModifiedTime(file());
        var unix = Files.getFileAttributeView(file(), PosixFileAttributeView.class);
        var windows = Files.getFileAttributeView(file(), AclFileAttributeView.class);
        if (unix != null) {
            unix.setPermissions(PosixFilePermissions.fromString("r--------"));
        } else {
            var permissions = EnumSet.allOf(AclEntryPermission.class);
            permissions.remove(AclEntryPermission.WRITE_NAMED_ATTRS);
            windows.setAcl(List.of(AclEntry.newBuilder(windows.getAcl().get(0)).setPermissions(permissions).build()));
        }
        var before = unix != null ? unix.readAttributes().permissions() : windows.getAcl();
        assertEquals(MATCH, store.inspect(SERVER, account, key));
        assertEquals(DIFFERENT, store.inspect(SERVER, account, other));
        assertEquals(before, unix != null ? unix.readAttributes().permissions() : windows.getAcl());
        assertEquals(modified, Files.getLastModifiedTime(file()));
        assertEquals(-1L, Files.mismatch(saved, file()));
    }

    @Test public void pendingAttemptIsNeitherPromotedNorArchived() throws Exception {
        var store = store();
        byte[] original = active(store, SERVER, account).key();
        byte[] staged = rotate(store, SERVER, account, original);
        var before = prompt(store, SERVER, account).sidecars;
        assertEquals(PENDING, store.inspect(SERVER, account, original));
        assertEquals(PENDING, store.inspect(SERVER, account, staged));
        assertEquals(before, prompt(store, SERVER, account).sidecars);
        assertArrayEquals(staged, pending(store, SERVER, account).key());
        assertArrayEquals(original, active(store, SERVER, account).key());
    }

    @Test public void busyOrMissingLockNeverTriggersAReplacementLock() throws Exception {
        var store = store();
        byte[] key = active(store, SERVER, account).key();
        try (var channel = FileChannel.open(lock(), StandardOpenOption.WRITE); var held = channel.lock()) {
            assertEquals(BUSY, store.inspect(SERVER, account, key));
            assertTrue(held.isValid());
        }
        assertEquals(MATCH, store.inspect(SERVER, account, key));
        Files.delete(lock());
        assertEquals(UNREADABLE, store.inspect(SERVER, account, key));
        assertTrue(Files.notExists(lock()));
    }

    @Test public void malformedFilesAndInvalidKeyPairsCannotReportAMatch() throws Exception {
        var store = store();
        active(store, SERVER, account);
        byte[] other = active(store, SERVER, UUID.randomUUID()).key();
        try (var edit = new java.io.RandomAccessFile(file().toFile(), "rw")) {
            edit.seek(6);
            edit.write(other);
        }
        assertEquals(DAMAGED, store.inspect(SERVER, account, other));
        byte[] invalid = {3, 1, 4};
        Files.write(file(), invalid);
        assertEquals(DAMAGED, store.inspect(SERVER, account, other));
        assertArrayEquals(invalid, Files.readAllBytes(file()));
    }

    @Test public void refusesIrregularPaths() throws Exception {
        var store = store();
        byte[] key = active(store, SERVER, account).key();
        var candidate = file().resolveSibling(account + ".device.pending");
        Files.createDirectory(candidate);
        assertEquals(UNREADABLE, store.inspect(SERVER, account, key));
        Files.delete(candidate);
        Path original = Files.move(file(), root().resolve("saved"));
        if (java.io.File.separatorChar == '/') {
            Files.createSymbolicLink(file(), original);
        } else {
            // Windows may require elevated privileges to create symbolic links.
            Files.createDirectory(file());
        }
        assertEquals(UNREADABLE, store.inspect(SERVER, account, key));
        assertTrue(Files.isRegularFile(original));
    }

    @Test public void inspectionNeverMigratesPortableKeysOrUpgradesDpapi() throws Exception {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        var hardware = new WindowsDeviceProtection.HardwareKey() {
            int wraps;
            @Override public byte[] wrap(byte[] secret) throws IOException {
                wraps++;
                throw new WindowsTpm.Unavailable("No TPM in test");
            }
            @Override public byte[] unwrap(byte[] ciphertext) { throw new AssertionError(); }
        };
        var windows = new DeviceKeyStore(root(), new WindowsDeviceProtection(hardware));
        byte[] key = active(store(), SERVER, account).key();
        Path initial = Files.copy(file(), root().resolve("initial"));
        assertEquals(MATCH, windows.inspect(SERVER, account, key));
        assertEquals(0, hardware.wraps);
        assertEquals(-1L, Files.mismatch(initial, file()));
        assertEquals(DeviceKeyStore.Protection.DPAPI, active(windows, SERVER, account).protection());
        Path protectedFile = Files.copy(file(), root().resolve("protected"));
        assertEquals(MATCH, windows.inspect(SERVER, account, key));
        assertEquals(LOCKED, store().inspect(SERVER, account, key));
        assertEquals(1, hardware.wraps);
        assertEquals(-1L, Files.mismatch(protectedFile, file()));
        assertFalse(windows.hasPending(SERVER, account));
    }
}
