package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Check.*;
import static com.securelogin.client.DeviceProofs.*;
import static org.junit.Assert.*;

/** Pause only the inspection's hardware call. All file protection still uses Windows DPAPI. */
public class DeviceInspectionConcurrencyTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String SERVER = "ca".repeat(32);
    private final UUID account = UUID.randomUUID();
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch resume = new CountDownLatch(1);
    private final AtomicBoolean pauseNext = new AtomicBoolean();
    private final ExecutorService workers = Executors.newFixedThreadPool(2, task -> {
        var thread = new Thread(task, "Device inspection concurrency test");
        thread.setDaemon(true);
        return thread;
    });
    private DeviceKeyStore store;
    private Path file;
    private byte[] original;
    private Future<DeviceKeyStore.Check> inspection;

    @Before public void pauseInspection() throws Exception {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        var hardware = new WindowsDeviceProtection.HardwareKey() {
            @Override public byte[] wrap(byte[] secret) { return secret.clone(); }

            @Override public byte[] unwrap(byte[] ciphertext) throws IOException {
                if (pauseNext.compareAndSet(true, false)) {
                    entered.countDown();
                    try {
                        assertTrue("Inspection never released", resume.await(30, TimeUnit.SECONDS));
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException(interrupted);
                    }
                }
                return ciphertext.clone();
            }
        };
        Path root = temp.getRoot().toPath().resolve("devices");
        store = new DeviceKeyStore(root, new WindowsDeviceProtection(hardware));
        file = root.resolve(SERVER).resolve(account + ".device");
        original = active(store, SERVER, account).key();
        pauseNext.set(true);
        inspection = workers.submit(() -> store.inspect(SERVER, account, original));
        assertTrue("Inspection did not reach hardware", entered.await(5, TimeUnit.SECONDS));
    }

    @After public void stopWorkers() throws Exception {
        resume.countDown();
        workers.shutdown();
        if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private DeviceKeyStore.Check finishInspection() throws Exception {
        assertFalse("Inspection should still be waiting for hardware", inspection.isDone());
        resume.countDown();
        return inspection.get(5, TimeUnit.SECONDS);
    }

    @Test public void signInCompletesWhileInspectionWaitsForHardware() throws Exception {
        byte[] before = Files.readAllBytes(file);
        var login = workers.submit(() -> login(store, SERVER, account, DeviceKeyStore.Source.ACTIVE, null));
        assertArrayEquals(original, login.get(5, TimeUnit.SECONDS).key());
        assertEquals(MATCH, finishInspection());
        assertArrayEquals(before, Files.readAllBytes(file));
    }

    @Test public void pendingChangeTakesPrecedenceOverVerifiedSnapshot() throws Exception {
        byte[] before = Files.readAllBytes(file);
        var rotation = workers.submit(() -> rotate(store, SERVER, account, original));
        byte[] replacement = rotation.get(5, TimeUnit.SECONDS);
        var sidecars = prompt(store, SERVER, account).sidecars;
        assertEquals(PENDING, finishInspection());
        assertArrayEquals(before, Files.readAllBytes(file));
        assertEquals(sidecars, prompt(store, SERVER, account).sidecars);
        assertArrayEquals(replacement, pending(store, SERVER, account).key());
    }

    @Test public void completedRotationInvalidatesSnapshotAndPreservesReplacement() throws Exception {
        var rotation = workers.submit(() -> {
            byte[] replacement = rotate(store, SERVER, account, original);
            store.promote(SERVER, account, replacement);
            return replacement;
        });
        byte[] replacement = rotation.get(5, TimeUnit.SECONDS);
        byte[] afterRotation = Files.readAllBytes(file);
        assertEquals(CHANGED, finishInspection());
        assertArrayEquals(afterRotation, Files.readAllBytes(file));
        assertEquals(DIFFERENT, store.inspect(SERVER, account, original));
        assertEquals(MATCH, store.inspect(SERVER, account, replacement));
    }

    @Test public void missingOriginalCannotReportMatchOrRecreateTheFile() throws Exception {
        Path saved = Files.move(file, temp.getRoot().toPath().resolve("saved.device"));
        byte[] before = Files.readAllBytes(saved);
        assertEquals(MISSING, finishInspection());
        assertTrue(Files.notExists(file));
        assertArrayEquals(before, Files.readAllBytes(saved));
    }
}
