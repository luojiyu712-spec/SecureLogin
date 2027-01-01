package com.securelogin.client;

import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import net.minecraft.client.Minecraft;

/** Controls only presentation. The server owns the lifetime of the pending enrollment. */
final class TotpEnrollmentVisibility {
    enum Mode { HIDDEN, QR, KEY }

    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private static final long DURATION = 30 * SECOND;
    private final LongSupplier clock;
    private Mode mode = Mode.HIDDEN;
    private long deadline;

    TotpEnrollmentVisibility() { this(System::nanoTime); }
    TotpEnrollmentVisibility(LongSupplier clock) { this.clock = clock; }

    Mode mode() { return mode; }

    void toggle(Mode selected) {
        if (selected == Mode.HIDDEN || selected == mode) {
            hide();
            return;
        }
        mode = selected;
        deadline = clock.getAsLong() + DURATION;
    }

    void hide() { mode = Mode.HIDDEN; }

    void tick() {
        if (mode != Mode.HIDDEN) update(Minecraft.getInstance().isWindowActive());
    }

    void update(boolean focused) {
        if (!focused || (mode != Mode.HIDDEN && clock.getAsLong() - deadline >= 0)) hide();
    }

    int secondsLeft() {
        if (mode == Mode.HIDDEN) return 0;
        long remaining = deadline - clock.getAsLong();
        return remaining <= 0 ? 0 : (int) ((remaining + SECOND - 1) / SECOND);
    }
}
