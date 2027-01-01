package com.securelogin.client;

import java.util.List;
import org.junit.Test;

import static com.securelogin.client.CodeFormatWarning.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CodeWarningSummaryTest {
    private static final List<String> FIELDS = List.of("six", "factor", "invite", "binding");

    private static void expect(String value, CodeFormatWarning reason, int position, int remaining) {
        Match first = new Match(reason, position);
        for (String key : FIELDS) {
            Summary summary = summarize(key, value);
            assertEquals(key, new Summary(first, remaining), summary);
            assertEquals(key, locate(key, value), summary.first());
            assertEquals(key, detect(key, value), summary.first().warning());
        }
    }

    @Test public void absentAndCleanInputsHaveNoSummary() {
        assertNull(summarize(null, " \u200b"));
        for (String key : FIELDS) {
            assertNull(summarize(key, null));
            for (String value : List.of("", "123456", "_-".repeat(11), "aZ09".repeat(8),
                    "a\u0301", Character.toString(0x1f600), "x".repeat(1024))) {
                assertNull(summarize(key, value));
            }
        }
    }

    @Test public void passwordsAndUnrelatedFieldsAreExcludedEvenWithAllWarnings() {
        for (String key : List.of("password", "current_password", "new_password", "confirm_password",
                "new_name", "other_factor", "SIX", "")) {
            assertNull(summarize(key, " \uff11x \u200b\u2028"));
        }
    }

    @Test public void oneProblemLeavesNoOtherProblems() {
        expect("\u2028", LINE_BREAK, 1, 0);
        expect(" ", EDGE_SPACE, 1, 0);
        expect("a\u3000b", INNER_SPACE, 2, 0);
        expect("a\u200b", INVISIBLE, 2, 0);
        expect("12\uff13", FULLWIDTH_DIGIT, 3, 0);
    }

    @Test public void repeatedProblemsCountEveryOccurrenceAndKeepTheEarliest() {
        expect("1\uff12\uff13x\uff14", FULLWIDTH_DIGIT, 2, 2);
        expect("1\ufeff\u200b2\u2060", INVISIBLE, 2, 2);
        expect("x \u00a0 y", INNER_SPACE, 2, 2);
    }

    @Test public void edgeAndInteriorSpacesCountOnceEach() {
        expect(" \u3000 ", EDGE_SPACE, 1, 2);
        expect("\u00a0x y ", EDGE_SPACE, 1, 2);
        expect("x \u2007y\u3000", EDGE_SPACE, 5, 2);
    }

    @Test public void changingPriorityDuringScanDoesNotDiscardEarlierOccurrences() {
        expect("\uff11\u200b x\u00a0", EDGE_SPACE, 5, 3);
        expect("\uff11\u200b x\u2028\u00a0", LINE_BREAK, 5, 4);
        expect("\u2028x \u200b\uff11\u00a0", LINE_BREAK, 1, 4);
    }

    @Test public void unicodeLineSeparatorsDoNotAlsoCountAsSpaces() {
        expect("\u2028\u0085\u2029", LINE_BREAK, 1, 2);
        expect("x\u2029y\u2028 \u0085z", LINE_BREAK, 2, 3);
    }

    @Test public void supplementaryCharactersCountAsOneCodePointForPositionAndTotal() {
        String visible = Character.toString(0x1f600);
        String selector = Character.toString(0xe0100);
        String tag = Character.toString(0xe0061);
        expect(visible + selector + visible + tag, INVISIBLE, 2, 1);
        expect(visible + selector + visible + tag + " ", EDGE_SPACE, 5, 2);
        expect(selector + tag + "\u2028" + selector, LINE_BREAK, 3, 3);
    }

    @Test public void correctingTheReportedProblemAdvancesToTheNextPriority() {
        expect("1\uff12\u200b x\u2028 ", LINE_BREAK, 6, 4);
        expect("1\uff12\u200b x ", EDGE_SPACE, 6, 3);
        expect("1\uff12\u200b x", INNER_SPACE, 4, 2);
        expect("1\uff12\u200bx", INVISIBLE, 3, 1);
        expect("1\uff12x", FULLWIDTH_DIGIT, 2, 0);
        for (String key : FIELDS) assertNull(summarize(key, "12x"));
    }

    @Test public void removingOneEdgeSpaceReclassifiesTheAdjacentSpace() {
        expect("x \u3000", EDGE_SPACE, 3, 1);
        expect("x ", EDGE_SPACE, 2, 0);
    }

    @Test public void longValuesKeepExactCountsAndPositionsBeyondCredentialLengths() {
        expect("\uff11".repeat(1024), FULLWIDTH_DIGIT, 1, 1023);
        expect("\u200b".repeat(1023) + "\u2029", LINE_BREAK, 1024, 1023);
        expect("x".repeat(1000) + Character.toString(0xe0100).repeat(12), INVISIBLE, 1001, 11);
    }

    @Test public void summaryStoresOnlyTheFirstMatchAndAnIntegerCount() {
        var components = Summary.class.getRecordComponents();
        assertEquals(2, components.length);
        assertEquals(Match.class, components[0].getType());
        assertEquals(int.class, components[1].getType());
        assertEquals(summarize("invite", "x\u200b\uff11"), summarize("six", "1\ufeff\u2060abc"));
    }

    @Test public void rejectedPasteOnlyReportsLineBreaksOnCodeFields() {
        for (String field : FIELDS) {
            assertFalse(rejectedLineBreak(field, "\t\u200b １"));
            for (String line : List.of("\r", "\n", "\r\n", "\u0085", "\u2028", "\u2029")) {
                assertTrue(rejectedLineBreak(field, "x".repeat(1024) + line + "\u200b １"));
                assertFalse(rejectedLineBreak("password", line));
            }
        }
    }
}
