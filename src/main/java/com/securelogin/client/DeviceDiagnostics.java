package com.securelogin.client;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One short-lived result pair per click. Workers never hold a screen or post to a connection. */
final class DeviceDiagnostics {
    enum Signing { VERIFIED, UNAVAILABLE, UNSUPPORTED, FAILED, BUSY, TIMED_OUT }
    private static final Executor FILE_WORKER = worker("device inspection");
    private static final Executor TPM_WORKER = worker("TPM inspection");
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(8);

    private final CompletableFuture<DeviceKeyStore.Check> file = new CompletableFuture<>();
    private final CompletableFuture<Signing> signing = new CompletableFuture<>();
    private final LongSupplier clock;
    private final long started;

    // A slow native call cannot safely be killed. Allow at most one worker per
    // check, with no backlog and no dependency on the login executor.
    private static Executor worker(String name) {
        return new ThreadPoolExecutor(0, 1, 20, TimeUnit.SECONDS, new SynchronousQueue<>(), task -> {
            Thread thread = new Thread(task, "SecureLogin " + name);
            thread.setDaemon(true);
            return thread;
        });
    }

    DeviceDiagnostics(DeviceSession session) {
        this(FILE_WORKER, TPM_WORKER, session::inspect, DeviceDiagnostics::probeSigning, System::nanoTime);
    }

    DeviceDiagnostics(Executor files, Executor tpm, Supplier<DeviceKeyStore.Check> inspect,
                      Supplier<Signing> probe, LongSupplier clock) {
        this.clock = clock;
        started = clock.getAsLong();
        submit(files, file, inspect, DeviceKeyStore.Check.BUSY, DeviceKeyStore.Check.UNREADABLE, DeviceKeyStore.Check.TIMED_OUT);
        submit(tpm, signing, probe, Signing.BUSY, Signing.FAILED, Signing.TIMED_OUT);
    }

    private <T> void submit(Executor worker, CompletableFuture<T> result, Supplier<T> action,
                            T busy, T failure, T timedOut) {
        try {
            worker.execute(() -> {
                if (result.isDone() || expired()) {
                    result.complete(timedOut);
                    return;
                }
                T value;
                try {
                    value = action.get();
                } catch (RuntimeException | LinkageError e) {
                    value = failure;
                }
                result.complete(expired() ? timedOut : value);
            });
        } catch (RejectedExecutionException occupied) {
            result.complete(busy);
        }
    }

    private boolean expired() { return clock.getAsLong() - started >= TIMEOUT; }

    DeviceKeyStore.Check file() {
        if (expired()) file.complete(DeviceKeyStore.Check.TIMED_OUT);
        return file.getNow(null);
    }

    Signing signing() {
        if (expired()) signing.complete(Signing.TIMED_OUT);
        return signing.getNow(null);
    }

    private static Signing probeSigning() {
        if (java.io.File.separatorChar != '\\') return Signing.UNSUPPORTED;
        try {
            WindowsTpm.checkSigning();
            return Signing.VERIFIED;
        } catch (WindowsTpm.Unavailable unavailable) {
            return Signing.UNAVAILABLE;
        } catch (IOException | GeneralSecurityException failed) {
            return Signing.FAILED;
        }
    }
}
