package com.securelogin.client;

import java.util.List;
import org.junit.Test;

import static com.securelogin.client.CodeFormatWarning.*;
import static com.securelogin.client.CodeWarningSelection.resolve;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class CodeWarningSelectionTest {
    private static final List<String> FIELDS = List.of("six", "factor", "invite", "binding");
    private static final String SUPPLEMENTARY = Character.toString(0x1f600);
    private static final String SELECTOR = Character.toString(0xe0100);

    private static void expectSelection(String prefix, String target, String suffix,
                                        CodeFormatWarning reason, int position) {
        String value = prefix + target + suffix;
        Match match = new Match(reason, position);
        for (String key : FIELDS) {
            CodeWarningSelection selection = resolve(key, value, match);
            assertEquals(key, new CodeWarningSelection(prefix.length(), prefix.length() + target.length()), selection);
            assertEquals(target, value.substring(selection.start(), selection.end()));
            assertEquals(1, value.codePointCount(selection.start(), selection.end()));
        }
    }

    @Test public void absentInputsAndCleanValuesHaveNoSelection() {
        Match warning = new Match(EDGE_SPACE, 1);
        assertNull(resolve(null, " x", warning));
        assertNull(resolve("six", null, warning));
        assertNull(resolve("six", "", warning));
        assertNull(resolve("six", " x", null));
        assertNull(resolve("six", "123456", warning));
        assertNull(resolve("six", " x", new Match(null, 1)));
    }

    @Test public void passwordsAndOtherFieldsNeverSelectCredentialWarnings() {
        String value = "a\u200bb";
        Match warning = locate("factor", value);
        for (String key : List.of("password", "current_password", "new_password", "confirm_password",
                "new_name", "other_factor", "SIX", "")) {
            assertNull(resolve(key, value, warning));
        }
    }

    @Test public void invalidPositionsAreIgnoredEvenIfWithinTheUtf16Length() {
        String value = SUPPLEMENTARY + SELECTOR;
        for (int position : new int[] {Integer.MIN_VALUE, -1, 0, 3, 4, 5, Integer.MAX_VALUE}) {
            assertNull(resolve("invite", value, new Match(INVISIBLE, position)));
        }
    }

    @Test public void singleUnitWarningsSelectExactlyOneUnitIncludingBothEnds() {
        expectSelection("", " ", "", EDGE_SPACE, 1);
        expectSelection("", "\u00a0", "123", EDGE_SPACE, 1);
        expectSelection("123", "\u3000", "", EDGE_SPACE, 4);
        expectSelection("12", "\u202f", "34", INNER_SPACE, 3);
        expectSelection("1", "\u200b", "23", INVISIBLE, 2);
        expectSelection("12345", "\uff16", "", FULLWIDTH_DIGIT, 6);
    }

    @Test public void acceptedUnicodeBreakTakesPriorityOverAllOtherWarnings() {
        for (String separator : List.of("\u0085", "\u2028", "\u2029")) {
            expectSelection(" \u200b \uff10", separator, "x\u2028", LINE_BREAK, 5);
        }
    }

    @Test public void supplementaryPrefixUsesUtf16OffsetsWithoutSplittingNeighbors() {
        expectSelection(SUPPLEMENTARY + "x" + SUPPLEMENTARY, "\u200b", SUPPLEMENTARY, INVISIBLE, 4);
        expectSelection("a\u0301" + SUPPLEMENTARY, "\uff11", "x", FULLWIDTH_DIGIT, 4);
        expectSelection(SUPPLEMENTARY.repeat(32), " ", "", EDGE_SPACE, 33);
    }

    @Test public void supplementaryTargetIncludesBothSurrogatesAndNothingElse() {
        expectSelection("", SELECTOR, "", INVISIBLE, 1);
        expectSelection(SUPPLEMENTARY, SELECTOR, SUPPLEMENTARY, INVISIBLE, 2);
        expectSelection("12" + SUPPLEMENTARY, Character.toString(0xe0061), "", INVISIBLE, 4);
    }

    @Test public void earlierLowerPriorityWarningCannotBeSelected() {
        String value = "\uff11" + SELECTOR + " x\u3000";
        expectSelection("\uff11" + SELECTOR + " x", "\u3000", "", EDGE_SPACE, 5);
        assertNull(resolve("factor", value, new Match(FULLWIDTH_DIGIT, 1)));
        assertNull(resolve("factor", value, new Match(INVISIBLE, 2)));
        assertNull(resolve("factor", value, new Match(INNER_SPACE, 3)));
    }

    @Test public void repeatedWarningsSelectOnlyTheFirstOccurrence() {
        expectSelection("1", SELECTOR, "\u200b2", INVISIBLE, 2);
        assertNull(resolve("six", "1" + SELECTOR + "\u200b2", new Match(INVISIBLE, 3)));
        expectSelection("", " ", "ab ", EDGE_SPACE, 1);
        assertNull(resolve("binding", " ab ", new Match(EDGE_SPACE, 4)));
    }

    @Test public void correctedMovedOrReplacedWarningIsStale() {
        Match old = locate("six", "1\u200b2345");
        assertNull(resolve("six", "123456", old));
        assertNull(resolve("six", "12\u200b345", old));
        assertNull(resolve("six", "1\uff122345", old));
        assertNull(resolve("six", "1\u200b234 ", old));
    }

    @Test public void sameMatchRecalculatesOffsetsForTheCurrentText() {
        Match old = locate("invite", "a\u200bb");
        assertEquals(new CodeWarningSelection(2, 4), resolve("invite", SUPPLEMENTARY + SELECTOR + "b", old));
    }

    @Test public void selectionStoresOnlyTwoIntegerOffsets() {
        var components = CodeWarningSelection.class.getRecordComponents();
        assertEquals(2, components.length);
        assertEquals(int.class, components[0].getType());
        assertEquals(int.class, components[1].getType());
    }
}
