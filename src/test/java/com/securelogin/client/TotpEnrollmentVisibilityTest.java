package com.securelogin.client;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

import static com.securelogin.client.TotpEnrollmentVisibility.Mode.*;
import static org.junit.Assert.assertEquals;

public class TotpEnrollmentVisibilityTest {
    private static final long SECOND = 1_000_000_000L;
    private final AtomicLong now = new AtomicLong();
    private final TotpEnrollmentVisibility page = new TotpEnrollmentVisibility(now::get);

    private void expect(TotpEnrollmentVisibility.Mode mode, int seconds) {
        page.update(true);
        assertEquals(mode, page.mode());
        assertEquals(seconds, page.secondsLeft());
    }

    @Test public void everyNewPageStartsHiddenIndependently() {
        expect(HIDDEN, 0);
        page.toggle(QR);
        var next = new TotpEnrollmentVisibility(now::get);
        next.update(true);
        assertEquals(HIDDEN, next.mode());
        assertEquals(0, next.secondsLeft());
        expect(QR, 30);
    }

    @Test public void selectingOneMethodReplacesTheOtherAndSelectingItAgainHidesIt() {
        page.toggle(QR);
        expect(QR, 30);
        page.toggle(KEY);
        expect(KEY, 30);
        page.toggle(QR);
        expect(QR, 30);
        page.toggle(QR);
        expect(HIDDEN, 0);
        page.toggle(KEY);
        page.toggle(KEY);
        expect(HIDDEN, 0);
    }

    @Test public void explicitHidingCancelsTheTimerAndIsIdempotent() {
        page.toggle(QR);
        page.toggle(HIDDEN);
        expect(HIDDEN, 0);
        page.toggle(KEY);
        page.hide();
        page.hide();
        expect(HIDDEN, 0);
    }

    @Test public void switchingMethodStartsItsOwnThirtySeconds() {
        page.toggle(QR);
        now.set(20 * SECOND);
        expect(QR, 10);
        page.toggle(KEY);
        expect(KEY, 30);
        now.set(30 * SECOND);
        expect(KEY, 20);
        now.set(50 * SECOND);
        expect(HIDDEN, 0);
    }

    @Test public void countdownRoundsPartialSecondsUpUntilExactExpiry() {
        page.toggle(KEY);
        now.set(SECOND - 1);
        expect(KEY, 30);
        now.incrementAndGet();
        expect(KEY, 29);
        now.set(30 * SECOND - 1);
        expect(KEY, 1);
        now.incrementAndGet();
        expect(HIDDEN, 0);
    }

    @Test public void returningFocusDoesNotRevealEitherSecret() {
        for (var mode : new TotpEnrollmentVisibility.Mode[]{QR, KEY}) {
            page.toggle(mode);
            expect(mode, 30);
            page.update(false);
            assertEquals(HIDDEN, page.mode());
            expect(HIDDEN, 0);
        }
    }

    @Test public void expirySurvivesNanoTimeOverflow() {
        now.set(Long.MAX_VALUE - SECOND);
        page.toggle(QR);
        now.addAndGet(30 * SECOND - 1);
        expect(QR, 1);
        now.incrementAndGet();
        expect(HIDDEN, 0);
    }
}
