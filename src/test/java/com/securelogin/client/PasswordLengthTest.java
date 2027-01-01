package com.securelogin.client;

import org.junit.Test;

import static com.securelogin.client.PasswordLength.State.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class PasswordLengthTest {
    private static final String EMOJI = Character.toString(0x1f332);
    private static final String HIGH = String.valueOf((char) 0xd83c);
    private static final String LOW = String.valueOf((char) 0xdf32);

    private static void expect(String value, int expectedCount, PasswordLength.State expectedState) {
        PasswordLength measured = PasswordLength.measure(value);
        assertEquals(expectedCount, measured.count());
        assertEquals(expectedState, measured.state());
        String error = expectedState == IN_RANGE ? null : "securelogin.password_length";
        assertEquals(error, CredentialInput.error(value, value, "", false, false));
        assertEquals(error, CredentialInput.error(value, "", "", true, false));
    }

    @Test public void emptyThroughElevenCodePointsAreTooShort() {
        for (int i = 0; i < 12; i++) expect("x".repeat(i), i, TOO_SHORT);
    }

    @Test public void bothLimitsAreInclusiveAndExcessIsCountedWithoutTruncation() {
        expect("x".repeat(12), 12, IN_RANGE);
        expect("x".repeat(127), 127, IN_RANGE);
        expect("x".repeat(128), 128, IN_RANGE);
        expect("x".repeat(129), 129, TOO_LONG);
        expect("x".repeat(1024), 1024, TOO_LONG);
    }

    @Test public void supplementaryCharactersCountOnceAtBothBoundaries() {
        expect(EMOJI.repeat(11), 11, TOO_SHORT);
        expect(EMOJI.repeat(12), 12, IN_RANGE);
        expect(EMOJI.repeat(128), 128, IN_RANGE);
        expect(EMOJI.repeat(129), 129, TOO_LONG);
    }

    @Test public void mixedChineseEmojiAndCombiningMarksCountByCodePoint() {
        String unit = "树" + EMOJI + "e\u0301";
        expect(unit.repeat(3), 12, IN_RANGE);
        expect(unit.repeat(32), 128, IN_RANGE);
        expect(unit.repeat(32) + "雪", 129, TOO_LONG);
        expect(("树" + EMOJI + "\u00e9").repeat(3), 9, TOO_SHORT);
    }

    @Test public void spacesAtEitherEndRemainPartOfTheLength() {
        expect(" " + "x".repeat(10) + "\u3000", 12, IN_RANGE);
        expect("\u00a0" + "x".repeat(127), 128, IN_RANGE);
        expect("x".repeat(128) + " ", 129, TOO_LONG);
    }

    @Test public void unpairedSurrogatesTakePriorityOverBothLengthErrors() {
        for (String invalid : new String[]{HIGH, LOW}) {
            expect(invalid, 1, INVALID);
            expect(invalid + "x".repeat(11), 12, INVALID);
            expect("x".repeat(6) + invalid + "x".repeat(6), 13, INVALID);
            expect("x".repeat(128) + invalid, 129, INVALID);
        }
    }

    @Test public void validPairsDoNotMaskAdjacentUnpairedSurrogates() {
        String body = "x".repeat(11);
        expect(body + HIGH + LOW, 12, IN_RANGE);
        expect(body + HIGH + EMOJI, 13, INVALID);
        expect(body + EMOJI + LOW, 13, INVALID);
        expect(body + LOW + HIGH, 13, INVALID);
    }

    @Test public void sameLengthDoesNotReplaceExactConfirmationOrChangeExistingLogin() {
        String first = " " + "x".repeat(11);
        String second = "x".repeat(11) + " ";
        expect(first, 12, IN_RANGE);
        expect(second, 12, IN_RANGE);
        assertEquals("securelogin.password_mismatch", CredentialInput.error(first, second, "", false, false));
        assertNull(CredentialInput.error(first, second, "", true, false));
    }
}
