package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import org.junit.Test;

import static com.mojang.blaze3d.platform.InputConstants.Type.*;
import static com.securelogin.client.WarningKeyConflict.alternatives;
import static com.securelogin.client.WarningKeyConflict.choices;
import static com.securelogin.client.WarningKeySettings.Status.*;
import static com.securelogin.client.WarningKeySettings.status;
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class WarningKeySettingsTest {
    private static final List<Integer> KEYS = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7,
            GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);

    private static class Context implements IKeyConflictContext {
        boolean active = true;
        boolean overlaps = true;

        @Override public boolean isActive() { return active; }
        @Override public boolean conflicts(IKeyConflictContext other) { return overlaps && other == GUI; }
    }

    private static KeyMapping mapping(String name, IKeyConflictContext context, int key) {
        return new KeyMapping("key.test.settings." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
    }

    private final KeyMapping selector = mapping("selector", GUI, GLFW_KEY_F6);
    private final KeyMapping screenshot = mapping("screenshot", UNIVERSAL, GLFW_KEY_F2);
    private final KeyMapping fullscreen = mapping("fullscreen", UNIVERSAL, GLFW_KEY_F11);

    private void check(KeyMapping binding, WarningKeySettings.Status expected, List<Integer> free,
                       KeyMapping... mappings) {
        assertEquals(expected, status(binding, mappings, screenshot, fullscreen));
        assertEquals(free, choices(binding, mappings, screenshot, fullscreen));
        // The original in-form hint must stay empty for an unbound or unusable shortcut.
        assertEquals(expected == UNBOUND || expected == INVALID ? List.of() : free,
                alternatives(binding, mappings, screenshot, fullscreen));
    }

    @Test public void defaultAndCustomBindingsExcludeOnlyTheirOwnKeyWhenFree() {
        for (int key : KEYS) {
            selector.setKey(KEYSYM.getOrCreate(key));
            check(selector, READY, KEYS.stream().filter(k -> k != key).toList(), selector, null);
        }
    }

    @Test public void unboundAndUnsupportedKeysAllowRepairWithoutActivatingTheOldHint() {
        selector.setKey(InputConstants.UNKNOWN);
        check(selector, UNBOUND, KEYS, selector);
        for (int key : new int[] {GLFW_KEY_F2, GLFW_KEY_F3, GLFW_KEY_F11, GLFW_KEY_F13, GLFW_KEY_ENTER}) {
            selector.setKey(KEYSYM.getOrCreate(key));
            check(selector, INVALID, KEYS, selector, screenshot, fullscreen);
        }
        selector.setKey(SCANCODE.getOrCreate(GLFW_KEY_F8));
        check(selector, INVALID, KEYS, selector);
        selector.setKey(MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1));
        check(selector, INVALID, KEYS, selector);
    }

    @Test public void modifiedF8DoesNotExcludePlainF8UnlessAnotherBindingOwnsIt() {
        // Forge's CONTROL constructor reads Minecraft.ON_OSX. Supply the modifier without a game instance.
        var ctrl = new KeyMapping("key.test.settings.ctrl", GUI, KEYSYM, GLFW_KEY_F8, KeyMapping.CATEGORY_MISC) {
            @Override public KeyModifier getKeyModifier() { return KeyModifier.CONTROL; }
        };
        var shift = new KeyMapping("key.test.settings.shift", GUI, KeyModifier.SHIFT,
                KEYSYM, GLFW_KEY_F8, KeyMapping.CATEGORY_MISC);
        var owner = mapping("plain", UNIVERSAL, GLFW_KEY_F8);
        for (var modified : List.of(ctrl, shift)) {
            check(modified, INVALID, KEYS, ctrl, shift);
            check(modified, INVALID, KEYS.stream().filter(k -> k != GLFW_KEY_F8).toList(), modified, owner);
        }
    }

    @Test public void everyOccupancyPatternPreservesStatusAndAvailableRepairChoices() {
        var owners = KEYS.stream().map(key -> mapping("owner" + key, UNIVERSAL, key)).toList();
        var unbound = mapping("unbound", GUI, GLFW_KEY_UNKNOWN);
        var invalid = mapping("invalid", GUI, GLFW_KEY_F11);
        for (int mask = 0; mask < 256; mask++) {
            var occupied = new ArrayList<KeyMapping>();
            var free = new ArrayList<Integer>();
            for (int i = 0; i < KEYS.size(); i++) {
                if ((mask & (1 << i)) != 0) occupied.add(0, owners.get(i));
                else free.add(KEYS.get(i));
            }
            var mappings = occupied.toArray(KeyMapping[]::new);
            check(unbound, UNBOUND, free, mappings);
            check(invalid, INVALID, free, mappings);
            for (int key : KEYS) {
                selector.setKey(KEYSYM.getOrCreate(key));
                check(selector, free.contains(key) ? READY : BUSY,
                        free.stream().filter(k -> k != key).toList(), mappings);
            }
        }
    }

    @Test public void liveRebindingMovesThroughEveryStatusWithoutChangingTheDefault() {
        var other = mapping("other", UNIVERSAL, GLFW_KEY_F6);
        KeyMapping[] mappings = {selector, other};
        assertEquals(BUSY, status(selector, mappings, screenshot, fullscreen));
        selector.setKey(InputConstants.UNKNOWN);
        assertEquals(UNBOUND, status(selector, mappings, screenshot, fullscreen));
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_TAB));
        assertEquals(INVALID, status(selector, mappings, screenshot, fullscreen));
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_F12));
        assertEquals(READY, status(selector, mappings, screenshot, fullscreen));
        selector.setKey(selector.getDefaultKey());
        assertEquals(GLFW_KEY_F6, selector.getKey().getValue());
        assertEquals(BUSY, status(selector, mappings, screenshot, fullscreen));
        other.setKey(InputConstants.UNKNOWN);
        assertEquals(READY, status(selector, mappings, screenshot, fullscreen));
    }

    @Test public void screenshotAndFullscreenAreReservedEvenWithoutAnActiveGuiConflict() {
        var inactive = new Context();
        inactive.active = false;
        inactive.overlaps = false;
        screenshot.setKeyConflictContext(inactive);
        fullscreen.setKeyConflictContext(inactive);
        screenshot.setKey(KEYSYM.getOrCreate(GLFW_KEY_F6));
        fullscreen.setKey(KEYSYM.getOrCreate(GLFW_KEY_F12));
        var free = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F7, GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10);
        check(selector, BUSY, free);
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_F12));
        check(selector, BUSY, free);
        selector.setKey(InputConstants.UNKNOWN);
        check(selector, UNBOUND, free);
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_K));
        check(selector, INVALID, free);
    }

    @Test public void onlyActiveGuiConflictsBlockTheSelectedKey() {
        var context = new Context();
        var owner = mapping("dynamic", context, GLFW_KEY_F6);
        var free = KEYS.stream().filter(k -> k != GLFW_KEY_F6).toList();
        check(selector, BUSY, free, owner);
        context.active = false;
        check(selector, READY, free, owner);
        context.active = true;
        context.overlaps = false;
        check(selector, READY, free, owner);
        context.overlaps = true;
        check(selector, BUSY, free, owner);
    }

    @Test public void brokenContextSuspendsOnlyItsOwnKeyAndRecoversAfterUnbind() {
        var broken = mapping("broken", new Context() {
            @Override public boolean isActive() { throw new IllegalStateException("unavailable"); }
        }, GLFW_KEY_F6);
        var free = KEYS.stream().filter(k -> k != GLFW_KEY_F6).toList();
        check(selector, BUSY, free, broken);
        selector.setKey(InputConstants.UNKNOWN);
        check(selector, UNBOUND, free, broken);
        broken.setKey(InputConstants.UNKNOWN);
        check(selector, UNBOUND, KEYS, broken);
    }

    @Test public void inspectingAnInvalidBindingNeverAssignsTheFirstAvailableKey() {
        var original = KEYSYM.getOrCreate(GLFW_KEY_ENTER);
        selector.setKey(original);
        var other = mapping("busy", UNIVERSAL, GLFW_KEY_F4);
        var mappings = new KeyMapping[] {other, selector, screenshot, fullscreen};
        var before = mappings.clone();
        check(selector, INVALID, KEYS.subList(1, KEYS.size()), mappings);
        assertArrayEquals(before, mappings);
        assertSame(original, selector.getKey());
        assertSame(GUI, selector.getKeyConflictContext());
        assertSame(KeyModifier.NONE, selector.getKeyModifier());
        for (var mapping : List.of(other, screenshot, fullscreen)) {
            assertSame(mapping.getDefaultKey(), mapping.getKey());
        }
    }
}
