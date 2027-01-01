package com.securelogin.client;

import java.util.concurrent.TimeUnit;
import org.junit.Test;

import static org.junit.Assert.*;

/** In-memory clipboard. Each write has its own identity, even when the text is identical. */
public class RecoveryClipboardTest {
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private long now;
    private String contents;
    private int revision, attempts;
    private boolean busy, failWrite, failClear;
    private final RecoveryClipboard clipboard = new RecoveryClipboard(this::write, () -> now);

    private RecoveryClipboard.Receipt write(String text) {
        if (failWrite) throw new IllegalStateException("Write unavailable");
        contents = text;
        int mine = ++revision;
        return () -> {
            attempts++;
            if (failClear) throw new IllegalStateException("Clear unavailable");
            if (busy) return false;
            if (revision == mine) contents = null;
            return true;
        };
    }

    private void tickAt(long nanos) {
        now = nanos;
        clipboard.tick();
    }

    @Test public void roundsUpAndClearsExactlyOnceAtThirtySeconds() {
        long ticket = clipboard.copy("sample");
        assertNotEquals(0L, ticket);
        assertEquals(0, clipboard.secondsLeft(0));
        assertEquals(30, clipboard.secondsLeft(ticket));
        tickAt(SECOND - 1);
        assertEquals(30, clipboard.secondsLeft(ticket));
        tickAt(SECOND);
        assertEquals(29, clipboard.secondsLeft(ticket));
        tickAt(30 * SECOND - 1);
        assertEquals(1, clipboard.secondsLeft(ticket));
        assertEquals(0, attempts);
        tickAt(30 * SECOND);
        assertNull(contents);
        assertEquals(0, clipboard.secondsLeft(ticket));
        tickAt(90 * SECOND);
        assertEquals(1, attempts);
    }

    @Test public void copyingAgainRestartsTheTimerEvenForIdenticalContent() {
        long first = clipboard.copy("sample");
        tickAt(20 * SECOND);
        long second = clipboard.copy("sample");
        assertNotEquals(0L, second);
        assertNotEquals(first, second);
        assertEquals(0, clipboard.secondsLeft(first));
        tickAt(30 * SECOND);
        assertEquals(20, clipboard.secondsLeft(second));
        assertEquals(0, attempts);
        tickAt(50 * SECOND);
        assertNull(contents);
    }

    @Test public void anExternalRewriteWithIdenticalTextEndsCleanupWithoutClearing() {
        clipboard.copy("sample");
        write("sample");
        tickAt(30 * SECOND);
        tickAt(31 * SECOND);
        clipboard.shutdown();
        assertEquals("sample", contents);
        assertEquals(1, attempts);
    }

    @Test public void failedWriteDoesNotCancelOrExtendEarlierCleanup() {
        long first = clipboard.copy("first");
        tickAt(29 * SECOND);
        failWrite = true;
        assertEquals(0L, clipboard.copy("second"));
        assertEquals(1, clipboard.secondsLeft(first));
        assertEquals("first", contents);
        tickAt(30 * SECOND);
        assertNull(contents);
    }

    @Test public void invalidPayloadsNeverReachTheBackend() {
        assertEquals(0L, clipboard.copy(null));
        assertEquals(0L, clipboard.copy(""));
        assertEquals(0L, clipboard.copy("before\0after"));
        assertEquals(0, revision);
        tickAt(30 * SECOND);
        assertEquals(0, attempts);
    }

    @Test public void unavailableNativeSupportReportsFailureWithoutSchedulingCleanup() {
        var missing = new RecoveryClipboard(text -> { throw new UnsatisfiedLinkError(); }, () -> now);
        var unavailable = new RecoveryClipboard(text -> null, () -> now);
        for (var backend : new RecoveryClipboard[]{missing, unavailable}) {
            assertEquals(0L, backend.copy("sample"));
            backend.shutdown();
        }
    }

    @Test public void busyAndThrowingBackendsRetryAtMostOnceASecond() {
        long ticket = clipboard.copy("sample");
        busy = true;
        tickAt(30 * SECOND);
        assertEquals(0, clipboard.secondsLeft(ticket));
        tickAt(31 * SECOND - 1);
        assertEquals(1, attempts);
        busy = false;
        failClear = true;
        tickAt(31 * SECOND);
        tickAt(32 * SECOND - 1);
        assertEquals(2, attempts);
        failClear = false;
        tickAt(32 * SECOND);
        assertNull(contents);
        tickAt(33 * SECOND);
        assertEquals(3, attempts);
    }

    @Test public void fiveFailuresStopRetriesAndTheNextCopyStillWorks() {
        clipboard.copy("first");
        busy = true;
        for (int second = 30; second <= 40; second++) tickAt(second * SECOND);
        assertEquals(5, attempts);
        busy = false;
        tickAt(50 * SECOND);
        assertEquals("first", contents);
        assertNotEquals(0L, clipboard.copy("second"));
        tickAt(80 * SECOND);
        assertNull(contents);
        assertEquals(6, attempts);
    }

    @Test public void aNewCopyCancelsAnOutstandingRetry() {
        clipboard.copy("first");
        busy = true;
        tickAt(30 * SECOND);
        busy = false;
        clipboard.copy("second");
        tickAt(31 * SECOND);
        assertEquals(1, attempts);
        assertEquals("second", contents);
        tickAt(60 * SECOND);
        assertNull(contents);
    }

    @Test public void shutdownExpiresOnlyTheActiveCopyWithoutWaiting() {
        clipboard.copy("sample");
        clipboard.shutdown();
        assertNull(contents);
        write("unrelated");
        tickAt(30 * SECOND);
        assertEquals("unrelated", contents);
        assertEquals(1, attempts);
    }
}
