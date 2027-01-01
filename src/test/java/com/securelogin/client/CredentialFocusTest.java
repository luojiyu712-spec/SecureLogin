package com.securelogin.client;

import org.junit.Test;

import static com.securelogin.client.CredentialFocus.target;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class CredentialFocusTest {
    private static final String SAMPLE = "x".repeat(12);
    private final Object password = new Object();
    private final Object confirmation = new Object();
    private final Object token = new Object();

    @Test public void existingAccountFocusesOnlyTheInvalidPassword() {
        String error = CredentialInput.error("x".repeat(11), "", "", true, false);
        assertSame(password, target(error, password, null, null));
        assertNull(target(CredentialInput.error(SAMPLE, "", "", true, false), password, null, null));
    }

    @Test public void registrationFollowsTheOriginalOrderOfValidationErrors() {
        String shortValue = "x".repeat(11);
        String error = CredentialInput.error(shortValue, SAMPLE, "", false, true);
        assertSame(password, target(error, password, confirmation, token));
        error = CredentialInput.error(SAMPLE, shortValue, "", false, true);
        assertSame(confirmation, target(error, password, confirmation, token));
        error = CredentialInput.error(SAMPLE, SAMPLE, "", false, true);
        assertSame(token, target(error, password, confirmation, token));
    }

    @Test public void confirmationFocusRespectsExactWhitespaceAndUnicodeComparison() {
        String first = " " + SAMPLE + "\u00e9";
        String missingSpace = CredentialInput.error(first, first.strip(), "", false, false);
        String decomposed = CredentialInput.error(first, " " + SAMPLE + "e\u0301", "", false, false);
        assertSame(confirmation, target(missingSpace, password, confirmation, null));
        assertSame(confirmation, target(decomposed, password, confirmation, null));
    }

    @Test public void invalidInvitesFocusTheTokenEvenWhenProvidingOneWasOptional() {
        for (boolean required : new boolean[]{false, true}) {
            String error = CredentialInput.error(SAMPLE, SAMPLE, "x".repeat(31), false, required);
            assertSame(token, target(error, password, confirmation, token));
        }
    }

    @Test public void migrationBindingErrorUsesTheBindingField() {
        assertFalse(CredentialInput.validToken("x".repeat(31) + " "));
        assertSame(token, target("securelogin.binding_invalid", password, null, token));
    }

    @Test public void currentPasswordAndResetPasswordUseTheFieldThatWasValidated() {
        Object newPassword = new Object();
        String tooLong = Character.toString(0x1f332).repeat(129);
        String currentError = CredentialInput.error(tooLong, "", "", true, false);
        String resetError = CredentialInput.error(tooLong, tooLong, "", false, false);
        assertSame(password, target(currentError, password, null, null));
        assertSame(newPassword, target(resetError, newPassword, confirmation, null));
    }

    @Test public void successfulValidationRequestsNoFocusChange() {
        String standard = CredentialInput.error(SAMPLE, SAMPLE, "", false, false);
        String invited = CredentialInput.error(SAMPLE, SAMPLE, "_-".repeat(16), false, true);
        assertNull(target(standard, password, confirmation, null));
        assertNull(target(invited, password, confirmation, token));
        assertNull(target(null, password, confirmation, token));
    }

    @Test public void absentFieldsNeverFallBackToAnUnrelatedInput() {
        assertNull(target("securelogin.password_length", null, confirmation, token));
        assertNull(target("securelogin.password_mismatch", password, null, token));
        assertNull(target("securelogin.invite_missing", password, confirmation, null));
        assertNull(target("securelogin.invite_invalid", password, confirmation, null));
        assertNull(target("securelogin.binding_invalid", null, null, null));
    }

    @Test public void unrelatedServerAndInputErrorsDoNotGuessAField() {
        for (String error : new String[]{"", "securelogin.denied", "securelogin.input_rejected",
                "securelogin.server.password_length", "securelogin.password_mismatch_extra"}) {
            assertNull(target(error, password, confirmation, token));
        }
    }
}
