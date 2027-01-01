package com.securelogin.client;

import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceProofs.*;
import static java.nio.file.StandardOpenOption.*;
import static org.junit.Assert.*;

/** Exercise both overlapping locks in one JVM and a lock owned by another launcher. */
public class DeviceLockTimeoutTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "ea".repeat(32);
    private final UUID account = UUID.randomUUID();

    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path directory() { return root().resolve(SERVER); }
    private Path lock() { return directory().resolve(".create.lock"); }
    private Path file() { return directory().resolve(account + ".device"); }
    private Path origin() { return directory().resolve(account + ".device.pending.origin"); }
    private DeviceKeyStore store(long waitMillis) { return new DeviceKeyStore(root(), null, waitMillis); }

    @Test(timeout = 10_000) public void firstLoginTimeoutDoesNotCreateAnIdentity() throws Exception {
        var store = store(150);
        Files.createDirectories(directory());
        try (var channel = FileChannel.open(lock(), CREATE_NEW, WRITE); var held = channel.lock()) {
            var start = System.nanoTime();
            assertThrows(DeviceKeyStore.Busy.class, () -> active(store, SERVER, account));
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            assertTrue("Unexpected wait in ms: " + elapsed, elapsed >= 100 && elapsed < 3000);
            assertTrue(held.isValid());
            assertTrue(Files.notExists(file()));
            assertFalse(store.hasPending(SERVER, account));
            assertTrue(Files.notExists(origin()));
        }
        var created = active(store, SERVER, account);
        assertArrayEquals(created.key(), active(store, SERVER, account).key());
    }

    @Test(timeout = 10_000) public void timeoutsNeverStageCommitOrDiscardAnIdentity() throws Exception {
        var store = store(100);
        byte[] original = active(store, SERVER, account).key();
        var before = Files.copy(file(), root().resolve("original"));
        try (var channel = FileChannel.open(lock(), WRITE); var held = channel.lock()) {
            assertThrows(DeviceKeyStore.Busy.class, () -> rotate(store, SERVER, account, original));
            assertFalse(store.hasPending(SERVER, account));
            assertTrue(Files.notExists(origin()));
        }
        byte[] next = rotate(store, SERVER, account, original);
        var choice = prompt(store, SERVER, account);
        try (var channel = FileChannel.open(lock(), WRITE); var held = channel.lock()) {
            assertThrows(DeviceKeyStore.Busy.class, () -> store.promote(SERVER, account, next));
            assertThrows(DeviceKeyStore.Busy.class, () -> store.discard(SERVER, account, next));
            assertThrows(DeviceKeyStore.Busy.class, () -> store.keepOriginal(SERVER, account, original, choice.sidecars));
        }
        assertEquals(-1L, Files.mismatch(before, file()));
        assertEquals(choice.sidecars, prompt(store, SERVER, account).sidecars);
        assertArrayEquals(next, pending(store, SERVER, account).key());
        store.promote(SERVER, account, next);
        assertArrayEquals(next, active(store, SERVER, account).key());
    }

    private static void awaitWait(Thread worker) throws InterruptedException {
        long start = System.nanoTime();
        while (worker.isAlive() && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(3)) {
            if (worker.getState() == Thread.State.TIMED_WAITING) return;
            Thread.sleep(2);
        }
        fail("Expected a lock waiter");
    }

    @Test(timeout = 15_000) public void shortContentionResumesTheSameLogin() throws Exception {
        var store = store(5000);
        byte[] original = active(store, SERVER, account).key();
        var result = new FutureTask<>(() -> active(store, SERVER, account));
        var worker = new Thread(result);
        try {
            try (var channel = FileChannel.open(lock(), WRITE); var held = channel.lock()) {
                worker.start();
                awaitWait(worker);
                assertFalse(result.isDone());
            }
            assertArrayEquals(original, result.get(5, TimeUnit.SECONDS).key());
        } finally {
            worker.interrupt();
            worker.join(2000);
        }
    }

    @Test(timeout = 15_000) public void interruptExitsEarlyAndPreservesTheInterruptFlag() throws Exception {
        var store = store(8000);
        byte[] original = active(store, SERVER, account).key();
        var before = Files.copy(file(), root().resolve("original"));
        var result = new FutureTask<>(() -> {
            assertThrows(InterruptedIOException.class, () -> active(store, SERVER, account));
            return Thread.currentThread().isInterrupted();
        });
        var worker = new Thread(result);
        try (var channel = FileChannel.open(lock(), WRITE); var held = channel.lock()) {
            worker.start();
            awaitWait(worker);
            worker.interrupt();
            assertTrue(result.get(3, TimeUnit.SECONDS));
            assertTrue(held.isValid());
        } finally {
            worker.interrupt();
            worker.join(2000);
        }
        assertEquals(-1L, Files.mismatch(before, file()));
        assertArrayEquals(original, active(store, SERVER, account).key());
    }

    // A separate JVM exercises FileChannel.tryLock returning null instead of throwing
    // OverlappingFileLockException. Closing the parent's pipe releases the lock.
    public static final class OtherLauncher {
        public static void main(String[] args) throws Exception {
            try (var channel = FileChannel.open(Path.of(args[0]), WRITE); var held = channel.lock()) {
                Files.createFile(Path.of(args[1]));
                System.in.read();
            }
        }
    }

    @Test(timeout = 30_000) public void externalLockReportsBusyWithoutReplacingTheKey() throws Exception {
        var store = store(150);
        byte[] original = active(store, SERVER, account).key();
        var before = Files.copy(file(), root().resolve("original"));
        var ready = root().resolve("ready");
        var executable = Path.of(System.getProperty("java.home"), "bin",
                java.io.File.separatorChar == '\\' ? "java.exe" : "java");
        var classes = Path.of(OtherLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var launcher = new ProcessBuilder(executable.toString(), "-cp", classes.toString(), OtherLauncher.class.getName(),
                lock().toString(), ready.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (var pipe = launcher.getOutputStream()) {
            long start = System.nanoTime();
            while (!Files.exists(ready) && launcher.isAlive()
                    && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(10)) Thread.sleep(10);
            assertTrue("External lock not acquired", Files.exists(ready));
            assertEquals(DeviceKeyStore.Check.BUSY, store.inspect(SERVER, account, original));
            assertThrows(DeviceKeyStore.Busy.class, () -> active(store, SERVER, account));
            assertEquals(-1L, Files.mismatch(before, file()));
        } finally {
            if (!launcher.waitFor(5, TimeUnit.SECONDS)) launcher.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
        assertEquals(0, launcher.exitValue());
        assertEquals(DeviceKeyStore.Check.MATCH, store.inspect(SERVER, account, original));
        assertArrayEquals(original, active(store, SERVER, account).key());
    }
}
