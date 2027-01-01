package com.securelogin.client;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Protection.ANDROID_APP;
import static com.securelogin.client.DeviceProofs.active;
import static org.junit.Assert.*;

/** A private directory per test. No Android provider or real launcher profile is involved. */
public class AndroidAppKeyFileTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private Path directory() { return folder.getRoot().toPath(); }
    private Path file() { return directory().resolve(".android-wrap-v1"); }

    private void only(Path... expected) throws IOException {
        try (var paths = Files.list(directory())) {
            assertEquals(Set.of(expected), Set.copyOf(paths.toList()));
        }
    }

    private static byte[] copy(ByteBuffer bytes) {
        byte[] result = new byte[bytes.remaining()];
        bytes.duplicate().get(result);
        return result;
    }

    private static void write(Path staged, ByteBuffer bytes) throws IOException {
        Files.write(staged, copy(bytes), StandardOpenOption.WRITE);
    }

    @Test public void createsOneRawAesKeyAndReusesIt() throws Exception {
        var key = AndroidAppKeyFile.load(file(), true);
        assertEquals("AES", key.getAlgorithm());
        assertEquals(32, Files.size(file()));
        assertArrayEquals(Files.readAllBytes(file()), key.getEncoded());
        assertEquals(key, AndroidAppKeyFile.load(file(), false));
        assertEquals(key, AndroidAppKeyFile.load(file(), true));
        only(file());
    }

    @Test public void oldReadOnlyKeyNeedsNoRewrite() throws Exception {
        byte[] old = new byte[32];
        Arrays.fill(old, (byte) 17);
        Files.write(file(), old);
        assertTrue(file().toFile().setReadOnly());
        try {
            for (boolean create : new boolean[]{false, true})
                assertArrayEquals(old, AndroidAppKeyFile.load(file(), create).getEncoded());
            assertArrayEquals(old, Files.readAllBytes(file()));
            only(file());
        } finally {
            assertTrue(file().toFile().setWritable(true));
        }
    }

    @Test public void readOfMissingFileDoesNotProvision() throws Exception {
        assertThrows(IOException.class, () -> AndroidAppKeyFile.load(file(), false));
        only();
    }

    @Test public void malformedExistingFileIsNeverReplaced() throws Exception {
        for (int size : new int[]{0, 1, 31, 33, 4096}) {
            var old = new byte[size];
            Files.write(file(), old);
            for (boolean create : new boolean[]{false, true})
                assertThrows(IOException.class, () -> AndroidAppKeyFile.load(file(), create));
            assertArrayEquals(old, Files.readAllBytes(file()));
            only(file());
        }
    }

    @Test public void directoryCannotBecomeAKeyFile() throws Exception {
        Files.createDirectory(file());
        assertThrows(IOException.class, () -> AndroidAppKeyFile.load(file(), true));
        assertTrue(Files.isDirectory(file()));
        only(file());
    }

    @Test public void writerSeesPrivateStagingFileAndReadOnlyBytesThatAreCleared() throws Exception {
        var captured = new ByteBuffer[1];
        var expected = new byte[32];
        AndroidAppKeyFile.create(file(), (staged, bytes) -> {
            assertEquals(directory(), staged.getParent());
            assertTrue(Files.isRegularFile(staged));
            assertTrue(Files.notExists(file()));
            var posix = Files.getFileAttributeView(staged, PosixFileAttributeView.class);
            if (posix != null) {
                assertEquals(PosixFilePermissions.fromString("rw-------"), posix.readAttributes().permissions());
            } else {
                var acl = Files.getFileAttributeView(staged, AclFileAttributeView.class);
                assertNotNull(acl);
                var entries = acl.getAcl();
                assertEquals(1, entries.size());
                assertEquals(AclEntryType.ALLOW, entries.get(0).type());
                assertEquals(acl.getOwner(), entries.get(0).principal());
            }
            assertTrue(bytes.isReadOnly());
            assertEquals(32, bytes.remaining());
            captured[0] = bytes.duplicate();
            bytes.get(expected);
            Files.write(staged, expected);
        }, Files::createLink);
        assertArrayEquals(new byte[32], copy(captured[0]));
        assertArrayEquals(expected, Files.readAllBytes(file()));
        only(file());
    }

    private void rejectWrite(AndroidAppKeyFile.Writer writer) throws Exception {
        var captured = new ByteBuffer[1];
        assertThrows(IOException.class, () -> AndroidAppKeyFile.create(file(), (staged, bytes) -> {
            captured[0] = bytes.duplicate();
            writer.write(staged, bytes);
        }, (target, staged) -> fail("Invalid data must not reach publication")));
        assertArrayEquals(new byte[32], copy(captured[0]));
        only();
    }

    @Test public void incompleteWriteIsNotPublished() throws Exception {
        rejectWrite((staged, bytes) -> Files.write(staged, Arrays.copyOf(copy(bytes), 31)));
    }

    @Test public void unexpectedExtraByteIsNotPublished() throws Exception {
        rejectWrite((staged, bytes) -> Files.write(staged, Arrays.copyOf(copy(bytes), 33)));
    }

    @Test public void wrongBytesWithCorrectLengthAreNotPublished() throws Exception {
        rejectWrite((staged, bytes) -> {
            byte[] data = copy(bytes);
            data[31] ^= 1;
            Files.write(staged, data);
        });
    }

    @Test public void failedFirstWriteCanBeRetried() throws Exception {
        rejectWrite((staged, bytes) -> {
            Files.write(staged, new byte[]{1});
            throw new IOException("Simulated disk full");
        });
        assertEquals(32, AndroidAppKeyFile.load(file(), true).getEncoded().length);
        only(file());
    }

    @Test public void interruptedWriteLeavesNoPartialKey() throws Exception {
        rejectWrite((staged, bytes) -> {
            write(staged, bytes);
            throw new InterruptedIOException("Simulated interrupted flush");
        });
    }

    @Test public void interruptionBeforePublicationPreservesFlagAndRemovesStage() throws Exception {
        assertFalse(Thread.currentThread().isInterrupted());
        try {
            assertThrows(InterruptedIOException.class, () -> AndroidAppKeyFile.create(file(), (staged, bytes) -> {
                write(staged, bytes);
                Thread.currentThread().interrupt();
            }, (target, staged) -> fail("Interrupted write reached publication")));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        only();
    }

    @Test public void explicitCreationRejectsAnExistingTargetBeforeWriting() throws Exception {
        byte[] old = {1, 2};
        Files.write(file(), old);
        assertThrows(IOException.class, () -> AndroidAppKeyFile.create(file(),
                (staged, bytes) -> fail("Already occupied"), Files::createLink));
        assertArrayEquals(old, Files.readAllBytes(file()));
        only(file());
    }

    @Test public void publicationCannotReplaceAnotherWritersKey() throws Exception {
        var winner = new byte[32];
        var sibling = Files.createTempFile(directory(), ".other-", ".tmp");
        assertThrows(IOException.class, () -> AndroidAppKeyFile.create(file(), AndroidAppKeyFileTest::write,
                (target, staged) -> {
                    Files.write(target, winner, StandardOpenOption.CREATE_NEW);
                    Files.createLink(target, staged);
                }));
        assertArrayEquals(winner, Files.readAllBytes(file()));
        only(file(), sibling);
    }

    @Test public void moveFallbackCannotReplaceConcurrentFile() throws Exception {
        var winner = new byte[]{1, 2, 3};
        assertThrows(IOException.class, () -> AndroidAppKeyFile.create(file(), AndroidAppKeyFileTest::write,
                (target, staged) -> {
                    Files.write(target, winner, StandardOpenOption.CREATE_NEW);
                    throw new UnsupportedOperationException("No hard links");
                }));
        assertArrayEquals(winner, Files.readAllBytes(file()));
        only(file());
    }

    @Test public void ordinaryPublicationFailureLeavesNoTemporaryFile() throws Exception {
        assertThrows(IOException.class, () -> AndroidAppKeyFile.create(file(), AndroidAppKeyFileTest::write,
                (target, staged) -> { throw new IOException("Publication failed"); }));
        only();
    }

    private void fallback(AndroidAppKeyFile.Linker linker) throws Exception {
        byte[] expected = new byte[32];
        AndroidAppKeyFile.create(file(), (staged, bytes) -> {
            bytes.get(expected);
            Files.write(staged, expected);
        }, linker);
        assertArrayEquals(expected, AndroidAppKeyFile.load(file(), false).getEncoded());
        only(file());
    }

    @Test public void unsupportedLinksAllowVerifiedMove() throws Exception {
        fallback((target, staged) -> { throw new UnsupportedOperationException("No hard links"); });
    }

    @Test public void fileSystemRefusingLinksAllowsVerifiedMove() throws Exception {
        fallback((target, staged) -> { throw new FileSystemException(target.toString(), null, "Links denied"); });
    }

    private DeviceKeyStore store() {
        Path devices = directory().resolve("devices");
        return new DeviceKeyStore(devices, null, new AndroidDeviceProtector(devices, null), 5000);
    }

    @Test public void concurrentAccountsShareOneAppKeyAndReopenTheirOwnIdentities() throws Exception {
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        var a = UUID.randomUUID();
        var b = UUID.randomUUID();
        String first = "91".repeat(32), second = "92".repeat(32);
        try {
            var one = pool.submit(() -> { start.await(); return active(store(), first, a); });
            var two = pool.submit(() -> { start.await(); return active(store(), second, b); });
            start.countDown();
            var left = one.get(15, TimeUnit.SECONDS);
            var right = two.get(15, TimeUnit.SECONDS);
            assertEquals(ANDROID_APP, left.protection());
            assertEquals(ANDROID_APP, right.protection());
            assertFalse(Arrays.equals(left.key(), right.key()));
            byte[] app = Files.readAllBytes(file());
            assertEquals(32, app.length);
            assertArrayEquals(left.key(), active(store(), first, a).key());
            assertArrayEquals(right.key(), active(store(), second, b).key());
            assertArrayEquals(app, Files.readAllBytes(file()));
            only(file(), directory().resolve("devices"), directory().resolve(".android-wrap.lock"));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }
}
