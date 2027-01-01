package com.securelogin.client;

import com.securelogin.client.DeviceDiagnostics.Signing;
import com.securelogin.client.DeviceKeyStore.Check;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

import static org.junit.Assert.*;

public class DeviceDiagnosticsTest {
    private final AtomicLong now = new AtomicLong();
    private final AtomicReference<Runnable> fileTask = new AtomicReference<>();
    private final AtomicReference<Runnable> signingTask = new AtomicReference<>();
    private final Executor occupied = task -> { throw new RejectedExecutionException(); };

    private DeviceDiagnostics start() {
        return new DeviceDiagnostics(fileTask::set, signingTask::set, () -> Check.MATCH,
                () -> Signing.VERIFIED, now::get);
    }

    @Test public void eitherResultCanArriveFirst() {
        var run = start();
        assertNull(run.file());
        assertNull(run.signing());
        fileTask.get().run();
        assertEquals(Check.MATCH, run.file());
        assertNull(run.signing());
        signingTask.get().run();
        assertEquals(Signing.VERIFIED, run.signing());

        var next = start();
        signingTask.get().run();
        assertEquals(Signing.VERIFIED, next.signing());
        assertNull(next.file());
        fileTask.get().run();
        assertEquals(Check.MATCH, next.file());
    }

    @Test public void aBusyWorkerDoesNotBlockTheOtherCheckOrRunItsOwnTask() {
        var busyFile = new DeviceDiagnostics(occupied, Runnable::run, () -> {
            throw new AssertionError();
        }, () -> Signing.UNAVAILABLE, now::get);
        assertEquals(Check.BUSY, busyFile.file());
        assertEquals(Signing.UNAVAILABLE, busyFile.signing());
        var busyTpm = new DeviceDiagnostics(Runnable::run, occupied, () -> Check.PENDING, () -> {
            throw new AssertionError();
        }, now::get);
        assertEquals(Check.PENDING, busyTpm.file());
        assertEquals(Signing.BUSY, busyTpm.signing());
    }

    @Test public void providerErrorsAreIsolated() {
        var fileError = new DeviceDiagnostics(Runnable::run, Runnable::run,
                () -> { throw new IllegalStateException(); }, () -> Signing.VERIFIED, now::get);
        assertEquals(Check.UNREADABLE, fileError.file());
        assertEquals(Signing.VERIFIED, fileError.signing());
        var signingError = new DeviceDiagnostics(Runnable::run, Runnable::run, () -> Check.CHANGED,
                () -> { throw new UnsatisfiedLinkError(); }, now::get);
        assertEquals(Check.CHANGED, signingError.file());
        assertEquals(Signing.FAILED, signingError.signing());
    }

    @Test public void timeoutKeepsCompletedResultAndIgnoresLateCompletionAcrossRetries() {
        var first = start();
        fileTask.get().run();
        var late = signingTask.get();
        now.set(TimeUnit.SECONDS.toNanos(8) - 1);
        assertNull(first.signing());
        now.incrementAndGet();
        assertEquals(Signing.TIMED_OUT, first.signing());
        assertEquals(Check.MATCH, first.file());
        var retry = start();
        late.run();
        assertNull(retry.signing());
        signingTask.get().run();
        assertEquals(Signing.VERIFIED, retry.signing());
        assertEquals(Signing.TIMED_OUT, first.signing());
        now.addAndGet(TimeUnit.SECONDS.toNanos(8));
        assertEquals(Check.TIMED_OUT, retry.file());
        assertEquals(Signing.VERIFIED, retry.signing());
    }

    @Test public void anOverdueProviderCannotPublishEvenBeforeTheNextScreenTick() {
        var run = new DeviceDiagnostics(fileTask::set, Runnable::run, () -> {
            now.addAndGet(TimeUnit.SECONDS.toNanos(9));
            return Check.MATCH;
        }, () -> Signing.VERIFIED, now::get);
        fileTask.get().run();
        assertEquals(Check.TIMED_OUT, run.file());
        assertEquals(Signing.VERIFIED, run.signing());
    }
}
