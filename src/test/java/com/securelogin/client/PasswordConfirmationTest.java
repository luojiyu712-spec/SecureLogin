package com.securelogin.client;

import org.junit.Test;

import static com.securelogin.client.PasswordConfirmation.shouldWarn;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PasswordConfirmationTest {
    private static final String SAMPLE = "x".repeat(12);

    @Test public void emptyFieldsAndExactMatchesStayQuietRegardlessOfFocus() {
        for (boolean focused : new boolean[]{false, true}) {
            assertFalse(shouldWarn("", "", focused));
            assertFalse(shouldWarn(SAMPLE, "", focused));
            assertFalse(shouldWarn("", SAMPLE, focused));
            assertFalse(shouldWarn(SAMPLE, SAMPLE, focused));
        }
    }

    @Test public void shorterConfirmationIsQuietWhileTypingEvenWhenThePrefixDiffers() {
        assertFalse(shouldWarn(SAMPLE, "x".repeat(11), true));
        assertFalse(shouldWarn(SAMPLE, "y".repeat(11), true));
        assertFalse(shouldWarn(SAMPLE, "y", true));
    }

    @Test public void leavingReturningAndCorrectingReevaluatesTheSameFields() {
        String partial = SAMPLE.substring(1);
        assertFalse(shouldWarn(SAMPLE, partial, true));
        assertTrue(shouldWarn(SAMPLE, partial, false));
        assertFalse(shouldWarn(SAMPLE, partial, true));
        assertTrue(shouldWarn(SAMPLE, partial + "y", true));
        assertFalse(shouldWarn(SAMPLE, SAMPLE, true));
        assertFalse(shouldWarn(SAMPLE, SAMPLE, false));
        assertTrue(shouldWarn(SAMPLE + "z", SAMPLE, false));
    }

    @Test public void differentCaseOrExtraCharactersWarnImmediately() {
        for (boolean focused : new boolean[]{false, true}) {
            assertTrue(shouldWarn(SAMPLE, "X" + SAMPLE.substring(1), focused));
            assertTrue(shouldWarn(SAMPLE, SAMPLE + "x", focused));
        }
    }

    @Test public void spacesAreNeitherTrimmedNorTreatedAsEmpty() {
        assertTrue(shouldWarn(SAMPLE, SAMPLE + " ", true));
        assertTrue(shouldWarn(" " + SAMPLE, "\u3000" + SAMPLE, true));
        assertTrue(shouldWarn(SAMPLE, " ", false));
        assertFalse(shouldWarn(" " + SAMPLE, " " + SAMPLE, false));
    }

    @Test public void canonicallyEquivalentSequencesAreComparedExactly() {
        String composed = SAMPLE + "\u00e9";
        String decomposed = SAMPLE + "e\u0301";
        assertTrue(shouldWarn(composed, decomposed, true));
        assertFalse(shouldWarn(decomposed, composed, true));
        assertTrue(shouldWarn(decomposed, composed, false));
        assertFalse(shouldWarn(decomposed, decomposed, false));
        assertEquals("securelogin.password_mismatch", CredentialInput.error(composed, decomposed, "", false, false));
    }

    @Test public void supplementaryCharactersCountOnceWhenDecidingWhetherTypingIsComplete() {
        String symbol = Character.toString(0x1f332);
        assertFalse(shouldWarn(SAMPLE, symbol.repeat(11), true));
        assertTrue(shouldWarn(SAMPLE, symbol.repeat(11), false));
        assertTrue(shouldWarn(symbol.repeat(12), SAMPLE, true));
        assertTrue(shouldWarn(symbol.repeat(12), SAMPLE + "x", true));
        assertFalse(shouldWarn(symbol.repeat(12), symbol.repeat(12), true));
    }

    @Test public void silentPartialInputDoesNotBypassSubmissionChecks() {
        String partial = SAMPLE.substring(1);
        assertFalse(shouldWarn(SAMPLE, partial, true));
        assertEquals("securelogin.password_mismatch", CredentialInput.error(SAMPLE, partial, "", false, false));
        assertEquals("securelogin.password_length", CredentialInput.error(partial, SAMPLE, "", false, false));
        assertNull(CredentialInput.error(SAMPLE, SAMPLE, "", false, false));
    }

    @Test public void existingAccountLoginStillRequiresOnlyTheOriginalPasswordField() {
        assertNull(CredentialInput.error(SAMPLE, "", "", true, false));
        assertNull(CredentialInput.error(SAMPLE, "y".repeat(12), "", true, false));
        assertEquals("securelogin.password_length", CredentialInput.error("x".repeat(11), "", "", true, false));
    }
}
