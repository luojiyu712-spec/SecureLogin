package com.securelogin.network;

import com.securelogin.network.Center.Action;
import com.securelogin.network.Center.View;
import java.util.List;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class CenterPasswordOptionsTest {
    private View view(Action action, String... rows) {
        return new View(UUID.randomUUID(), action, "Pilot", UUID.randomUUID(), false, 0, false, List.of(rows), "");
    }

    @Test public void newActionPreservesWireNumbersAndRequiresPassword() {
        assertEquals(6, Action.PASSWORD.ordinal());
        assertEquals(18, Action.DEVICE_HISTORY.ordinal());
        assertEquals(19, Action.PASSWORD_CLEAR_QUICK.ordinal());
        for (Action a : Action.values()) {
            assertEquals(a == Action.PASSWORD || a == Action.PASSWORD_CLEAR_QUICK, a.changesPassword());
            if (a.changesPassword()) assertTrue(a.needsPassword());
        }
    }

    @Test public void showsOnlyWhatTheServerOfferedOnTheHomePage() {
        var old = view(Action.HOME, "SIGN_OUT_OTHERS", "ROTATE_KEY", "DEVICE_HISTORY");
        assertFalse(old.offersPasswordClear());
        assertEquals(-1, old.remainingCodes());
        var current = view(Action.HOME, "PASSWORD_CLEAR_QUICK", "RECOVERY_LEFT=10");
        assertTrue(current.offersPasswordClear());
        assertEquals(10, current.remainingCodes());
        var other = view(Action.BEGIN_CODES, "PASSWORD_CLEAR_QUICK", "RECOVERY_LEFT=1");
        assertFalse(other.offersPasswordClear());
        assertEquals(-1, other.remainingCodes());
    }

    @Test public void distinguishesZeroRemainingFromInvalidOrDuplicateCounts() {
        for (int n = 0; n <= 10; n++)
            assertEquals(n, view(Action.HOME, "RECOVERY_LEFT=" + n).remainingCodes());
        for (String s : List.of("", " 1", "-1", "11", "01", "x", "1.5", "9".repeat(120)))
            assertEquals(-1, view(Action.HOME, "RECOVERY_LEFT=" + s).remainingCodes());
        assertEquals(-1, view(Action.HOME, "RECOVERY_LEFT=0", "RECOVERY_LEFT=9").remainingCodes());
    }
}
