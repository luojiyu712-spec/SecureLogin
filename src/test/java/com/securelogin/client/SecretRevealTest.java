package com.securelogin.client;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

public class SecretRevealTest {
    private static final long SECOND = 1_000_000_000L;
    private final AtomicLong now = new AtomicLong();
    private final SecretReveal reveal = new SecretReveal(now::get);

    private void expect(SecretReveal field, int seconds) {
        field.update(true);
        assertEquals(seconds > 0, field.shown());
        assertEquals(seconds, field.secondsLeft());
    }

    @Test public void startsHiddenAndStaysHiddenUntilExplicitlyRevealed() {
        assertFalse(reveal.shown());
        expect(reveal, 0);
        now.set(20 * SECOND);
        expect(reveal, 0);
        reveal.toggle();
        expect(reveal, 10);
    }

    @Test public void fieldsUsingTheSameClockHaveIndependentDeadlines() {
        reveal.toggle();
        now.set(4 * SECOND);
        var other = new SecretReveal(now::get);
        expect(other, 0);
        other.toggle();
        expect(reveal, 6);
        expect(other, 10);
        now.set(10 * SECOND);
        expect(reveal, 0);
        expect(other, 4);
    }

    @Test public void countRoundsUpUntilTheExactTenSecondBoundary() {
        reveal.toggle();
        now.set(SECOND - 1);
        expect(reveal, 10);
        now.incrementAndGet();
        expect(reveal, 9);
        now.set(10 * SECOND - 1);
        expect(reveal, 1);
        now.incrementAndGet();
        expect(reveal, 0);
    }

    @Test public void repeatedUpdatesAndReadsNeverExtendTheDeadline() {
        reveal.toggle();
        for (int i = 0; i <= 40; i++) {
            now.set(i * SECOND / 4);
            expect(reveal, 10 - i / 4);
            expect(reveal, 10 - i / 4);
        }
    }

    @Test public void togglingOffAndRevealingAgainStartsAFreshTenSeconds() {
        reveal.toggle();
        now.set(7 * SECOND);
        reveal.toggle();
        expect(reveal, 0);
        now.set(9 * SECOND);
        reveal.toggle();
        expect(reveal, 10);
        now.set(10 * SECOND);
        expect(reveal, 9);
        now.set(19 * SECOND);
        expect(reveal, 0);
    }

    @Test public void explicitHideIsImmediateAndIdempotent() {
        reveal.hide();
        expect(reveal, 0);
        reveal.toggle();
        expect(reveal, 10);
        reveal.hide();
        assertFalse(reveal.shown());
        reveal.hide();
        expect(reveal, 0);
        now.set(SECOND);
        expect(reveal, 0);
    }

    @Test public void losingWindowFocusHidesImmediatelyAndRefocusingDoesNotReveal() {
        reveal.toggle();
        now.set(2 * SECOND);
        reveal.update(false);
        assertFalse(reveal.shown());
        expect(reveal, 0);
        now.set(3 * SECOND);
        expect(reveal, 0);
        reveal.toggle();
        expect(reveal, 10);
    }

    @Test public void expirySurvivesNanoTimeWraparound() {
        now.set(Long.MAX_VALUE - SECOND);
        reveal.toggle();
        expect(reveal, 10);
        now.addAndGet(10 * SECOND - 1);
        expect(reveal, 1);
        now.incrementAndGet();
        expect(reveal, 0);
    }
}
