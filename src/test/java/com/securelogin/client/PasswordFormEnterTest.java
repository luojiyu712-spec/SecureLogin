package com.securelogin.client;

import org.junit.Test;

import static com.securelogin.client.PasswordFormEnter.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PasswordFormEnterTest {
    @Test public void onlyMainAndKeypadEnterAreRecognized() {
        assertTrue(isEnter(257));
        assertTrue(isEnter(335));
        for (int key : new int[]{-1, 0, 10, 13, 32, 65, 256, 258, 259, 334, 336}) {
            assertFalse(isEnter(key));
        }
    }

    @Test public void twoFieldsAdvanceToConfirmationOrReturnToTheMissingPassword() {
        assertEquals(1, target(0, false, true));
        assertEquals(0, target(1, true, false));
        assertEquals(0, target(0, true, true));
        assertEquals(1, target(1, true, true));
    }

    @Test public void threeFieldsAdvanceInOrderSkippingAlreadyFilledValues() {
        assertEquals(1, target(0, false, true, true));
        assertEquals(2, target(0, false, false, true));
        assertEquals(2, target(1, false, false, true));
        assertEquals(2, target(1, true, false, true));
    }

    @Test public void reverseEntryWrapsToTheFirstOmission() {
        assertEquals(0, target(2, true, true, false));
        assertEquals(0, target(2, true, false, false));
        assertEquals(1, target(2, false, true, false));
        assertEquals(0, target(1, true, false, false));
    }

    @Test public void repeatedEnterNeverMovesPastAnEmptyOrRejectedField() {
        int focus = target(0, false, true, true);
        assertEquals(1, focus);
        for (int repeat = 0; repeat < 20; repeat++) {
            focus = target(focus, false, true, true);
            assertEquals(1, focus);
        }
        assertEquals(1, target(focus, false, true, false));
        assertEquals(2, target(2, true, false, true));
    }

    @Test public void completedFormsSubmitFromAnyValidField() {
        assertEquals(-1, SUBMIT);
        for (int i = 0; i < 2; i++) assertEquals(SUBMIT, target(i, false, false));
        for (int i = 0; i < 3; i++) assertEquals(SUBMIT, target(i, false, false, false));
    }

    @Test public void invalidFocusNeverSubmitsOrRedirects() {
        assertEquals(-2, IGNORE);
        assertEquals(IGNORE, target(-1, false, false));
        assertEquals(IGNORE, target(2, false, false));
        assertEquals(IGNORE, target(3, true, false, true));
        assertEquals(IGNORE, target(Integer.MIN_VALUE, false, false, false));
        assertEquals(IGNORE, target(Integer.MAX_VALUE, false, false, false));
    }

    @Test public void emptyAndSingleFieldFormsAreIgnored() {
        assertEquals(IGNORE, target(0));
        assertEquals(IGNORE, target(0, false));
        assertEquals(IGNORE, target(0, true));
    }

    @Test public void requestingSubmitStillLeavesValidationToTheOriginalCredentialChecks() {
        String sample = "x".repeat(12);
        assertEquals(SUBMIT, target(1, false, false));
        assertEquals("securelogin.password_mismatch", CredentialInput.error(sample, sample + " ", "", false, false));
        assertEquals(SUBMIT, target(2, false, false, false));
        assertEquals("securelogin.invite_invalid", CredentialInput.error(sample, sample, "x", false, true));
        assertNull(CredentialInput.error(sample, sample, "_-".repeat(16), false, true));
        assertEquals(IGNORE, target(0, false));
        assertNull(CredentialInput.error(sample, "", "", true, false));
    }
}
