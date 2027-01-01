package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import org.junit.Test;

import static com.mojang.blaze3d.platform.InputConstants.Type.*;
import static com.securelogin.client.WarningKeyHint.Kind.*;
import static com.securelogin.client.WarningKeyHint.suggestion;
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static net.minecraftforge.client.settings.KeyModifier.*;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class WarningKeyHintTest {
    private static final List<Integer> KEYS = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7,
            GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);

    // Provide modifier changes without using the game's native keyboard state.
    private static final class Binding extends KeyMapping {
        private KeyModifier modifier;

        Binding(String name, IKeyConflictContext context, int key) {
            super("key.test.hint." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
        }

        @Override public KeyModifier getKeyModifier() { return modifier == null ? NONE : modifier; }

        void bind(InputConstants.Key key, KeyModifier modifier) {
            setKey(key);
            this.modifier = modifier;
        }
    }

    private final WarningKeyUndo history = new WarningKeyUndo();
    private final Binding selector = new Binding("selector", GUI, GLFW_KEY_F8);
    private final Binding screenshot = new Binding("screenshot", UNIVERSAL, GLFW_KEY_F2);
    private final Binding fullscreen = new Binding("fullscreen", UNIVERSAL, GLFW_KEY_F11);

    private WarningKeyRecommendation apply(InputConstants.Key original, KeyModifier modifier) {
        selector.bind(original, modifier);
        var change = WarningKeyRecommendation.propose(selector, new KeyMapping[] {selector}, screenshot, fullscreen);
        assertNotNull(change);
        selector.bind(KEYSYM.getOrCreate(change.key()), NONE);
        history.remember(change);
        return change;
    }

    private WarningKeyHint undoHint(KeyMapping... mappings) {
        return WarningKeyHint.undo(history, selector, mappings, screenshot, fullscreen);
    }

    private void checkUndo(WarningKeyRecommendation change, WarningKeyHint.Kind expected, KeyMapping... mappings) {
        var conflict = change.conflict(mappings, screenshot, fullscreen);
        assertEquals(expected == BUSY, conflict != null);
        assertEquals(new WarningKeyHint(expected, change.original(), change.modifier(), conflict), undoHint(mappings));
        assertSame(change, history.current(selector));
        assertEquals(expected != BUSY, history.canRestore(change, selector, mappings, screenshot, fullscreen));
    }

    @Test public void prefersF6ThenTheLowestFreeKeyAndReportsNoChoiceWhenFull() {
        assertEquals(new WarningKeyHint(SUGGEST, KEYSYM.getOrCreate(GLFW_KEY_F6), NONE), suggestion(KEYS));
        assertEquals(new WarningKeyHint(SUGGEST, KEYSYM.getOrCreate(GLFW_KEY_F5), NONE),
                suggestion(List.of(GLFW_KEY_F5, GLFW_KEY_F7, GLFW_KEY_F12)));
        assertEquals(new WarningKeyHint(NO_CHOICE, InputConstants.UNKNOWN, NONE), suggestion(List.of()));
    }

    @Test public void suggestionMatchesTheActualProposalForAllOccupancyPatterns() {
        var owners = KEYS.stream().map(k -> new Binding("owner" + k, UNIVERSAL, k)).toList();
        var bindings = new ArrayList<>(KEYS);
        bindings.add(GLFW_KEY_UNKNOWN);
        bindings.add(GLFW_KEY_ENTER);
        for (int mask = 0; mask < 256; mask++) {
            var occupied = new ArrayList<KeyMapping>();
            for (int i = 0; i < KEYS.size(); i++) {
                if ((mask & (1 << i)) != 0) occupied.add(owners.get(i));
            }
            var mappings = occupied.toArray(KeyMapping[]::new);
            for (int current : bindings) {
                selector.setKey(KEYSYM.getOrCreate(current));
                var free = WarningKeyConflict.choices(selector, mappings, screenshot, fullscreen);
                var proposal = WarningKeyRecommendation.propose(selector, mappings, screenshot, fullscreen);
                var expected = proposal == null ? new WarningKeyHint(NO_CHOICE, InputConstants.UNKNOWN, NONE)
                        : new WarningKeyHint(SUGGEST, KEYSYM.getOrCreate(proposal.key()), NONE);
                assertEquals("mask " + mask + ", current " + current, expected, suggestion(free));
            }
        }
    }

    @Test public void previousUnboundStateIsDistinctFromNoHistory() {
        var empty = new WarningKeyHint(NO_HISTORY, InputConstants.UNKNOWN, NONE);
        assertEquals(empty, undoHint());
        var change = apply(InputConstants.UNKNOWN, NONE);
        checkUndo(change, UNBIND, new Binding("empty", UNIVERSAL, GLFW_KEY_UNKNOWN));
        history.clear();
        assertEquals(empty, undoHint());
    }

    @Test public void supportedOriginalIsRestorableUntilItsKeyBecomesOccupied() {
        for (int key : KEYS) {
            var change = apply(KEYSYM.getOrCreate(key), NONE);
            var owner = new Binding("other" + key, UNIVERSAL, key);
            checkUndo(change, RESTORE, selector);
            checkUndo(change, BUSY, selector, owner);
            owner.setKey(InputConstants.UNKNOWN);
            checkUndo(change, RESTORE, selector, owner);
        }
    }

    @Test public void busyOutranksUnsupportedForKeyboardMouseAndScancodeBindings() {
        var owner = new Binding("unsupported", UNIVERSAL, GLFW_KEY_F8);
        for (var key : List.of(KEYSYM.getOrCreate(GLFW_KEY_ENTER), MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1),
                SCANCODE.getOrCreate(GLFW_KEY_F8))) {
            var change = apply(key, NONE);
            checkUndo(change, UNSUPPORTED);
            owner.bind(key, NONE);
            checkUndo(change, BUSY, owner);
            owner.bind(key, SHIFT);
            checkUndo(change, UNSUPPORTED, owner);
        }
    }

    @Test public void combinationTargetRetainsItsOriginalModifierEvenWhenBusy() {
        var owner = new Binding("modified", UNIVERSAL, GLFW_KEY_F6);
        var f6 = KEYSYM.getOrCreate(GLFW_KEY_F6);
        for (var modifier : List.of(SHIFT, CONTROL, ALT)) {
            var change = apply(f6, modifier);
            owner.bind(f6, NONE);
            checkUndo(change, UNSUPPORTED, selector, owner);
            owner.bind(f6, modifier);
            checkUndo(change, BUSY, selector, owner);
        }
    }

    @Test public void reservedBindingsAreRecheckedEvenOutsideTheMappingArray() {
        var change = apply(KEYSYM.getOrCreate(GLFW_KEY_F8), NONE);
        for (var global : List.of(screenshot, fullscreen)) {
            global.bind(change.original(), NONE);
            checkUndo(change, BUSY);
            global.bind(change.original(), SHIFT);
            checkUndo(change, RESTORE);
            global.bind(global.getDefaultKey(), NONE);
        }
    }

    @Test public void changingContextRefreshesTheHintWithoutLosingUndo() {
        var context = new IKeyConflictContext() {
            boolean active;
            @Override public boolean isActive() { return active; }
            @Override public boolean conflicts(IKeyConflictContext other) { return other == GUI; }
        };
        var owner = new Binding("dynamic", context, GLFW_KEY_F8);
        var change = apply(owner.getKey(), NONE);
        checkUndo(change, RESTORE, owner);
        context.active = true;
        checkUndo(change, BUSY, owner);
        context.active = false;
        checkUndo(change, RESTORE, owner);
    }

    @Test public void manualChangePermanentlyClearsTheOldHint() {
        var change = apply(KEYSYM.getOrCreate(GLFW_KEY_F8), NONE);
        var empty = new WarningKeyHint(NO_HISTORY, InputConstants.UNKNOWN, NONE);
        selector.bind(selector.getKey(), SHIFT);
        assertEquals(empty, undoHint());
        selector.bind(KEYSYM.getOrCreate(change.key()), NONE);
        assertEquals(empty, undoHint());
    }

    @Test public void previewingBothHintsPreservesTheBindingsChoicesAndPendingChange() {
        var change = apply(KEYSYM.getOrCreate(GLFW_KEY_F7), NONE);
        var owner = new Binding("occupied", UNIVERSAL, GLFW_KEY_F7);
        var mappings = new KeyMapping[] {owner, selector, fullscreen, screenshot};
        var before = mappings.clone();
        var appliedKey = selector.getKey();
        var free = new ArrayList<>(WarningKeyConflict.choices(selector, mappings, screenshot, fullscreen));
        var originalChoices = List.copyOf(free);
        for (int i = 0; i < 3; i++) {
            assertEquals(SUGGEST, suggestion(free).kind());
            checkUndo(change, BUSY, mappings);
        }
        assertEquals(originalChoices, free);
        assertArrayEquals(before, mappings);
        assertSame(appliedKey, selector.getKey());
        assertSame(NONE, selector.getKeyModifier());
        assertSame(GUI, selector.getKeyConflictContext());
        for (var mapping : List.of(owner, screenshot, fullscreen)) {
            assertSame(mapping.getDefaultKey(), mapping.getKey());
            assertSame(NONE, mapping.getKeyModifier());
        }
    }
}
