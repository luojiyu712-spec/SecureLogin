package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import org.junit.Test;

import static com.mojang.blaze3d.platform.InputConstants.Type.*;
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static net.minecraftforge.client.settings.KeyModifier.*;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class WarningKeyCycleTest {
    private static final List<Integer> KEYS = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7,
            GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);

    private static final class Binding extends KeyMapping {
        KeyModifier modifier;

        Binding(String name, IKeyConflictContext context, int key) {
            super("key.test.cycle." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
        }

        @Override public KeyModifier getKeyModifier() { return modifier == null ? NONE : modifier; }
    }

    private static class Context implements IKeyConflictContext {
        boolean active = true;
        boolean overlaps = true;
        @Override public boolean isActive() { return active; }
        @Override public boolean conflicts(IKeyConflictContext other) { return overlaps && other == GUI; }
    }

    private final Binding selector = new Binding("selector", GUI, GLFW_KEY_F6);
    private final Binding screenshot = new Binding("shot", UNIVERSAL, GLFW_KEY_F2);
    private final Binding fullscreen = new Binding("full", UNIVERSAL, GLFW_KEY_F11);
    private final Binding a = new Binding("a", UNIVERSAL, GLFW_KEY_F6);
    private final Binding b = new Binding("b", UNIVERSAL, GLFW_KEY_F6);
    private final Binding c = new Binding("c", UNIVERSAL, GLFW_KEY_F6);

    private WarningKeyCycle cycle(KeyMapping... mappings) {
        return WarningKeyCycle.find(selector, mappings, screenshot, fullscreen);
    }

    private void expect(WarningKeyCycle cycle, KeyMapping... ordered) {
        assertNotNull(cycle);
        assertEquals(ordered.length, cycle.size());
        for (int i = 0; i < ordered.length; i++) {
            var item = cycle.at(i);
            assertSame(ordered[i], item.first());
            assertEquals(ordered.length - 1, item.others());
            assertEquals(selector.getKey(), item.key());
            assertSame(NONE, item.modifier());
        }
    }

    @Test public void emptySelfOnlyAndUnrelatedListsHaveNoCycle() {
        assertNull(cycle());
        assertNull(cycle(null, selector, screenshot, fullscreen));
        a.setKey(KEYSYM.getOrCreate(GLFW_KEY_F8));
        b.setKey(InputConstants.UNKNOWN);
        c.setKey(SCANCODE.getOrCreate(GLFW_KEY_F6));
        assertNull(cycle(a, b, c));
    }

    @Test public void unsupportedSelectorsDoNotLocateEvenAnExactMatch() {
        for (var key : List.of(InputConstants.UNKNOWN, KEYSYM.getOrCreate(GLFW_KEY_F3),
                KEYSYM.getOrCreate(GLFW_KEY_F11), KEYSYM.getOrCreate(GLFW_KEY_ENTER),
                SCANCODE.getOrCreate(GLFW_KEY_F6), MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1))) {
            selector.setKey(key);
            a.setKey(key);
            assertNull(cycle(a));
        }
    }

    @Test public void modifiedSelectorsAndModifiedCandidatesAreExcluded() {
        for (var modifier : List.of(SHIFT, ALT, CONTROL)) {
            selector.modifier = a.modifier = modifier;
            assertNull(cycle(a, b));
            selector.modifier = NONE;
            expect(cycle(a, b), b);
        }
    }

    @Test public void singleActionAlwaysWrapsToItself() {
        var current = cycle(a);
        expect(current, a);
        assertEquals(0, current.nextIndex(-1));
        assertEquals(0, current.nextIndex(0));
        assertEquals(0, current.retainedIndex(cycle(a), 0));
    }

    @Test public void reservedActionsLeadTheCycleAndAppearOnlyOnce() {
        var outside = new Context();
        outside.active = outside.overlaps = false;
        screenshot.setKeyConflictContext(outside);
        fullscreen.setKeyConflictContext(outside);
        screenshot.setKey(selector.getKey());
        fullscreen.setKey(selector.getKey());
        var current = cycle(b, fullscreen, a, screenshot, selector, fullscreen, screenshot);
        expect(current, screenshot, fullscreen, b, a);
        expect(cycle(a), screenshot, fullscreen, a);
        expect(WarningKeyCycle.find(selector, new KeyMapping[] {a, screenshot}, screenshot, screenshot),
                screenshot, a);
        screenshot.modifier = ALT;
        expect(cycle(screenshot, a, b), fullscreen, a, b);
    }

    @Test public void repeatedObjectsAreDeduplicatedButSameNameObjectsRemainDistinct() {
        var alias = new Binding("a", UNIVERSAL, GLFW_KEY_F6);
        assertEquals(a.getName(), alias.getName());
        expect(cycle(a, b, a, alias, b, null, alias), a, b, alias);
    }

    @Test public void everySupportedKeyAndOwnerMaskAgreesWithTheExistingConflictSummary() {
        var owners = List.of(screenshot, fullscreen, a, b, c, new Binding("d", UNIVERSAL, GLFW_KEY_F6),
                new Binding("e", UNIVERSAL, GLFW_KEY_F6), new Binding("f", UNIVERSAL, GLFW_KEY_F6));
        var mappings = new KeyMapping[] {a, fullscreen, b, selector, c, owners.get(5), screenshot,
                owners.get(6), owners.get(7)};
        for (int key : KEYS) {
            selector.setKey(KEYSYM.getOrCreate(key));
            for (int mask = 0; mask < 256; mask++) {
                var expected = new ArrayList<KeyMapping>();
                for (int i = 0; i < owners.size(); i++) {
                    var owner = owners.get(i);
                    boolean included = (mask & (1 << i)) != 0;
                    owner.setKey(included ? selector.getKey() : InputConstants.UNKNOWN);
                    if (included) expected.add(owner);
                }
                var current = cycle(mappings);
                var summary = WarningKeyConflict.find(selector, selector.getKey(), NONE, mappings, screenshot, fullscreen);
                if (expected.isEmpty()) {
                    assertNull(current);
                    assertNull(summary);
                    continue;
                }
                expect(current, expected.toArray(KeyMapping[]::new));
                assertEquals(summary, current.at(0));
                int index = -1;
                for (int step = 0; step < 2 * expected.size() + 1; step++) {
                    index = current.nextIndex(index);
                    assertEquals(step % expected.size(), index);
                }
            }
        }
    }

    @Test public void retainingPositionRequiresAnExistingIndexInTheSameOrder() {
        var old = cycle(a, b, c);
        var current = cycle(selector, a, null, b, screenshot, c);
        assertFalse(current.sameOrder(null));
        assertTrue(current.sameOrder(old));
        assertEquals(-1, current.retainedIndex(null, 0));
        for (int index : new int[] {Integer.MIN_VALUE, -1, 3, 4, Integer.MAX_VALUE}) {
            assertEquals(-1, current.retainedIndex(old, index));
        }
        for (int index = 0; index < old.size(); index++) {
            assertEquals(index, current.retainedIndex(old, index));
        }
    }

    @Test public void changingAnyActionOrItsOrderResetsThePositionEvenIfFirstIsUnchanged() {
        var old = cycle(a, b, c);
        var sameName = new Binding("b", UNIVERSAL, GLFW_KEY_F6);
        for (var current : List.of(cycle(a, c, b), cycle(a, sameName, c), cycle(a, c), cycle(a, b, c, sameName))) {
            assertFalse(current.sameOrder(old));
            assertEquals(-1, current.retainedIndex(old, 0));
            assertEquals(0, current.nextIndex(current.retainedIndex(old, 1)));
        }
    }

    @Test public void rebindingSameActionsToANewKeyDoesNotRewriteTheOldSnapshot() {
        var mappings = new KeyMapping[] {a, b};
        var old = cycle(mappings);
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_F8));
        a.setKey(selector.getKey());
        b.setKey(selector.getKey());
        var current = cycle(mappings);
        expect(current, a, b);
        assertFalse(current.sameOrder(old));
        assertEquals(-1, current.retainedIndex(old, 1));
        mappings[0] = c;
        assertSame(a, old.at(0).first());
        assertSame(a, current.at(0).first());
        assertEquals(GLFW_KEY_F6, old.at(0).key().getValue());
    }

    @Test public void activityAndGuiOverlapChangesRefreshTheCycle() {
        var context = new Context();
        b.setKeyConflictContext(context);
        var old = cycle(a, b, c);
        context.active = false;
        var inactive = cycle(a, b, c);
        expect(inactive, a, c);
        assertEquals(-1, inactive.retainedIndex(old, 1));
        context.active = true;
        context.overlaps = false;
        assertTrue(cycle(a, b, c).sameOrder(inactive));
        context.overlaps = true;
        var restored = cycle(a, b, c);
        expect(restored, a, b, c);
        assertEquals(-1, restored.retainedIndex(inactive, 0));
    }

    @Test public void uncertainContextPreservesTheActionAndLaterMatches() {
        a.setKeyConflictContext(new Context() {
            @Override public boolean isActive() { throw new IllegalStateException("activity"); }
        });
        b.setKeyConflictContext(new Context() {
            @Override public boolean conflicts(IKeyConflictContext other) { throw new IllegalStateException("overlap"); }
        });
        expect(cycle(a, b, c), a, b, c);
        b.modifier = SHIFT;
        expect(cycle(a, b, c), a, c);
    }
}
