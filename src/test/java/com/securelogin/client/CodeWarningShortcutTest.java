package com.securelogin.client;

import java.util.Set;
import org.junit.Test;

import static com.securelogin.client.CodeFormatWarning.summarize;
import static com.securelogin.client.CodeWarningSelection.resolve;
import static com.securelogin.client.CodeWarningShortcut.*;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class CodeWarningShortcutTest {
    private static final Set<Integer> ALLOWED = Set.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6,
            GLFW_KEY_F7, GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);
    private static final int MODIFIERS = GLFW_MOD_SHIFT | GLFW_MOD_CONTROL | GLFW_MOD_ALT | GLFW_MOD_SUPER;
    private static final int ALL_FLAGS = MODIFIERS | GLFW_MOD_CAPS_LOCK | GLFW_MOD_NUM_LOCK;
    private static final int[] LOCK_STATES = {
            0, GLFW_MOD_CAPS_LOCK, GLFW_MOD_NUM_LOCK, GLFW_MOD_CAPS_LOCK | GLFW_MOD_NUM_LOCK
    };

    @Test public void plainF6WorksRegardlessOfLockState() {
        assertEquals(GLFW_KEY_F6, DEFAULT_KEY);
        for (int locks : LOCK_STATES) assertTrue(matches(DEFAULT_KEY, GLFW_KEY_F6, locks));
    }

    @Test public void anyCombinationOfShortcutModifiersDisablesF6EvenWithLocks() {
        for (int mask = 1; mask <= MODIFIERS; mask++) {
            for (int locks : LOCK_STATES) {
                assertFalse("modifiers " + (mask | locks), matches(DEFAULT_KEY, GLFW_KEY_F6, mask | locks));
            }
        }
    }

    @Test public void enterAndTabRemainAvailableForSubmissionAndNavigation() {
        for (int enter : new int[] {GLFW_KEY_ENTER, GLFW_KEY_KP_ENTER}) {
            assertTrue(PasswordFormEnter.isEnter(enter));
            assertFalse(matches(enter, enter, 0));
        }
        for (int bound : ALLOWED) {
            assertFalse(PasswordFormEnter.isEnter(bound));
            assertFalse(matches(bound, GLFW_KEY_ENTER, 0));
            assertFalse(matches(bound, GLFW_KEY_KP_ENTER, 0));
            assertFalse(matches(bound, GLFW_KEY_TAB, 0));
            assertFalse(matches(bound, GLFW_KEY_TAB, GLFW_MOD_SHIFT));
        }
    }

    @Test public void onlyTheEightPermittedFunctionKeysAreSupported() {
        for (int key = GLFW_KEY_UNKNOWN; key <= GLFW_KEY_LAST; key++) {
            assertEquals("key " + key, ALLOWED.contains(key), supported(key));
        }
    }

    @Test public void rebindingReplacesTheDefaultInsteadOfAddingAnAlias() {
        for (int bound : ALLOWED) {
            if (bound == DEFAULT_KEY) continue;
            for (int locks : LOCK_STATES) {
                assertTrue(matches(bound, bound, locks));
                assertFalse(matches(bound, DEFAULT_KEY, locks));
            }
        }
    }

    @Test public void switchingBackToDefaultStopsMatchingThePreviousBinding() {
        assertTrue(matches(GLFW_KEY_F12, GLFW_KEY_F12, 0));
        assertFalse(matches(DEFAULT_KEY, GLFW_KEY_F12, 0));
        assertTrue(matches(DEFAULT_KEY, GLFW_KEY_F6, 0));
    }

    @Test public void unboundShortcutCannotFallBackToF6OrMatchAnUnknownKey() {
        assertFalse(matches(GLFW_KEY_UNKNOWN, GLFW_KEY_UNKNOWN, 0));
        for (int key : ALLOWED) assertFalse(matches(GLFW_KEY_UNKNOWN, key, 0));
    }

    @Test public void unsupportedBindingsLeaveReservedGameAndEditingKeysAlone() {
        for (int key : new int[] {GLFW_KEY_ESCAPE, GLFW_KEY_F1, GLFW_KEY_F2, GLFW_KEY_F3, GLFW_KEY_F11,
                GLFW_KEY_F13, GLFW_KEY_K, GLFW_KEY_SPACE, GLFW_KEY_TAB, GLFW_KEY_BACKSPACE, GLFW_KEY_DELETE,
                GLFW_KEY_HOME, GLFW_KEY_END, GLFW_KEY_LEFT, GLFW_KEY_RIGHT, GLFW_KEY_0, GLFW_KEY_KP_0,
                GLFW_KEY_A, GLFW_KEY_C, GLFW_KEY_V, GLFW_KEY_X, GLFW_KEY_LAST + 1, Integer.MAX_VALUE, Integer.MIN_VALUE}) {
            assertFalse(supported(key));
            assertFalse(matches(key, key, 0));
            assertFalse(matches(key, key, GLFW_MOD_CONTROL));
            assertFalse(matches(key, DEFAULT_KEY, 0));
        }
    }

    @Test public void everyBindingAndPressedKeyRespectAllGlfwModifierCombinations() {
        for (int bound = GLFW_KEY_UNKNOWN; bound <= GLFW_KEY_LAST; bound++) {
            boolean allowed = ALLOWED.contains(bound);
            for (int key = GLFW_KEY_UNKNOWN; key <= GLFW_KEY_LAST; key++) {
                for (int mask = 0; mask <= ALL_FLAGS; mask++) {
                    boolean expected = allowed && key == bound && (mask & MODIFIERS) == 0;
                    if (matches(bound, key, mask) != expected) {
                        fail("binding " + bound + ", key " + key + ", modifiers " + mask + ", expected " + expected);
                    }
                }
            }
        }
    }

    private static String editCurrentWarning(String value, int remaining, String target, String replacement) {
        var summary = summarize("six", value);
        assertNotNull(summary);
        assertEquals(remaining, summary.remaining());
        var selection = resolve("six", value, summary.first());
        assertNotNull(selection);
        assertEquals(target, value.substring(selection.start(), selection.end()));
        return value.substring(0, selection.start()) + replacement + value.substring(selection.end());
    }

    @Test public void successiveEditsRetargetTheNextProblemUntilTheCodeIsClean() {
        String selector = Character.toString(0xe0100);
        String value = "1\uff12" + selector + "3456 ";
        value = editCurrentWarning(value, 2, " ", "");
        value = editCurrentWarning(value, 1, selector, "");
        value = editCurrentWarning(value, 0, "\uff12", "2");
        assertEquals("123456", value);
        assertNull(summarize("six", value));
    }

    @Test public void inviteWarningDoesNotCarryOverToPasswordOrCorrectedInvite() {
        String clean = "aZ09".repeat(8);
        String pasted = clean + "\u200b";
        var target = summarize("invite", pasted).first();
        assertNotNull(resolve("invite", pasted, target));
        assertNull(resolve("password", pasted, target));
        assertNull(resolve("confirm_password", pasted, target));
        assertNull(resolve("invite", clean, target));
    }
}
