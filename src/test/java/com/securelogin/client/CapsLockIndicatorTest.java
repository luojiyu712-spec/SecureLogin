package com.securelogin.client;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class CapsLockIndicatorTest {
    @Test public void eachPasswordFieldCanShowTheWarning() {
        for (String key : List.of("password", "current_password", "new_password", "confirm_password")) {
            var field = new CapsLockIndicator(key, () -> true);
            assertFalse(key, field.warning());
            field.update(true, true, true);
            assertTrue(key, field.warning());
        }
    }

    @Test public void nonPasswordAndUnknownFieldsNeverReadCapsLock() {
        for (String key : List.of("factor", "six", "invite", "binding", "new_name", "unknown", "other_password", "")) {
            var field = new CapsLockIndicator(key, () -> {
                fail("Unexpected lock-state read for " + key);
                return true;
            });
            field.update(true, true, true);
            assertFalse(key, field.warning());
        }
    }

    @Test public void losingAnyEligibilityConditionClearsTheWarningWithoutReadingAgain() {
        for (int missing = 0; missing < 3; missing++) {
            var reads = new AtomicInteger();
            var field = new CapsLockIndicator("password", () -> {
                reads.incrementAndGet();
                return true;
            });
            assertEquals(0, reads.get());
            field.update(true, true, true);
            assertTrue(field.warning());
            int before = reads.get();
            field.update(missing != 0, missing != 1, missing != 2);
            assertFalse(field.warning());
            assertEquals(before, reads.get());
            field.update(true, true, true);
            assertTrue(field.warning());
            assertTrue(reads.get() > before);
        }
    }

    @Test public void refreshesWhileTheSamePasswordFieldRemainsFocused() {
        var locked = new AtomicBoolean();
        var field = new CapsLockIndicator("current_password", locked::get);
        for (boolean on : new boolean[]{false, true, false, true}) {
            locked.set(on);
            field.update(true, true, true);
            assertEquals(on, field.warning());
        }
    }

    @Test public void unavailableReaderClearsAnExistingWarning() {
        var available = new AtomicBoolean(true);
        var field = new CapsLockIndicator("password", () -> {
            if (!available.get()) throw new UnsupportedOperationException();
            return true;
        });
        field.update(true, true, true);
        assertTrue(field.warning());
        available.set(false);
        field.update(true, true, true);
        assertFalse(field.warning());
    }

    @Test public void missingNativeSymbolLeavesTheWarningOff() {
        var field = new CapsLockIndicator("password", () -> { throw new UnsatisfiedLinkError(); });
        field.update(true, true, true);
        assertFalse(field.warning());
    }

    @Test public void separateFieldsDoNotShareTheLastReading() {
        var first = new CapsLockIndicator("new_password", () -> true);
        var second = new CapsLockIndicator("confirm_password", () -> false);
        first.update(true, true, true);
        second.update(true, true, true);
        assertTrue(first.warning());
        assertFalse(second.warning());
        second.update(false, false, false);
        assertTrue(first.warning());
    }

    @Test public void windowsToggleUsesOnlyTheLowBitEvenWhenTheKeyIsDown() {
        assertFalse(CapsLockIndicator.windowsToggle((short) 0));
        assertTrue(CapsLockIndicator.windowsToggle((short) 1));
        assertFalse(CapsLockIndicator.windowsToggle((short) 0x8000));
        assertTrue(CapsLockIndicator.windowsToggle((short) 0x8001));
        assertFalse(CapsLockIndicator.windowsToggle((short) 0xfffe));
        assertTrue(CapsLockIndicator.windowsToggle((short) 0xffff));
    }
}
