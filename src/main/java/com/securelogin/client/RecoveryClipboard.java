package com.securelogin.client;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Owned by the client thread. Never retain a screen, a code list or the copied string. */
final class RecoveryClipboard {
    @FunctionalInterface interface Backend {
        Receipt write(String text);
    }

    @FunctionalInterface interface Receipt {
        // True means our copy was cleared or has already been replaced. False means busy.
        boolean clearIfCurrent();
    }

    static final int LIFETIME_SECONDS = 30;
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final int MAX_ATTEMPTS = 5;
    private final Backend backend;
    private final LongSupplier clock;
    private Receipt receipt;
    private long ticket;
    private long deadline;
    private long nextAttempt;
    private int attempts;

    RecoveryClipboard(Backend backend, LongSupplier clock) {
        this.backend = backend;
        this.clock = clock;
    }

    long copy(String text) {
        if (text == null || text.isEmpty() || text.indexOf(0) >= 0) return 0;
        Receipt next;
        try {
            next = backend.write(text);
        } catch (RuntimeException | LinkageError failed) {
            return 0;
        }
        if (next == null) return 0;
        receipt = next;
        if (++ticket == 0) ticket++;
        attempts = 0;
        nextAttempt = deadline = clock.getAsLong() + LIFETIME_SECONDS * SECOND;
        return ticket;
    }

    int secondsLeft(long id) {
        if (receipt == null || id != ticket) return 0;
        long remaining = deadline - clock.getAsLong();
        return remaining <= 0 ? 0 : (int) ((remaining + SECOND - 1) / SECOND);
    }

    void tick() {
        if (receipt == null || clock.getAsLong() - nextAttempt < 0) return;
        if (clear() || ++attempts >= MAX_ATTEMPTS) receipt = null;
        else nextAttempt = clock.getAsLong() + SECOND;
    }

    void shutdown() {
        if (receipt != null) clear();
        receipt = null;
    }

    private boolean clear() {
        try {
            return receipt.clearIfCurrent();
        } catch (RuntimeException | LinkageError busy) {
            return false;
        }
    }
}
