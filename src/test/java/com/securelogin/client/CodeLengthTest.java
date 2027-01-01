package com.securelogin.client;

import java.lang.reflect.Modifier;
import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class CodeLengthTest {
    private static final List<String> FIELDS = List.of("six", "factor", "invite", "binding");

    private static void expect(String key, String value, int count, int target, boolean dual,
                               String label, boolean complete, boolean tooLong) {
        CodeLength length = CodeLength.measure(key, value);
        assertNotNull(length);
        assertEquals(count, length.count());
        assertEquals(target, length.target());
        assertEquals(dual, length.dual());
        assertEquals(label, length.label());
        assertEquals(complete, length.complete());
        assertEquals(tooLong, length.tooLong());
    }

    @Test public void absentFieldsAndEmptyValuesHaveNoCounter() {
        assertNull(CodeLength.measure(null, null));
        assertNull(CodeLength.measure(null, "x"));
        for (String key : FIELDS) {
            assertNull(CodeLength.measure(key, null));
            assertNull(CodeLength.measure(key, ""));
        }
    }

    @Test public void passwordsAndUnrelatedFieldsNeverExposeTheirLength() {
        for (String key : List.of("password", "current_password", "new_password", "confirm_password",
                "new_name", "other_factor", "unknown", "")) {
            assertNull(key, CodeLength.measure(key, "x".repeat(12)));
        }
    }

    @Test public void sixDigitFieldHasOnlyOneTarget() {
        expect("six", "7".repeat(5), 5, 6, false, "5/6", false, false);
        expect("six", "7".repeat(6), 6, 6, false, "6/6", true, false);
        expect("six", "7".repeat(7), 7, 6, false, "7/6", false, true);
    }

    @Test public void invitesAndBindingsShareTheThirtyTwoCharacterLimit() {
        for (String key : List.of("invite", "binding")) {
            expect(key, "x".repeat(31), 31, 32, false, "31/32", false, false);
            expect(key, "_-".repeat(16), 32, 32, false, "32/32", true, false);
            expect(key, "x".repeat(33), 33, 32, false, "33/32", false, true);
        }
    }

    @Test public void factorShowsBothLengthsThroughTheSixthCodePoint() {
        for (int i = 1; i <= 6; i++) {
            expect("factor", "x".repeat(i), i, 22, true, i + "/6 · " + i + "/22", i == 6, false);
        }
    }

    @Test public void factorSwitchesToOneTargetAndOnlyOverflowsAboveTwentyTwo() {
        expect("factor", "9".repeat(7), 7, 22, false, "7/22", false, false);
        expect("factor", "x".repeat(21), 21, 22, false, "21/22", false, false);
        expect("factor", "_-".repeat(11), 22, 22, false, "22/22", true, false);
        expect("factor", "x".repeat(23), 23, 22, false, "23/22", false, true);
    }

    @Test public void unicodeCountsCodePointsWithoutNormalizingOrFiltering() {
        String symbol = Character.toString(0x1f332);
        expect("factor", symbol.repeat(5), 5, 22, true, "5/6 · 5/22", false, false);
        expect("six", "e\u0301".repeat(3), 6, 6, false, "6/6", true, false);
        expect("six", " " + "树".repeat(4) + "\u3000", 6, 6, false, "6/6", true, false);
        expect("binding", symbol.repeat(32), 32, 32, false, "32/32", true, false);
    }

    @Test public void equalLengthsGiveIdenticalResultsRegardlessOfFormat() {
        for (String key : FIELDS) {
            for (int n : new int[]{1, 5, 6, 7, 22, 32, 33}) {
                CodeLength digits = CodeLength.measure(key, "0".repeat(n));
                assertEquals(digits, CodeLength.measure(key, "x".repeat(n)));
                assertEquals(digits, CodeLength.measure(key, " ".repeat(n)));
                assertEquals(digits, CodeLength.measure(key, "=".repeat(n)));
            }
        }
    }

    @Test public void overlongInputIsCountedInFullWithoutClamping() {
        expect("factor", "x".repeat(1024), 1024, 22, false, "1024/22", false, true);
        expect("invite", " ".repeat(1024), 1024, 32, false, "1024/32", false, true);
    }

    @Test public void measurementsRetainOnlyPrimitiveMetadataAndNeverEchoInput() {
        for (var field : CodeLength.class.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())) assertTrue(field.getType().isPrimitive());
        }
        String marker = "z".repeat(6);
        for (String key : FIELDS) {
            CodeLength length = CodeLength.measure(key, marker);
            assertFalse(length.label().contains(marker));
            assertFalse(length.toString().contains(marker));
        }
    }
}
