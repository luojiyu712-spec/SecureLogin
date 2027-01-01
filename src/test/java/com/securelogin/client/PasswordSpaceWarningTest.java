package com.securelogin.client;

import java.util.List;
import org.junit.Test;

import static com.securelogin.client.PasswordSpaceWarning.shouldShow;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PasswordSpaceWarningTest {
    private static final List<String> FIELDS = List.of("new_password", "confirm_password");
    private static final String SAMPLE = "x".repeat(12);

    @Test public void emptyAndUnpaddedValuesNeedNoWarning() {
        for (String key : FIELDS) {
            assertFalse(shouldShow(key, ""));
            assertFalse(shouldShow(key, "x"));
            assertFalse(shouldShow(key, SAMPLE));
        }
    }

    @Test public void eitherEdgeAndSpaceOnlyInputTriggerBothFields() {
        for (String key : FIELDS) {
            assertTrue(shouldShow(key, " " + SAMPLE));
            assertTrue(shouldShow(key, SAMPLE + " "));
            assertTrue(shouldShow(key, "  " + SAMPLE + "  "));
            assertTrue(shouldShow(key, " "));
            assertTrue(shouldShow(key, " ".repeat(12)));
        }
    }

    @Test public void unicodeSeparatorsCountOnlyAtTheEdges() {
        for (int cp : new int[]{0x20, 0xa0, 0x1680, 0x2000, 0x2007, 0x2009, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000}) {
            String space = Character.toString(cp);
            for (String key : FIELDS) {
                assertTrue(shouldShow(key, space + SAMPLE));
                assertTrue(shouldShow(key, SAMPLE + space));
                assertFalse(shouldShow(key, SAMPLE + space + SAMPLE));
            }
        }
    }

    @Test public void controlsAndZeroWidthCharactersAreNotSpaceSeparators() {
        for (String other : List.of("\t", "\r", "\n", "\u200b", "\ufeff")) {
            for (String key : FIELDS) {
                assertFalse(shouldShow(key, other + SAMPLE));
                assertFalse(shouldShow(key, SAMPLE + other));
            }
        }
    }

    @Test public void loginAndUnrelatedFieldsIgnorePadding() {
        for (String key : List.of("password", "current_password", "factor", "six", "invite",
                "binding", "new_name", "unknown_password", "")) {
            assertFalse(key, shouldShow(key, " " + SAMPLE + "\u3000"));
        }
    }

    @Test public void paddingStillCountsTowardBothCodePointLimits() {
        String symbol = Character.toString(0x1f332);
        for (int length : new int[]{11, 12, 128, 129}) {
            String value = " " + symbol.repeat(length - 2) + "\u3000";
            assertTrue(shouldShow("new_password", value));
            String error = CredentialInput.error(value, value, "", false, false);
            if (length == 12 || length == 128) assertNull(error);
            else assertEquals("securelogin.password_length", error);
        }
    }

    @Test public void confirmationStillRequiresExactlyTheSameSeparators() {
        String value = "\u00a0" + SAMPLE + " ";
        assertTrue(shouldShow("confirm_password", value));
        assertNull(CredentialInput.error(value, value, "", false, false));
        for (String different : List.of(SAMPLE, SAMPLE + " ", "\u00a0" + SAMPLE, " " + SAMPLE + " ")) {
            assertEquals("securelogin.password_mismatch", CredentialInput.error(value, different, "", false, false));
        }
    }

    @Test public void existingAccountCanStillSubmitAValueThatNeedsItsPaddingToReachMinimumLength() {
        String value = " " + "x".repeat(10) + " ";
        assertFalse(shouldShow("password", value));
        assertNull(CredentialInput.error(value, "", "", true, false));
        assertEquals("securelogin.password_length", CredentialInput.error(value.strip(), "", "", true, false));
    }
}
