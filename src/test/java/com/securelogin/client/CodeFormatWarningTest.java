package com.securelogin.client;

import java.util.List;
import org.junit.Test;

import static com.securelogin.client.CodeFormatWarning.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class CodeFormatWarningTest {
    private static final List<String> FIELDS = List.of("six", "factor", "invite", "binding");
    private static final List<String> BREAKS = List.of("\r", "\n", "\r\n", "\u0085", "\u2028", "\u2029");
    private static final List<String> SPACES = List.of(" ", "\u00a0", "\u2007", "\u202f", "\u3000");

    private static void expectAcrossFields(CodeFormatWarning expected, String value) {
        for (String key : FIELDS) assertEquals(key, expected, detect(key, value));
    }

    private static void expectPosition(CodeFormatWarning warning, int position, String value) {
        for (String key : FIELDS) {
            assertEquals(key, new Match(warning, position), locate(key, value));
            assertEquals(key, warning, detect(key, value));
        }
    }

    @Test public void missingKeysAndEmptyValuesAreSilent() {
        assertNull(detect(null, null));
        assertNull(detect(null, "\n"));
        expectAcrossFields(null, null);
        expectAcrossFields(null, "");
    }

    @Test public void passwordsAndUnrelatedFieldsIgnoreAllWarningTypes() {
        for (String key : List.of("password", "current_password", "new_password", "confirm_password",
                "new_name", "other_factor", "SIX", "")) {
            assertNull(detect(key, "a\nb"));
            assertNull(detect(key, " x"));
            assertNull(detect(key, "a\u3000b"));
            assertNull(detect(key, "a\u200bb"));
            assertNull(detect(key, Character.toString(0xe0100)));
            assertNull(detect(key, "\uff10"));
        }
    }

    @Test public void allSupportedLineBreaksAreDetectedAtAnyPosition() {
        for (String separator : BREAKS) {
            expectAcrossFields(LINE_BREAK, separator);
            expectAcrossFields(LINE_BREAK, separator + "x");
            expectAcrossFields(LINE_BREAK, "x" + separator + "y");
            expectAcrossFields(LINE_BREAK, "x" + separator);
        }
    }

    @Test public void spaceSeparatorsAtEitherEdgeAndSpaceOnlyInputAreDetected() {
        for (String space : SPACES) {
            expectAcrossFields(EDGE_SPACE, space);
            expectAcrossFields(EDGE_SPACE, space + "x");
            expectAcrossFields(EDGE_SPACE, "x" + space);
            expectAcrossFields(EDGE_SPACE, space + "x" + space);
        }
    }

    @Test public void interiorSpacesAreDistinguishedFromEdgeSpaces() {
        for (String space : SPACES) {
            expectAcrossFields(INNER_SPACE, "x" + space + "y");
            expectAcrossFields(INNER_SPACE, "x" + space.repeat(2) + "y");
            expectAcrossFields(EDGE_SPACE, "x" + space + "y" + space);
        }
    }

    @Test public void controlCharactersHandledByExistingInputFilterHaveNoNewWarning() {
        for (String other : List.of("\t", "\f", "\u000b", "\u0000", "\u007f")) {
            expectAcrossFields(null, other + "x" + other);
            expectAcrossFields(null, "x" + other + "y");
        }
    }

    @Test public void formatControlsAreDetectedAtAnyPositionIncludingSupplementaryCharacters() {
        for (int cp : new int[] {0xad, 0x200b, 0x200c, 0x200d, 0x200e, 0x200f, 0x202e,
                0x2060, 0x2066, 0x2069, 0xfeff, 0x1d173, 0xe0061}) {
            String control = Character.toString(cp);
            expectAcrossFields(INVISIBLE, control);
            expectAcrossFields(INVISIBLE, control + "x");
            expectAcrossFields(INVISIBLE, "x" + control + "y");
            expectAcrossFields(INVISIBLE, "x" + control);
        }
    }

    @Test public void combiningGraphemeJoinerAndBlankFillersAreDetected() {
        for (int cp : new int[] {0x034f, 0x115f, 0x1160, 0x2800, 0x3164, 0xffa0}) {
            expectAcrossFields(INVISIBLE, "12" + Character.toString(cp) + "345");
        }
    }

    @Test public void allVariationSelectorsAreDetected() {
        for (int cp : new int[] {0x180b, 0x180c, 0x180d, 0x180f}) {
            expectAcrossFields(INVISIBLE, Character.toString(cp));
        }
        for (int cp = 0xfe00; cp <= 0xfe0f; cp++) {
            expectAcrossFields(INVISIBLE, "a" + Character.toString(cp));
        }
        for (int cp = 0xe0100; cp <= 0xe01ef; cp++) {
            expectAcrossFields(INVISIBLE, "a" + Character.toString(cp) + "b");
        }
    }

    @Test public void neighboringCodePointsAndOrdinaryCombiningMarksAreNotFlagged() {
        for (int cp : new int[] {0x0301, 0x034e, 0x0350, 0x115e, 0x1161, 0x180a, 0x1810,
                0x2801, 0x3163, 0x3165, 0xfdff, 0xfe10, 0xffa1, 0x1f600, 0xe00ff, 0xe01f0}) {
            expectAcrossFields(null, "x" + Character.toString(cp) + "y");
        }
    }

    @Test public void supplementaryCharactersDoNotHideOrMisplaceLaterWarnings() {
        String supplementary = Character.toString(0x1f600);
        expectAcrossFields(INNER_SPACE, supplementary + " " + supplementary);
        expectAcrossFields(EDGE_SPACE, supplementary + " ");
        expectAcrossFields(INVISIBLE, supplementary + "\u200b");
        expectAcrossFields(FULLWIDTH_DIGIT, supplementary + "\uff10");
    }

    @Test public void everyFullwidthDigitIsDetectedAtAnyPosition() {
        for (int cp = 0xff10; cp <= 0xff19; cp++) {
            String digit = Character.toString(cp);
            expectAcrossFields(FULLWIDTH_DIGIT, digit);
            expectAcrossFields(FULLWIDTH_DIGIT, digit + "x");
            expectAcrossFields(FULLWIDTH_DIGIT, "x" + digit + "y");
            expectAcrossFields(FULLWIDTH_DIGIT, "x" + digit);
        }
    }

    @Test public void adjacentFullwidthPunctuationAndOtherNumeralsAreNotFullwidthDigits() {
        for (String other : List.of("\uff0f", "\uff1a", "\uff21", "\u0660", "\u096f", Character.toString(0x1d7ce))) {
            expectAcrossFields(null, other);
        }
    }

    @Test public void lineBreakOutranksAllOtherWarningsRegardlessOfOrder() {
        for (String separator : BREAKS) {
            expectAcrossFields(LINE_BREAK, " \uff10 \u200b" + separator + "x");
            expectAcrossFields(LINE_BREAK, "x" + separator + "\u200b \uff19\u3000");
        }
    }

    @Test public void edgeSpaceOutranksInternalSpacesInvisibleCharactersAndFullwidthDigits() {
        expectAcrossFields(EDGE_SPACE, "\u00a0\uff10");
        expectAcrossFields(EDGE_SPACE, "\uff19x ");
        expectAcrossFields(EDGE_SPACE, "\u00a0x \u200b\uff10");
        expectAcrossFields(EDGE_SPACE, "\uff19\u200b x ");
    }

    @Test public void innerSpaceOutranksInvisibleCharactersAndFullwidthDigitsInEitherOrder() {
        expectAcrossFields(INNER_SPACE, "x \uff10");
        expectAcrossFields(INNER_SPACE, "x \u200b\uff10");
        expectAcrossFields(INNER_SPACE, "\uff19\u200b\u3000x");
    }

    @Test public void invisibleCharactersOutrankFullwidthDigitsInEitherOrder() {
        expectAcrossFields(INVISIBLE, "\uff19\u200b");
        expectAcrossFields(INVISIBLE, "\ufeff\uff10");
    }

    @Test public void ordinaryInputDoesNotTriggerFormatOrLengthValidation() {
        expectAcrossFields(null, "0".repeat(6));
        expectAcrossFields(null, "_-".repeat(11));
        expectAcrossFields(null, "aZ09".repeat(8));
        expectAcrossFields(null, "x");
        expectAcrossFields(null, "=".repeat(33));
    }

    @Test public void lineBreakLabelDistinguishesRejectedPasteFromAnAcceptedSeparator() {
        assertEquals("securelogin.code_line_rejected", LINE_BREAK.messageKey(true));
        assertEquals("securelogin.code_line_break", LINE_BREAK.messageKey(false));
        assertEquals("securelogin.code_edge_space", EDGE_SPACE.messageKey(false));
        assertEquals("securelogin.code_inner_space", INNER_SPACE.messageKey(false));
        assertEquals("securelogin.code_invisible", INVISIBLE.messageKey(false));
        assertEquals("securelogin.code_fullwidth_digit", FULLWIDTH_DIGIT.messageKey(false));
    }

    @Test public void noLocationForMissingCleanOrUnrelatedValues() {
        assertNull(locate(null, "\u200b"));
        for (String key : FIELDS) {
            assertNull(locate(key, null));
            assertNull(locate(key, ""));
            assertNull(locate(key, "123456"));
            assertNull(locate(key, "_-".repeat(11)));
            assertNull(locate(key, "aZ09".repeat(8)));
        }
        for (String key : List.of("password", "current_password", "new_password", "confirm_password",
                "new_name", "other_factor", "SIX", "")) {
            assertNull(locate(key, " \uff11x \u200b\n"));
        }
    }

    @Test public void firstBreakWinsEvenWhenOtherProblemsAppearEarlier() {
        for (String separator : BREAKS) {
            expectPosition(LINE_BREAK, 1, separator);
            expectPosition(LINE_BREAK, 5, " \uff11\u200b " + separator + "x\n");
        }
    }

    @Test public void leadingSpaceWinsOverTrailingSpaceAndInternalProblems() {
        for (String space : SPACES) {
            expectPosition(EDGE_SPACE, 1, space);
            expectPosition(EDGE_SPACE, 1, space + "\uff11\u200b x ");
        }
    }

    @Test public void trailingSpacePositionWinsOverEarlierInternalProblems() {
        for (String space : SPACES) {
            expectPosition(EDGE_SPACE, 5, "\uff11\u200b x" + space);
            expectPosition(EDGE_SPACE, 4, "ab " + space);
        }
    }

    @Test public void firstOccurrenceOfTheHighestPriorityInternalProblemWins() {
        expectPosition(INNER_SPACE, 3, "\uff10\u200b\u3000x y");
        expectPosition(INVISIBLE, 2, "\uff10\ufeff\u200b");
        expectPosition(FULLWIDTH_DIGIT, 3, "12\uff103\uff19");
    }

    @Test public void positionCountsUnicodeCodePointsIncludingCombiningMarks() {
        String prefix = Character.toString(0x1f600) + "a\u0301" + Character.toString(0x20000);
        expectPosition(LINE_BREAK, 5, prefix + "\u2028");
        expectPosition(EDGE_SPACE, 5, prefix + "\u00a0");
        expectPosition(INNER_SPACE, 5, prefix + " b");
        expectPosition(INVISIBLE, 5, prefix + Character.toString(0xe0100));
        expectPosition(FULLWIDTH_DIGIT, 5, prefix + "\uff11");
    }

    @Test public void supplementaryInvisibleCharactersCountOnceBeforeAHigherPriorityMatch() {
        String hidden = Character.toString(0xe0061) + Character.toString(0xe0100);
        expectPosition(INVISIBLE, 1, hidden);
        expectPosition(INNER_SPACE, 3, hidden + " x");
        expectPosition(EDGE_SPACE, 4, hidden + "x ");
        expectPosition(LINE_BREAK, 4, hidden + "\u3000\u2029");
    }

    @Test public void locationTracksCorrectionsEvenPastTargetLengths() {
        String prefix = "x".repeat(32);
        expectPosition(INNER_SPACE, 34, prefix + "\u200b \uff11");
        expectPosition(INVISIBLE, 33, prefix + "\u200b\uff11");
        expectPosition(FULLWIDTH_DIGIT, 33, prefix + "\uff11");
        assertNull(locate("invite", prefix));
    }

    @Test public void positionLabelsUseTheAppropriateTranslationKeys() {
        assertEquals("securelogin.code_at_space", locate("invite", " x").positionKey());
        assertEquals("securelogin.code_at_space", locate("binding", "x y").positionKey());
        assertEquals("securelogin.code_at_invisible", locate("factor", "a\u200b").positionKey());
        assertEquals("securelogin.code_at_line_break", locate("factor", "a\u2028").positionKey());
        assertEquals("securelogin.code_at_fullwidth_digit", locate("six", "1\uff10").positionKey());
    }

    @Test public void matchStoresOnlyTheReasonAndPosition() {
        var components = Match.class.getRecordComponents();
        assertEquals(2, components.length);
        assertEquals(CodeFormatWarning.class, components[0].getType());
        assertEquals(int.class, components[1].getType());
        assertEquals(locate("six", "1\u200b1234"), locate("factor", "X\ufeff"));
    }
}
