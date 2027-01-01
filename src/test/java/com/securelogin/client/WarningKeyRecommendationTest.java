package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import org.junit.Test;

import static com.mojang.blaze3d.platform.InputConstants.Type.*;
import static com.securelogin.client.WarningKeyRecommendation.propose;
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class WarningKeyRecommendationTest {
    private static final List<Integer> KEYS = List.of(GLFW_KEY_F4, GLFW_KEY_F5, GLFW_KEY_F6, GLFW_KEY_F7,
            GLFW_KEY_F8, GLFW_KEY_F9, GLFW_KEY_F10, GLFW_KEY_F12);

    private static KeyMapping mapping(String name, IKeyConflictContext context, int key) {
        return new KeyMapping("key.test.recommend." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
    }

    private final KeyMapping selector = mapping("selector", GUI, GLFW_KEY_F8);
    private final KeyMapping screenshot = mapping("shot", UNIVERSAL, GLFW_KEY_F2);
    private final KeyMapping fullscreen = mapping("full", UNIVERSAL, GLFW_KEY_F11);

    private WarningKeyRecommendation expect(int key, KeyMapping... mappings) {
        var proposal = propose(selector, mappings, screenshot, fullscreen);
        assertNotNull(proposal);
        assertEquals(key, proposal.key());
        assertTrue(proposal.stillValid(selector, mappings, screenshot, fullscreen));
        return proposal;
    }

    @Test public void everyOccupancyMaskPrefersAvailableF6ThenAscendingAlternatives() {
        var owners = KEYS.stream().map(k -> mapping("owner" + k, UNIVERSAL, k)).toList();
        var bindings = new ArrayList<>(KEYS);
        bindings.add(GLFW_KEY_UNKNOWN);
        bindings.add(GLFW_KEY_ENTER);
        for (int mask = 0; mask < 256; mask++) {
            var occupied = new ArrayList<KeyMapping>();
            var free = new ArrayList<Integer>();
            for (int i = 0; i < KEYS.size(); i++) {
                if ((mask & (1 << i)) != 0) occupied.add(0, owners.get(i));
                else free.add(KEYS.get(i));
            }
            var mappings = occupied.toArray(KeyMapping[]::new);
            for (int current : bindings) {
                selector.setKey(KEYSYM.getOrCreate(current));
                var candidates = new ArrayList<>(free);
                candidates.remove(Integer.valueOf(current));
                if (candidates.isEmpty()) {
                    assertNull(propose(selector, mappings, screenshot, fullscreen));
                } else {
                    int expected = candidates.contains(GLFW_KEY_F6) ? GLFW_KEY_F6 : candidates.get(0);
                    var recommendation = expect(expected, mappings);
                    assertTrue(WarningKeyConflict.choices(selector, mappings, screenshot, fullscreen)
                            .contains(recommendation.key()));
                }
            }
        }
    }

    @Test public void sameNameAndBindingOnAnotherSelectorCannotConfirmTheProposal() {
        var original = expect(GLFW_KEY_F6, selector);
        var replacement = mapping("selector", GUI, GLFW_KEY_F8);
        assertFalse(original.stillValid(replacement, new KeyMapping[] {replacement}, screenshot, fullscreen));
    }

    @Test public void changingOriginalKeyInvalidatesEvenWhenRecommendedKeyIsStillFree() {
        var proposal = expect(GLFW_KEY_F6);
        for (var key : List.of(KEYSYM.getOrCreate(GLFW_KEY_F7), SCANCODE.getOrCreate(GLFW_KEY_F8),
                MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1), InputConstants.UNKNOWN)) {
            selector.setKey(key);
            assertFalse(proposal.stillValid(selector, new KeyMapping[0], screenshot, fullscreen));
            expect(GLFW_KEY_F6);
        }
    }

    @Test public void changingOnlyTheModifierRequiresNewConfirmation() {
        // Provide live modifier state without loading Minecraft's keyboard handling in JUnit.
        var modified = new KeyMapping("key.test.recommend.modified", GUI, KEYSYM, GLFW_KEY_F6,
                KeyMapping.CATEGORY_MISC) {
            KeyModifier modifier = KeyModifier.SHIFT;
            @Override public KeyModifier getKeyModifier() {
                return modifier == null ? KeyModifier.NONE : modifier;
            }
        };
        var mappings = new KeyMapping[] {modified};
        var proposal = propose(modified, mappings, screenshot, fullscreen);
        assertNotNull(proposal);
        assertEquals(GLFW_KEY_F6, proposal.key());
        assertTrue(proposal.stillValid(modified, mappings, screenshot, fullscreen));
        modified.modifier = KeyModifier.ALT;
        assertFalse(proposal.stillValid(modified, mappings, screenshot, fullscreen));
        assertEquals(GLFW_KEY_F6, propose(modified, mappings, screenshot, fullscreen).key());
    }

    @Test public void freeingAHigherPriorityKeyDoesNotReplaceTheConfirmedTarget() {
        var owner = mapping("owner", UNIVERSAL, GLFW_KEY_F6);
        var mappings = new KeyMapping[] {owner, selector};
        var original = expect(GLFW_KEY_F4, mappings);
        owner.setKey(InputConstants.UNKNOWN);
        expect(GLFW_KEY_F6, mappings);
        assertTrue(original.stillValid(selector, mappings, screenshot, fullscreen));
        assertEquals(GLFW_KEY_F4, original.key());
    }

    @Test public void newOwnerRejectsTheOldRecommendationInsteadOfSwitchingTargets() {
        var original = expect(GLFW_KEY_F6);
        var owner = mapping("new", UNIVERSAL, GLFW_KEY_F6);
        var mappings = new KeyMapping[] {owner};
        assertFalse(original.stillValid(selector, mappings, screenshot, fullscreen));
        assertEquals(GLFW_KEY_F6, original.key());
        expect(GLFW_KEY_F4, mappings);
    }

    @Test public void liveContextIsRecheckedEvenWhenNoKeyBindingChanged() {
        var context = new IKeyConflictContext() {
            boolean active;
            @Override public boolean isActive() { return active; }
            @Override public boolean conflicts(IKeyConflictContext other) { return other == GUI; }
        };
        var mappings = new KeyMapping[] {mapping("dynamic", context, GLFW_KEY_F6)};
        var original = expect(GLFW_KEY_F6, mappings);
        context.active = true;
        assertFalse(original.stillValid(selector, mappings, screenshot, fullscreen));
        expect(GLFW_KEY_F4, mappings);
        context.active = false;
        expect(GLFW_KEY_F6, mappings);
    }

    @Test public void screenshotAndFullscreenReservationsAreRecheckedOutsideTheMappingList() {
        var mappings = new KeyMapping[] {selector};
        var before = expect(GLFW_KEY_F6, mappings);
        fullscreen.setKey(KEYSYM.getOrCreate(GLFW_KEY_F6));
        assertFalse(before.stillValid(selector, mappings, screenshot, fullscreen));
        var next = expect(GLFW_KEY_F4, mappings);
        screenshot.setKey(KEYSYM.getOrCreate(GLFW_KEY_F4));
        assertFalse(next.stillValid(selector, mappings, screenshot, fullscreen));
        expect(GLFW_KEY_F5, mappings);
    }

    @Test public void unrelatedAndModifiedBindingsDoNotCancelTheRecommendation() {
        var original = expect(GLFW_KEY_F6);
        var shifted = new KeyMapping("key.test.recommend.shift", UNIVERSAL, KeyModifier.SHIFT, KEYSYM,
                GLFW_KEY_F6, KeyMapping.CATEGORY_MISC);
        var unrelated = mapping("unrelated", UNIVERSAL, GLFW_KEY_F5);
        assertTrue(original.stillValid(selector, new KeyMapping[] {unrelated, shifted}, screenshot, fullscreen));
        expect(GLFW_KEY_F6, shifted, unrelated);
    }

    @Test public void proposingAndRecheckingDoNotChangeAnyBindingsOrArrayOrder() {
        selector.setKey(InputConstants.UNKNOWN);
        var owner = mapping("other", UNIVERSAL, GLFW_KEY_F6);
        var mappings = new KeyMapping[] {owner, selector, screenshot, fullscreen};
        var before = mappings.clone();
        expect(GLFW_KEY_F4, mappings);
        assertArrayEquals(before, mappings);
        assertTrue(selector.isUnbound());
        assertSame(KeyModifier.NONE, selector.getKeyModifier());
        for (var mapping : List.of(owner, screenshot, fullscreen)) {
            assertSame(mapping.getDefaultKey(), mapping.getKey());
        }
    }
}
