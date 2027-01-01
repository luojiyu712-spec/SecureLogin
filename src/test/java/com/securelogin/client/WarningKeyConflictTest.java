package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import org.junit.Test;

import static com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM;
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F6;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_F8;

public class WarningKeyConflictTest {
    // GUI.isActive() needs a running Minecraft window. Only candidates need live state here.
    private static class Context implements IKeyConflictContext {
        boolean active = true;
        boolean overlapsGui = true;

        @Override public boolean isActive() { return active; }
        @Override public boolean conflicts(IKeyConflictContext other) {
            return overlapsGui && other == GUI;
        }
    }

    private static KeyMapping mapping(String name, IKeyConflictContext context, int key) {
        return new KeyMapping("key.test." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
    }

    private final KeyMapping selector = mapping("selector", GUI, GLFW_KEY_F6);

    private WarningKeyConflict find(KeyMapping... mappings) {
        return WarningKeyConflict.find(selector, mappings);
    }

    private static void expect(WarningKeyConflict result, KeyMapping first, int others) {
        assertNotNull(result);
        assertSame(first, result.first());
        assertEquals(others, result.others());
    }

    @Test public void emptyListAndSelectorItselfNeverConflict() {
        assertNull(find());
        assertNull(find(selector));
    }

    @Test public void activeUniversalBindingConflictsWithGuiShortcut() {
        var global = mapping("global", UNIVERSAL, GLFW_KEY_F6);
        expect(find(selector, global), global, 0);
    }

    @Test public void firstAndOthersReflectOnlyConflictsInCurrentArrayOrder() {
        var a = mapping("first", new Context(), GLFW_KEY_F6);
        var b = mapping("second", UNIVERSAL, GLFW_KEY_F6);
        var c = mapping("third", new Context(), GLFW_KEY_F6);
        var unrelated = mapping("other", UNIVERSAL, GLFW_KEY_F8);
        expect(find(unrelated, a, selector, b, c), a, 2);
        expect(find(c, unrelated, b, selector), c, 1);
    }

    @Test public void unboundDifferentAndModifiedKeysDoNotClaimPlainF6() {
        var unbound = new KeyMapping("key.test.unbound", UNIVERSAL, InputConstants.UNKNOWN, KeyMapping.CATEGORY_MISC);
        var other = mapping("different", UNIVERSAL, GLFW_KEY_F8);
        var shifted = new KeyMapping("key.test.shift", UNIVERSAL, KeyModifier.SHIFT,
                KEYSYM, GLFW_KEY_F6, KeyMapping.CATEGORY_MISC);
        var scan = new KeyMapping("key.test.scan", UNIVERSAL, InputConstants.Type.SCANCODE,
                GLFW_KEY_F6, KeyMapping.CATEGORY_MISC);
        assertNull(find(selector, unbound, other, shifted, scan));
    }

    @Test public void changingEitherBindingRecomputesTheConflict() {
        var other = mapping("rebind", UNIVERSAL, GLFW_KEY_F8);
        assertNull(find(other));
        selector.setKey(KEYSYM.getOrCreate(GLFW_KEY_F8));
        expect(find(other), other, 0);
        other.setKey(InputConstants.UNKNOWN);
        assertNull(find(other));
        other.setKey(KEYSYM.getOrCreate(GLFW_KEY_F6));
        assertNull(find(other));
        selector.setKey(selector.getDefaultKey());
        expect(find(other), other, 0);
    }

    @Test public void onlyThePlainBindingConflictsWhenAModifiedBindingSharesItsKey() {
        var other = mapping("modifier", UNIVERSAL, GLFW_KEY_F6);
        var modified = new KeyMapping("key.test.alt", UNIVERSAL, KeyModifier.ALT,
                KEYSYM, GLFW_KEY_F6, KeyMapping.CATEGORY_MISC);
        expect(find(modified, other), other, 0);
        other.setKey(InputConstants.UNKNOWN);
        assertNull(find(modified, other));
        other.setKey(other.getDefaultKey());
        expect(find(modified, other), other, 0);
    }

    @Test public void activeStateIsCheckedAgainForTheSameMapping() {
        var context = new Context();
        var candidate = mapping("dynamic", context, GLFW_KEY_F6);
        context.active = false;
        assertNull(find(candidate));
        context.active = true;
        expect(find(candidate), candidate, 0);
        context.active = false;
        assertNull(find(candidate));
    }

    @Test public void candidateMustShareTheGuiContextEvenWhenActive() {
        var context = new Context();
        var candidate = mapping("overlap", context, GLFW_KEY_F6);
        context.overlapsGui = false;
        assertNull(find(candidate));
        context.overlapsGui = true;
        expect(find(candidate), candidate, 0);
    }

    @Test public void failingActivityCheckSuspendsOnlyTheMatchingShortcut() {
        var context = new Context() {
            @Override public boolean isActive() { throw new IllegalStateException("activity unavailable"); }
        };
        var candidate = mapping("activity", context, GLFW_KEY_F6);
        expect(find(candidate), candidate, 0);
        candidate.setKey(KEYSYM.getOrCreate(GLFW_KEY_F8));
        assertNull(find(candidate));
    }

    @Test public void failingConflictCheckDoesNotHideOtherMatches() {
        var context = new Context() {
            @Override public boolean conflicts(IKeyConflictContext other) {
                throw new IllegalStateException("context unavailable");
            }
        };
        var candidate = mapping("broken", context, GLFW_KEY_F6);
        var global = mapping("remaining", UNIVERSAL, GLFW_KEY_F6);
        expect(find(candidate, global), candidate, 1);
    }
}
