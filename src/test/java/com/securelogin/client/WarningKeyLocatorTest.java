package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.KeyModifier;
import org.junit.Test;

import static com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM;
import static com.mojang.blaze3d.platform.InputConstants.Type.SCANCODE;
import static com.securelogin.client.WarningKeyLocator.*;
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static net.minecraftforge.client.settings.KeyModifier.*;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class WarningKeyLocatorTest {
    @Test public void frameClearsTheLongestTranslatedLabelOrClipsItsLeftStroke() {
        assertEquals(78, WarningKeyLocator.frameLeft(138, 137));
        assertEquals(3, WarningKeyLocator.frameLeft(58, 137));
        assertEquals(20, WarningKeyLocator.frameLeft(138, 202));
        assertEquals(-1, WarningKeyLocator.frameLeft(58, 202));
        for (int rowLeft = 58; rowLeft <= 650; rowLeft++) {
            for (int width = 1; width <= 1024; width++) {
                int border = WarningKeyLocator.frameLeft(rowLeft, width);
                assertTrue(border == -1 || (border >= 0 && border <= rowLeft + 90 - width - 6));
            }
        }
    }

    @Test public void rowTopIncludesListPaddingAndFloorsFractionalScroll() {
        assertEquals(38, rowTop(0, 34, 0));
        assertEquals(58, rowTop(1, 34, 0.99));
        assertEquals(57, rowTop(1, 34, 1));
        assertEquals(112, rowTop(8, 34, 86.75));
        assertEquals(-2, rowTop(0, 34, 40.25));
    }

    @Test public void centersTheTwentyPixelRowInEvenAndOddViewports() {
        assertEquals(86, scrollFor(8, 34, 208, 330));
        assertEquals(86, scrollFor(8, 34, 209, 329));
        assertEquals(85, scrollFor(8, 34, 210, 328));
        assertEquals(86, scrollFor(8, 55, 229, 330));
    }

    @Test public void clampsAtBothEndsAndLeavesShortListsUnscrolled() {
        assertEquals(0, scrollFor(0, 34, 208, 330));
        assertEquals(0, scrollFor(3, 34, 208, 330));
        assertEquals(6, scrollFor(4, 34, 208, 330));
        assertEquals(326, scrollFor(20, 34, 208, 330));
        assertEquals(330, scrollFor(21, 34, 208, 330));
        assertEquals(330, scrollFor(24, 34, 208, 330));
        assertEquals(0, scrollFor(7, 34, 208, 0));
    }

    @Test public void allRowsStayVisibleAndCenterWheneverTheScrollRangeAllows() {
        for (int top : new int[] {20, 34, 55}) {
            for (int height : new int[] {240, 241, 360, 540, 720, 1080}) {
                int bottom = height - 32;
                int center = (top + bottom) / 2;
                for (int count : new int[] {1, 8, 9, 25, 120, 1000}) {
                    int maxScroll = Math.max(0, 4 + count * 20 - (bottom - top));
                    for (int index = 0; index < count; index++) {
                        int scroll = scrollFor(index, top, bottom, maxScroll);
                        assertTrue(scroll >= 0 && scroll <= maxScroll);
                        int row = rowTop(index, top, scroll);
                        assertTrue(row >= top && row + 20 <= bottom);
                        if (row + 9 < center) assertEquals(0, scroll);
                        if (row + 9 > center) assertEquals(maxScroll, scroll);
                    }
                }
            }
        }
    }

    private static final class Action extends KeyMapping {
        private KeyModifier modifier;

        Action(String name) {
            super("key.test.locator." + name, UNIVERSAL, KEYSYM, GLFW_KEY_F6, KeyMapping.CATEGORY_MISC);
        }

        @Override public KeyModifier getKeyModifier() { return modifier == null ? NONE : modifier; }
    }

    private final KeyMapping selector = new KeyMapping("key.test.locator.selector", GUI, KEYSYM,
            GLFW_KEY_F6, KeyMapping.CATEGORY_MISC);
    private final Action first = new Action("first");
    private final Action second = new Action("second");

    private WarningKeyConflict snapshot(KeyMapping... actions) {
        return WarningKeyConflict.find(selector, first.getKey(), first.getKeyModifier(), actions, null, null);
    }

    private static void expectStale(WarningKeyConflict displayed, WarningKeyConflict live) {
        assertFalse(canLocate(displayed, live, GLFW_MOUSE_BUTTON_LEFT, false));
        assertFalse(highlighted(displayed, live, false, 0L));
        assertFalse(highlighted(displayed, live, false, 2999L));
    }

    @Test public void onlyLeftClickOutsideKeyRecordingCanLocate() {
        var displayed = snapshot(first);
        var live = snapshot(first);
        assertNotNull(displayed);
        for (int button = GLFW_MOUSE_BUTTON_1; button <= GLFW_MOUSE_BUTTON_LAST; button++) {
            assertEquals(button == GLFW_MOUSE_BUTTON_LEFT, canLocate(displayed, live, button, false));
            assertFalse(canLocate(displayed, live, button, true));
        }
        assertFalse(highlighted(displayed, live, true, 0L));
        assertFalse(highlighted(displayed, live, true, 1500L));
    }

    @Test public void highlightHasAnInclusiveStartAndExclusiveThreeSecondEnd() {
        var displayed = snapshot(first);
        var live = snapshot(first);
        for (long time : new long[] {0, 1, 1500, 2999}) {
            assertTrue(highlighted(displayed, live, false, time));
        }
        for (long time : new long[] {Long.MIN_VALUE, -1, 3000, 3001, Long.MAX_VALUE}) {
            assertFalse(highlighted(displayed, live, false, time));
        }
    }

    @Test public void missingOrUnboundConflictNeverLocatesOrHighlights() {
        var displayed = snapshot(first);
        assertNotNull(displayed);
        expectStale(null, null);
        expectStale(null, displayed);
        expectStale(displayed, snapshot());
        first.setKey(InputConstants.UNKNOWN);
        assertNull(snapshot(first));
        expectStale(displayed, snapshot(first));
    }

    @Test public void addingOrRemovingSecondaryActionsDoesNotInvalidateTheTarget() {
        var one = snapshot(first);
        var two = snapshot(first, second);
        assertEquals(0, one.others());
        assertEquals(1, two.others());
        assertTrue(canLocate(one, two, GLFW_MOUSE_BUTTON_LEFT, false));
        assertTrue(canLocate(two, one, GLFW_MOUSE_BUTTON_LEFT, false));
        assertTrue(highlighted(one, two, false, 2999L));
        assertTrue(highlighted(two, one, false, 0L));
    }

    @Test public void reorderedOrReplacedFirstActionCannotReceiveAStaleClick() {
        var displayed = snapshot(first, second);
        expectStale(displayed, snapshot(second, first));
        var replacement = new Action("first");
        assertEquals(first.getName(), replacement.getName());
        expectStale(displayed, snapshot(replacement, second));
    }

    @Test public void changingKeyOrKeyTypeOnTheSameActionInvalidatesItsSnapshot() {
        var displayed = snapshot(first);
        first.setKey(KEYSYM.getOrCreate(GLFW_KEY_F8));
        var changed = snapshot(first);
        assertSame(displayed.first(), changed.first());
        expectStale(displayed, changed);
        first.setKey(SCANCODE.getOrCreate(GLFW_KEY_F6));
        var scanCode = snapshot(first);
        assertEquals(displayed.key().getValue(), scanCode.key().getValue());
        expectStale(displayed, scanCode);
    }

    @Test public void modifierMustMatchEvenWhenActionAndKeyStayTheSame() {
        var plain = snapshot(first);
        first.modifier = SHIFT;
        var shifted = snapshot(first);
        expectStale(plain, shifted);
        assertTrue(canLocate(shifted, snapshot(first), GLFW_MOUSE_BUTTON_LEFT, false));
        assertTrue(highlighted(shifted, snapshot(first), false, 1500L));
        first.modifier = CONTROL;
        expectStale(shifted, snapshot(first));
    }
}
