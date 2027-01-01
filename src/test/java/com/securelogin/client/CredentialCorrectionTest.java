package com.securelogin.client;

import java.util.List;
import org.junit.Test;

import static com.securelogin.client.CredentialCorrection.resolves;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class CredentialCorrectionTest {
    private static final String LENGTH = "securelogin.password_length";
    private static final String REJECTED = "securelogin.input_rejected";
    private static final String RECOVERY = "securelogin.recovery_invalid";
    private static final String SIX = "securelogin.center.six";
    private static final String PASSWORD = "x".repeat(12);
    private static final String TOKEN = "_-".repeat(16);
    private static final String CODE = "_-".repeat(11);
    private static final String DIGITS = "7".repeat(6);

    @Test public void editsDismissOnlyTheLastReportedErrorAndOnlyOnce() {
        var events = new java.util.ArrayList<String>();
        var feedback = new CredentialCorrection(events::add);
        feedback.edited("password", PASSWORD);
        feedback.report(LENGTH, "current_password");
        feedback.report(LENGTH, "new_password");
        feedback.edited("current_password", PASSWORD);
        feedback.edited("new_password", "short");
        assertEquals(List.of(LENGTH, LENGTH), events);
        feedback.edited("new_password", PASSWORD);
        feedback.edited("new_password", PASSWORD + "x");
        assertEquals(java.util.Arrays.asList(LENGTH, LENGTH, null), events);
    }

    @Test public void editsAfterLeavingTheFormCannotEraseALaterNotice() {
        var displayed = new java.util.concurrent.atomic.AtomicReference<String>();
        var feedback = new CredentialCorrection(displayed::set);
        feedback.report(RECOVERY, "factor");
        feedback.clear();
        displayed.set("securelogin.center.denied");
        feedback.edited("factor", DIGITS);
        assertEquals("securelogin.center.denied", displayed.get());
    }

    @Test public void passwordLengthUsesTheOriginalUnicodeLimitsWithoutTrimming() {
        String symbol = Character.toString(0x1f332);
        for (String key : List.of("password", "current_password", "new_password")) {
            assertFalse(resolves(LENGTH, key, key, ""));
            assertFalse(resolves(LENGTH, key, key, symbol.repeat(11)));
            assertTrue(resolves(LENGTH, key, key, " " + symbol.repeat(10) + " "));
            assertTrue(resolves(LENGTH, key, key, symbol.repeat(128)));
            assertFalse(resolves(LENGTH, key, key, symbol.repeat(129)));
            assertFalse(resolves(LENGTH, key, key, PASSWORD + (char) 0xd800));
        }
    }

    @Test public void aValidEditToAnotherPasswordDoesNotClearTheLengthError() {
        assertFalse(resolves(LENGTH, "current_password", "new_password", PASSWORD));
        assertFalse(resolves(LENGTH, "new_password", "current_password", PASSWORD));
        assertFalse(resolves(LENGTH, "new_password", "confirm_password", PASSWORD));
        assertTrue(resolves(LENGTH, "current_password", "current_password", PASSWORD));
    }

    @Test public void missingAndInvalidInvitesBothNeedAnExactToken() {
        for (String error : List.of("securelogin.invite_missing", "securelogin.invite_invalid")) {
            assertFalse(resolves(error, "invite", "invite", ""));
            assertFalse(resolves(error, "invite", "invite", TOKEN.substring(1)));
            assertFalse(resolves(error, "invite", "invite", TOKEN + "x"));
            assertFalse(resolves(error, "invite", "invite", TOKEN.substring(1) + " "));
            assertFalse(resolves(error, "invite", "binding", TOKEN));
            assertTrue(resolves(error, "invite", "invite", TOKEN));
        }
    }

    @Test public void bindingNeedsItsOwnFieldAndAValidMigrationToken() {
        String error = "securelogin.binding_invalid";
        assertFalse(resolves(error, "binding", "invite", TOKEN));
        assertFalse(resolves(error, "binding", "binding", CODE));
        assertFalse(resolves(error, "binding", "binding", TOKEN.substring(1) + "="));
        assertTrue(resolves(error, "binding", "binding", TOKEN));
    }

    @Test public void recoveryAcceptsEitherAnExactRecoveryCodeOrSixAsciiDigits() {
        for (String value : List.of("", CODE.substring(1), CODE + "x", CODE.substring(1) + "=",
                DIGITS.substring(1), DIGITS + "1", "1".repeat(5) + "x", "７".repeat(6))) {
            assertFalse(resolves(RECOVERY, "factor", "factor", value));
        }
        assertTrue(resolves(RECOVERY, "factor", "factor", DIGITS));
        assertTrue(resolves(RECOVERY, "factor", "factor", CODE));
        assertFalse(resolves(RECOVERY, "factor", "six", DIGITS));
    }

    @Test public void authenticatorEnrollmentTakesOnlySixAsciiDigits() {
        for (String value : List.of("", CODE, DIGITS.substring(1), DIGITS + "0", "７".repeat(6), "123 45")) {
            assertFalse(resolves(SIX, "six", "six", value));
        }
        assertTrue(resolves(SIX, "six", "six", "0".repeat(6)));
        assertFalse(resolves(SIX, "six", "factor", DIGITS));
    }

    @Test public void mismatchHandsBackToLiveChecksOnEitherNewPasswordEditOnly() {
        String error = CredentialInput.error(PASSWORD, PASSWORD + " ", "", false, false);
        assertTrue(resolves(error, "confirm_password", "new_password", "x"));
        assertTrue(resolves(error, "confirm_password", "confirm_password", ""));
        assertFalse(resolves(error, "confirm_password", "current_password", PASSWORD));
        assertFalse(resolves(error, "confirm_password", "invite", TOKEN));
    }

    @Test public void rejectedPasswordOrConfirmationRequiresAnInRangeEditToThatField() {
        for (String key : List.of("password", "current_password", "new_password", "confirm_password")) {
            assertFalse(resolves(REJECTED, key, key, PASSWORD.substring(1)));
            assertFalse(resolves(REJECTED, key, key, "x".repeat(129)));
            assertFalse(resolves(REJECTED, key, key, PASSWORD + (char) 0xdc00));
            assertTrue(resolves(REJECTED, key, key, PASSWORD));
        }
        assertFalse(resolves(REJECTED, "confirm_password", "new_password", PASSWORD));
        assertFalse(resolves(REJECTED, "new_password", "confirm_password", PASSWORD));
    }

    @Test public void rejectedTokensAndFactorsUseTheirOwnFormatRules() {
        for (String key : List.of("invite", "binding")) {
            assertFalse(resolves(REJECTED, key, key, CODE));
            assertTrue(resolves(REJECTED, key, key, TOKEN));
        }
        assertFalse(resolves(REJECTED, "factor", "factor", TOKEN));
        assertTrue(resolves(REJECTED, "factor", "factor", CODE));
        assertTrue(resolves(REJECTED, "factor", "factor", DIGITS));
        assertFalse(resolves(REJECTED, "six", "six", CODE));
        assertTrue(resolves(REJECTED, "six", "six", DIGITS));
        assertFalse(resolves(REJECTED, "six", "factor", DIGITS));
    }

    @Test public void errorAndFieldMustAgreeEvenWhenTheEditedValueLooksValid() {
        assertFalse(resolves(LENGTH, "invite", "invite", TOKEN));
        assertFalse(resolves("securelogin.invite_invalid", "binding", "binding", TOKEN));
        assertFalse(resolves("securelogin.binding_invalid", "invite", "invite", TOKEN));
        assertFalse(resolves(RECOVERY, "six", "six", DIGITS));
        assertFalse(resolves(SIX, "factor", "factor", DIGITS));
        assertFalse(resolves(REJECTED, "unknown", "unknown", PASSWORD));
    }

    @Test public void unrecognizedOrMissingErrorsAreNeverDismissedByLocalEdits() {
        assertFalse(resolves(null, "password", "password", PASSWORD));
        for (String error : List.of("", "securelogin.denied", "securelogin.center.denied",
                "securelogin.server.password_length", "securelogin.password_length_extra")) {
            assertFalse(resolves(error, "password", "password", PASSWORD));
        }
    }
}
