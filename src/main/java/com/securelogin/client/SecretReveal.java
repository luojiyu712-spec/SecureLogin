package com.securelogin.client;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Per-field display timer. It never receives a credential or a reference to the form. */
final class SecretReveal {
    static final int DURATION_SECONDS = 10;
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private final LongSupplier clock;
    private boolean shown;
    private long deadline;

    SecretReveal(LongSupplier clock) { this.clock = clock; }

    boolean shown() { return shown; }

    void toggle() {
        shown = !shown;
        if (shown) deadline = clock.getAsLong() + DURATION_SECONDS * SECOND;
    }

    void hide() { shown = false; }

    void update(boolean windowActive) {
        if (shown && (!windowActive || clock.getAsLong() - deadline >= 0)) hide();
    }

    int secondsLeft() {
        if (!shown) return 0;
        long remaining = deadline - clock.getAsLong();
        return remaining <= 0 ? 0 : (int) ((remaining + SECOND - 1) / SECOND);
    }
}
