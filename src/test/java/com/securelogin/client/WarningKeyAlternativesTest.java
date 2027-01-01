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
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class WarningKeyAlternativesTest {
    private static final List<Integer> KEYS = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7,
            GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);
    private static final List<Integer> DEFAULT_FREE = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F7,
            GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);

    private static class Context implements IKeyConflictContext {
        boolean active = true;
        boolean overlaps = true;

        @Override public boolean isActive() { return active; }
        @Override public boolean conflicts(IKeyConflictContext other) { return overlaps && other == GUI; }
    }

    private static KeyMapping mapping(String name, IKeyConflictContext context, int key) {
        return new KeyMapping("key.test.alternatives." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
    }

    private final KeyMapping selector = mapping("selector", GUI, GLFW_KEY_F6);
    private final KeyMapping screenshot = mapping("screenshot", UNIVERSAL, GLFW_KEY_F2);
    private final KeyMapping fullscreen = mapping("fullscreen", UNIVERSAL, GLFW_KEY_F11);

    private List<Integer> available(KeyMapping... mappings) {
        return alternatives(selector, mappings, screenshot, fullscreen);
    }

    @Test public void defaultSkipsCurrentKeyEvenWhenSelectorIsMissingFromTheArray() {
        assertEquals(DEFAULT_FREE, available());
        assertEquals(DEFAULT_FREE, available(selector, null, screenshot, fullscreen));
    }

    @Test public void all256OccupancyMasksForEverySelectorGiveSortedFreeKeys() {
        var candidates = new KeyMapping[KEYS.size()];
        for (int i = 0; i < KEYS.size(); i++) candidates[i] = mapping("mask" + i, UNIVERSAL, KEYS.get(i));
        for (int current : KEYS) {
            selector.setKey(KEYSYM.getOrCreate(current));
            for (int mask = 0; mask < 256; mask++) {
                var occupied = new ArrayList<KeyMapping>();
                var expected = new ArrayList<Integer>();
                for (int i = 0; i < KEYS.size(); i++) {
                    if ((mask & (1 << i)) != 0) occupied.add(0, candidates[i]);
                    else if (KEYS.get(i) != current) expected.add(KEYS.get(i));
                }
                assertEquals("selector " + current + ", mask " + mask, expected,
                        available(occupied.toArray(KeyMapping[]::new)));
            }
        }
    }

    @Test public void noAlternativeUntilTheLastOwnerReleasesAKey() {
        var owners = DEFAULT_FREE.stream().map(k -> mapping("owner" + k, UNIVERSAL, k)).toList();
        var duplicate = mapping("duplicate", new Context(), GLFW_KEY_F4);
        var all = new ArrayList<>(owners);
        all.add(duplicate);
        var mappings = all.toArray(KeyMapping[]::new);
        assertTrue(available(mappings).isEmpty());
        duplicate.setKey(InputConstants.UNKNOWN);
        assertTrue(available(mappings).isEmpty());
        owners.get(0).setKey(InputConstants.UNKNOWN);
        assertEquals(List.of(GLFW_KEY_F4), available(mappings));
    }

    @Test public void changingAndRestoringBindingsRecomputesTheList() {
        var other = mapping("rebind", UNIVERSAL, GLFW_KEY_F6);
        assertEquals(DEFAULT_FREE, available(other));
        other.setKey(KEYSYM.getOrCreate(GLFW_KEY_F12));
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_F8));
        assertEquals(List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7, GLFW_KEY_F9, GLFW_KEY_F10),
                available(other));
        selector.setKey(selector.getDefaultKey());
        other.setKey(other.getDefaultKey());
        assertEquals(DEFAULT_FREE, available(other));
    }

    @Test public void onlyActiveGuiOverlapsExcludeTheirKey() {
        var context = new Context();
        var other = mapping("dynamic", context, GLFW_KEY_F8);
        assertFalse(available(other).contains(GLFW_KEY_F8));
        context.active = false;
        assertEquals(DEFAULT_FREE, available(other));
        context.active = true;
        context.overlaps = false;
        assertEquals(DEFAULT_FREE, available(other));
        context.overlaps = true;
        assertFalse(available(other).contains(GLFW_KEY_F8));
    }

    @Test public void plainScreenshotAndFullscreenAreReservedEvenOutsideGuiAndOptionsArray() {
        var inactive = new Context();
        inactive.active = false;
        var disjoint = new Context();
        disjoint.overlaps = false;
        var shot = mapping("shot", inactive, GLFW_KEY_F7);
        var full = mapping("full", disjoint, GLFW_KEY_F4);
        var expected = List.of(GLFW_KEY_F5, GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);
        assertEquals(expected, alternatives(selector, new KeyMapping[0], shot, full));
        assertEquals(expected, alternatives(selector, new KeyMapping[] {shot, full}, shot, full));
        shot.setKey(InputConstants.UNKNOWN);
        full.setKey(InputConstants.UNKNOWN);
        assertEquals(DEFAULT_FREE, alternatives(selector, new KeyMapping[0], shot, full));
    }

    @Test public void modifiedGlobalAndOrdinaryBindingsLeavePlainKeysAvailable() {
        var shift = new KeyMapping("key.test.shiftShot", UNIVERSAL, KeyModifier.SHIFT, KEYSYM,
                GLFW_KEY_F5, KeyMapping.CATEGORY_MISC);
        var alt = new KeyMapping("key.test.altFull", UNIVERSAL, KeyModifier.ALT, KEYSYM,
                GLFW_KEY_F10, KeyMapping.CATEGORY_MISC);
        assertEquals(DEFAULT_FREE, alternatives(selector, new KeyMapping[] {shift, alt}, shift, alt));
        assertEquals(DEFAULT_FREE, available(shift, alt));
    }

    @Test public void mouseAndScancodeValuesAreNotKeyboardSymbols() {
        var mouse = new KeyMapping("key.test.mouse", UNIVERSAL, MOUSE, GLFW_MOUSE_BUTTON_1, KeyMapping.CATEGORY_MISC);
        var scan = new KeyMapping("key.test.scan", UNIVERSAL, SCANCODE, GLFW_KEY_F4, KeyMapping.CATEGORY_MISC);
        assertEquals(DEFAULT_FREE, available(mouse, scan));
        assertEquals(DEFAULT_FREE, alternatives(selector, new KeyMapping[0], mouse, scan));
    }

    @Test public void unsupportedUnboundOrModifiedSelectorsHaveNoSuggestions() {
        for (int key : new int[] {GLFW_KEY_UNKNOWN, GLFW_KEY_F3, GLFW_KEY_F11, GLFW_KEY_F13, GLFW_KEY_ENTER}) {
            selector.setKey(KEYSYM.getOrCreate(key));
            assertTrue(available().isEmpty());
        }
        selector.setKey(SCANCODE.getOrCreate(GLFW_KEY_F6));
        assertTrue(available().isEmpty());
        selector.setKey(MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1));
        assertTrue(available().isEmpty());
        var modified = new KeyMapping("key.test.modified", GUI, KeyModifier.SHIFT,
                KEYSYM, GLFW_KEY_F6, KeyMapping.CATEGORY_MISC);
        assertTrue(alternatives(modified, new KeyMapping[0], screenshot, fullscreen).isEmpty());
    }

    @Test public void brokenContextsExcludeOnlyTheirOwnKeys() {
        var activity = mapping("activity", new Context() {
            @Override public boolean isActive() { throw new IllegalStateException("activity"); }
        }, GLFW_KEY_F4);
        var overlap = mapping("overlap", new Context() {
            @Override public boolean conflicts(IKeyConflictContext other) { throw new IllegalStateException("overlap"); }
        }, GLFW_KEY_F12);
        assertEquals(List.of(GLFW_KEY_F5, GLFW_KEY_F7, GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10),
                available(activity, overlap));
        activity.setKey(InputConstants.UNKNOWN);
        overlap.setKey(InputConstants.UNKNOWN);
        assertEquals(DEFAULT_FREE, available(activity, overlap));
    }

    @Test public void inspectingAlternativesPreservesBindingsAndArrayOrder() {
        var context = new Context();
        var candidate = mapping("unchanged", context, GLFW_KEY_F8);
        var mappings = new KeyMapping[] {fullscreen, candidate, selector, screenshot};
        var before = mappings.clone();
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_F7));
        var oldSelection = selector.getKey();
        available(mappings);
        assertArrayEquals(before, mappings);
        assertSame(oldSelection, selector.getKey());
        assertSame(GUI, selector.getKeyConflictContext());
        assertSame(context, candidate.getKeyConflictContext());
        for (var mapping : new KeyMapping[] {screenshot, candidate, fullscreen}) {
            assertSame(mapping.getDefaultKey(), mapping.getKey());
            assertEquals(KeyModifier.NONE, mapping.getKeyModifier());
        }
    }
}
