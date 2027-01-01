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

public class WarningKeyUndoTest {
    private static final List<Integer> KEYS = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7,
            GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);

    // Simulate edits without Forge's modifier setter querying the running Minecraft client.
    private static final class Binding extends KeyMapping {
        private KeyModifier modifier;

        Binding(String name, IKeyConflictContext context, int key) {
            super("key.test.undo." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
        }

        @Override public KeyModifier getKeyModifier() { return modifier == null ? NONE : modifier; }

        void bind(InputConstants.Key key, KeyModifier modifier) {
            setKey(key);
            this.modifier = modifier;
        }
    }

    private static class Context implements IKeyConflictContext {
        boolean active = true;
        boolean overlaps = true;

        @Override public boolean isActive() { return active; }
        @Override public boolean conflicts(IKeyConflictContext other) { return overlaps && other == GUI; }
    }

    private final WarningKeyUndo undo = new WarningKeyUndo();
    private final Binding selector = new Binding("selector", GUI, GLFW_KEY_F8);
    private final Binding screenshot = new Binding("shot", UNIVERSAL, GLFW_KEY_F2);
    private final Binding fullscreen = new Binding("full", UNIVERSAL, GLFW_KEY_F11);

    private WarningKeyRecommendation applyRecommendation() {
        var mappings = new KeyMapping[] {selector};
        var change = WarningKeyRecommendation.propose(selector, mappings, screenshot, fullscreen);
        assertNotNull(change);
        assertTrue(change.stillValid(selector, mappings, screenshot, fullscreen));
        selector.bind(KEYSYM.getOrCreate(change.key()), NONE);
        undo.remember(change);
        assertSame(change, undo.current(selector));
        return change;
    }

    private boolean allowed(WarningKeyRecommendation change, KeyMapping... mappings) {
        return undo.canRestore(change, selector, mappings, screenshot, fullscreen);
    }

    private void restore(WarningKeyRecommendation change) {
        assertTrue(allowed(change));
        selector.bind(change.original(), change.modifier());
        undo.clear();
        assertNull(undo.current(selector));
        assertFalse(allowed(change));
    }

    @Test public void emptyAndClearedHistoryCannotRestoreAnything() {
        assertNull(undo.current(selector));
        assertFalse(allowed(null));
        var change = applyRecommendation();
        assertFalse(allowed(null));
        assertTrue(allowed(change));
        undo.clear();
        undo.clear();
        assertNull(undo.current(selector));
        assertFalse(allowed(change));
        assertEquals(change.key(), selector.getKey().getValue());
    }

    @Test public void oldConfirmationCannotOverrideTheLatestChangeOrReviveAnEarlierUndo() {
        var first = applyRecommendation();
        var second = applyRecommendation();
        assertFalse(allowed(first));
        assertSame(second, undo.current(selector));
        restore(second);
        assertEquals(first.key(), selector.getKey().getValue());
        assertFalse(allowed(first));
    }

    @Test public void equalButDistinctChangeDoesNotAuthorizeUndo() {
        var first = applyRecommendation();
        restore(first);
        var repeated = applyRecommendation();
        assertEquals(first, repeated);
        assertNotSame(first, repeated);
        assertFalse(allowed(first));
        assertTrue(allowed(repeated));
    }

    @Test public void replacementBindingWithSameNameAndKeyPermanentlyInvalidatesUndo() {
        var change = applyRecommendation();
        var replacement = new Binding("selector", GUI, change.key());
        assertNull(undo.current(replacement));
        assertNull(undo.current(selector));
        assertFalse(allowed(change));
    }

    @Test public void manualKeyOrTypeChangeCannotBeReversedToReviveHistory() {
        for (var edited : List.of(KEYSYM.getOrCreate(GLFW_KEY_F7), SCANCODE.getOrCreate(GLFW_KEY_F6),
                MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1), InputConstants.UNKNOWN)) {
            selector.bind(KEYSYM.getOrCreate(GLFW_KEY_F8), NONE);
            var change = applyRecommendation();
            selector.bind(edited, NONE);
            assertFalse(allowed(change));
            selector.bind(KEYSYM.getOrCreate(change.key()), NONE);
            assertNull(undo.current(selector));
        }
    }

    @Test public void manualModifierChangePermanentlyInvalidatesUndo() {
        var change = applyRecommendation();
        selector.bind(selector.getKey(), SHIFT);
        assertNull(undo.current(selector));
        selector.bind(selector.getKey(), NONE);
        assertFalse(allowed(change));
    }

    @Test public void unboundOriginalIsRestorableEvenWithOtherUnboundActions() {
        selector.bind(InputConstants.UNKNOWN, NONE);
        var change = applyRecommendation();
        screenshot.bind(InputConstants.UNKNOWN, NONE);
        fullscreen.bind(InputConstants.UNKNOWN, NONE);
        assertTrue(allowed(change, selector, null, new Binding("empty", UNIVERSAL, GLFW_KEY_UNKNOWN)));
        restore(change);
        assertTrue(selector.isUnbound());
    }

    @Test public void allOccupationMasksOnlyBlockTheOriginalKeyAndCanBeRetried() {
        var owners = KEYS.stream().map(k -> new Binding("owner" + k, UNIVERSAL, k)).toList();
        for (int i = 0; i < KEYS.size(); i++) {
            selector.bind(KEYSYM.getOrCreate(KEYS.get(i)), NONE);
            var change = applyRecommendation();
            for (int mask = 0; mask < 256; mask++) {
                var occupied = new ArrayList<KeyMapping>();
                for (int j = 0; j < KEYS.size(); j++) {
                    if ((mask & (1 << j)) != 0) occupied.add(owners.get(j));
                }
                assertEquals("index " + i + ", mask " + mask, (mask & (1 << i)) == 0,
                        allowed(change, occupied.toArray(KeyMapping[]::new)));
                assertSame(change, undo.current(selector));
            }
            restore(change);
            assertEquals(KEYS.get(i).intValue(), selector.getKey().getValue());
        }
    }

    @Test public void unsupportedKeysMouseAndScancodesRequireExactTypeAndModifier() {
        var other = new Binding("same", UNIVERSAL, GLFW_KEY_F4);
        for (var key : List.of(KEYSYM.getOrCreate(GLFW_KEY_ENTER), SCANCODE.getOrCreate(GLFW_KEY_F8),
                MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1), KEYSYM.getOrCreate(GLFW_KEY_F8))) {
            for (var modifier : List.of(NONE, SHIFT, ALT, CONTROL)) {
                selector.bind(key, modifier);
                var change = applyRecommendation();
                other.bind(key, modifier);
                assertFalse(allowed(change, other));
                other.bind(key, modifier == NONE ? ALT : NONE);
                assertTrue(allowed(change, other));
                var otherType = key.getType() == KEYSYM ? SCANCODE : KEYSYM;
                other.bind(otherType.getOrCreate(key.getValue()), modifier);
                assertTrue(allowed(change, other));
                restore(change);
                assertEquals(key, selector.getKey());
                assertSame(modifier, selector.getKeyModifier());
            }
        }
    }

    @Test public void modifiedOriginalCanShareTheAppliedKeyWithoutConflictingWithItself() {
        selector.bind(KEYSYM.getOrCreate(GLFW_KEY_F6), CONTROL);
        var change = applyRecommendation();
        assertEquals(GLFW_KEY_F6, change.key());
        assertTrue(allowed(change, selector));
        restore(change);
        assertSame(CONTROL, selector.getKeyModifier());
    }

    @Test public void reservedActionsBlockOutsideTheGuiOnlyOnAnExactMatch() {
        var context = new Context();
        context.active = false;
        context.overlaps = false;
        selector.bind(KEYSYM.getOrCreate(GLFW_KEY_F8), SHIFT);
        var change = applyRecommendation();
        for (var global : List.of(screenshot, fullscreen)) {
            global.setKeyConflictContext(context);
            global.bind(change.original(), SHIFT);
            assertFalse(allowed(change));
            global.bind(change.original(), NONE);
            assertTrue(allowed(change));
            global.bind(SCANCODE.getOrCreate(GLFW_KEY_F8), SHIFT);
            assertTrue(allowed(change));
            global.bind(global.getDefaultKey(), NONE);
        }
        restore(change);
    }

    @Test public void changingActivityOrOverlapAllowsRetryWithoutLosingUndo() {
        var context = new Context();
        var owner = new Binding("dynamic", context, GLFW_KEY_F8);
        var change = applyRecommendation();
        assertFalse(allowed(change, owner));
        context.active = false;
        assertTrue(allowed(change, owner));
        context.active = true;
        context.overlaps = false;
        assertTrue(allowed(change, owner));
        context.overlaps = true;
        assertFalse(allowed(change, owner));
        owner.bind(InputConstants.UNKNOWN, NONE);
        assertTrue(allowed(change, owner));
        restore(change);
    }

    @Test public void brokenContextsBlockOnlyTheMatchingOriginalBinding() {
        var activity = new Binding("activity", new Context() {
            @Override public boolean isActive() { throw new IllegalStateException("activity"); }
        }, GLFW_KEY_F8);
        var overlap = new Binding("overlap", new Context() {
            @Override public boolean conflicts(IKeyConflictContext other) { throw new IllegalStateException("overlap"); }
        }, GLFW_KEY_F8);
        var change = applyRecommendation();
        for (var broken : List.of(activity, overlap)) {
            assertFalse(allowed(change, broken));
            broken.bind(change.original(), ALT);
            assertTrue(allowed(change, broken));
        }
        assertSame(change, undo.current(selector));
    }

    @Test public void eligibilityChecksNeverEditMappingsOrReorderTheList() {
        var change = applyRecommendation();
        var applied = selector.getKey();
        var owner = new Binding("owner", UNIVERSAL, GLFW_KEY_F8);
        var mappings = new KeyMapping[] {owner, selector, screenshot, fullscreen};
        var before = mappings.clone();
        assertFalse(allowed(change, mappings));
        assertArrayEquals(before, mappings);
        assertSame(applied, selector.getKey());
        assertSame(NONE, selector.getKeyModifier());
        assertSame(GUI, selector.getKeyConflictContext());
        for (var mapping : List.of(owner, screenshot, fullscreen)) {
            assertSame(mapping.getDefaultKey(), mapping.getKey());
            assertSame(NONE, mapping.getKeyModifier());
        }
    }
}
