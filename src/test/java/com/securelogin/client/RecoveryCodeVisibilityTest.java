package com.securelogin.client;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class RecoveryCodeVisibilityTest {
    @Test public void hidingWithholdsTheEntireListUntilExplicitlyShown() {
        var choice = new RecoveryCodeVisibility();
        var codes = List.of("example-one", "example-two");
        assertEquals("securelogin.codes_show", choice.buttonKey());
        assertTrue(choice.displayedCodes(codes).isEmpty());
        assertTrue(choice.displayedCodes(List.of("different-example")).isEmpty());
        assertEquals("securelogin.codes_show", choice.buttonKey());
        choice.toggle();
        assertEquals("securelogin.codes_hide", choice.buttonKey());
        assertSame(codes, choice.displayedCodes(codes));
        choice.toggle();
        assertTrue(choice.displayedCodes(codes).isEmpty());
    }

    @Test public void newScreenStartsHiddenWithoutChangingThePreviousChoice() {
        var previous = new RecoveryCodeVisibility();
        previous.toggle();
        var codes = List.of("sample");
        assertTrue(new RecoveryCodeVisibility().displayedCodes(codes).isEmpty());
        assertSame(codes, previous.displayedCodes(codes));
    }

    @Test public void focusDoesNotRestoreCodesAfterSwitchingAway() {
        var choice = new RecoveryCodeVisibility();
        choice.toggle();
        choice.update(false);
        choice.update(true);
        assertEquals("securelogin.codes_show", choice.buttonKey());
        assertTrue(choice.displayedCodes(List.of("sample")).isEmpty());
    }

    @Test public void revealExpiresAtThirtySecondsEvenAcrossClockWrap() {
        var now = new AtomicLong(Long.MAX_VALUE - 5);
        var choice = new RecoveryCodeVisibility(now::get);
        choice.toggle();
        now.addAndGet(29_999_999_999L);
        choice.update(true);
        assertEquals("securelogin.codes_hide", choice.buttonKey());
        now.incrementAndGet();
        choice.update(true);
        assertEquals("securelogin.codes_show", choice.buttonKey());
    }

    @Test public void onlyAnotherExplicitRevealRestartsTheTimer() {
        var now = new AtomicLong();
        var choice = new RecoveryCodeVisibility(now::get);
        choice.toggle();
        now.set(20_000_000_000L);
        choice.hide();
        choice.toggle();
        now.set(30_000_000_000L);
        choice.update(true);
        assertEquals("securelogin.codes_hide", choice.buttonKey());
        now.set(50_000_000_000L);
        choice.update(true);
        assertEquals("securelogin.codes_show", choice.buttonKey());
    }
}
