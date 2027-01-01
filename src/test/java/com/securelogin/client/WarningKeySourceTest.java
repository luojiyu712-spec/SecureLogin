package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import org.junit.Test;

import static com.mojang.blaze3d.platform.InputConstants.Type.*;
import static com.securelogin.client.WarningKeySource.modId;
import static net.minecraftforge.client.settings.KeyConflictContext.GUI;
import static net.minecraftforge.client.settings.KeyConflictContext.UNIVERSAL;
import static net.minecraftforge.client.settings.KeyModifier.*;
import static org.junit.Assert.*;
import static org.lwjgl.glfw.GLFW.*;

public class WarningKeySourceTest {
    private static final Predicate<String> LOADED = Set.of("example_mod2", "another", "minecraft")::contains;

    @Test public void knownActionNamespaceWorksInVanillaOrMatchingCategory() {
        assertEquals("example_mod2", modId("key.example_mod2.open", "key.categories.misc", LOADED));
        assertEquals("example_mod2", modId("key.example_mod2.open", "key.categories.example_mod2", LOADED));
        assertEquals("example_mod2", modId("key.example_mod2.open", "key.categories.example_mod2.tools", LOADED));
    }

    @Test public void categoryCanIdentifyAnOtherwiseUnknownAction() {
        assertEquals("another", modId("key.open", "key.categories.another", LOADED));
        assertEquals("another", modId("key.absent.open", "key.categories.another.tools", LOADED));
        assertEquals("another", modId("key.another.open", "key.categories.absent", LOADED));
    }

    @Test public void differentLoadedNamespacesAreAmbiguousAndNotCached() {
        var mods = new HashSet<>(Set.of("another"));
        String action = "key.example_mod2.use";
        String category = "key.categories.another.tools";
        assertEquals("another", modId(action, category, mods::contains));
        mods.add("example_mod2");
        assertNull(modId(action, category, mods::contains));
        mods.remove("another");
        assertEquals("example_mod2", modId(action, category, mods::contains));
        mods.clear();
        assertNull(modId(action, category, mods::contains));
    }

    @Test public void vanillaKeysAndCategoriesAreNotModAttributionEvidence() {
        for (String category : List.of("misc", "movement", "gameplay", "inventory", "multiplayer",
                "ui", "creative", "minecraft")) {
            assertNull(modId("key.jump", "key.categories." + category, id -> true));
        }
        assertNull(modId("key.minecraft.jump", "key.categories.minecraft", LOADED));
        assertNull(modId("key.screenshot", "key.categories.misc", LOADED));
    }

    @Test public void missingMalformedAndNonNamespaceTextDoesNotIdentifyAMod() {
        for (String action : List.of("", "key", "key.example_mod2", "key..open", "example_mod2.open",
                "prefix.key.example_mod2.open", "key.absent.example_mod2", "key.example_mod2x.open")) {
            assertNull(modId(action, "key.categories.misc", LOADED));
        }
        for (String category : List.of("", "key.categories", "categories.another",
                "prefix.key.categories.another", "key.categories.absent.another")) {
            assertNull(modId("key.jump", category, LOADED));
        }
    }

    @Test public void unavailableMetadataAndFailingLoadedPredicateGiveNoAttribution() {
        assertNull(modId(null, null, LOADED));
        assertNull(modId(null, "key.categories.misc", LOADED));
        assertNull(modId("key.jump", null, LOADED));
        assertNull(modId("key.another.open", "key.categories.another", null));
        assertNull(modId("key.another.open", "key.categories.another", id -> {
            throw new IllegalStateException("mod list unavailable");
        }));
    }

    private static final class Binding extends KeyMapping {
        private KeyModifier modifier;

        Binding(String name, IKeyConflictContext context, int key) {
            super("key.testsource." + name, context, KEYSYM, key, KeyMapping.CATEGORY_MISC);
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

    private final Binding selector = new Binding("selector", GUI, GLFW_KEY_F6);
    private final Binding screenshot = new Binding("shot", UNIVERSAL, GLFW_KEY_F2);
    private final Binding fullscreen = new Binding("full", UNIVERSAL, GLFW_KEY_F11);
    private final InputConstants.Key target = KEYSYM.getOrCreate(GLFW_KEY_F8);

    private WarningKeyConflict find(KeyModifier modifier, KeyMapping... mappings) {
        return WarningKeyConflict.find(selector, target, modifier, mappings, screenshot, fullscreen);
    }

    private static void expect(WarningKeyConflict result, KeyMapping first, int others) {
        assertNotNull(result);
        assertSame(first, result.first());
        assertEquals(others, result.others());
    }

    @Test public void reservedActionsComeFirstAndAreNotCountedAgainInTheArray() {
        var first = new Binding("first", UNIVERSAL, GLFW_KEY_F8);
        var second = new Binding("second", UNIVERSAL, GLFW_KEY_F8);
        var mappings = new KeyMapping[] {second, fullscreen, selector, screenshot, first, null};
        var before = mappings.clone();
        screenshot.bind(target, NONE);
        fullscreen.bind(target, NONE);
        expect(find(NONE, mappings), screenshot, 3);
        screenshot.bind(target, SHIFT);
        expect(find(NONE, mappings), fullscreen, 2);
        fullscreen.bind(target, ALT);
        expect(find(NONE, mappings), second, 1);
        expect(find(NONE, first, second), first, 1);
        assertArrayEquals(before, mappings);
    }

    @Test public void globalActionsReserveOnlyTheirExactChordEvenOutsideGuiAndArray() {
        var context = new Context();
        context.active = context.overlaps = false;
        screenshot.setKeyConflictContext(context);
        fullscreen.setKeyConflictContext(context);
        screenshot.bind(target, CONTROL);
        fullscreen.bind(target, SHIFT);
        expect(find(CONTROL), screenshot, 0);
        expect(find(SHIFT), fullscreen, 0);
        assertNull(find(NONE, screenshot, fullscreen));
        fullscreen.bind(target, CONTROL);
        expect(find(CONTROL, fullscreen, screenshot), screenshot, 1);
    }

    @Test public void unboundTargetsAndSelectorItselfNeverConflict() {
        selector.bind(target, NONE);
        assertNull(find(NONE, selector, null));
        screenshot.bind(InputConstants.UNKNOWN, NONE);
        fullscreen.bind(InputConstants.UNKNOWN, NONE);
        var unbound = new Binding("unbound", UNIVERSAL, GLFW_KEY_UNKNOWN);
        assertNull(WarningKeyConflict.find(selector, InputConstants.UNKNOWN, NONE,
                new KeyMapping[] {unbound, selector}, screenshot, fullscreen));
    }

    @Test public void onlyTheSameKeyTypeAndModifierMatch() {
        var owner = new Binding("owner", UNIVERSAL, GLFW_KEY_F8);
        for (var modifier : List.of(NONE, SHIFT, CONTROL, ALT)) {
            owner.bind(SCANCODE.getOrCreate(GLFW_KEY_F8), modifier);
            assertNull(find(modifier, owner));
            owner.bind(target, modifier);
            for (var requested : List.of(NONE, SHIFT, CONTROL, ALT)) {
                if (requested == modifier) expect(find(requested, owner), owner, 0);
                else assertNull(find(requested, owner));
            }
        }
    }

    @Test public void changingContextUpdatesFirstActionAndCountOnEachLookup() {
        var context = new Context();
        var dynamic = new Binding("dynamic", context, GLFW_KEY_F8);
        var always = new Binding("always", UNIVERSAL, GLFW_KEY_F8);
        expect(find(NONE, dynamic, always), dynamic, 1);
        context.active = false;
        expect(find(NONE, dynamic, always), always, 0);
        context.active = true;
        context.overlaps = false;
        expect(find(NONE, dynamic, always), always, 0);
        context.overlaps = true;
        expect(find(NONE, dynamic, always), dynamic, 1);
    }

    @Test public void brokenContextPreservesTheConflictAndLaterMatchingActions() {
        var broken = new Binding("broken", new Context() {
            @Override public boolean isActive() { throw new IllegalStateException("unavailable"); }
        }, GLFW_KEY_F8);
        var other = new Binding("valid", UNIVERSAL, GLFW_KEY_F8);
        expect(find(NONE, broken, other), broken, 1);
        broken.bind(target, SHIFT);
        expect(find(NONE, broken, other), other, 0);
    }

    @Test public void reportedConflictsAgreeWithUndoForEveryOwnerCombination() {
        var history = new WarningKeyUndo();
        var owner = new Binding("third", UNIVERSAL, GLFW_KEY_F8);
        var mappings = new KeyMapping[] {selector, owner, fullscreen, screenshot};
        for (var key : List.of(target, KEYSYM.getOrCreate(GLFW_KEY_ENTER), SCANCODE.getOrCreate(GLFW_KEY_F8),
                MOUSE.getOrCreate(GLFW_MOUSE_BUTTON_1), InputConstants.UNKNOWN)) {
            for (var modifier : List.of(NONE, SHIFT, CONTROL, ALT)) {
                if (key.equals(InputConstants.UNKNOWN) && modifier != NONE) continue;
                var change = new WarningKeyRecommendation(selector, key, modifier, GLFW_KEY_F6);
                history.remember(change);
                for (int mask = 0; mask < 8; mask++) {
                    var different = modifier == SHIFT ? NONE : SHIFT;
                    screenshot.bind(key, (mask & 1) != 0 ? modifier : different);
                    fullscreen.bind(key, (mask & 2) != 0 ? modifier : different);
                    owner.bind(key, (mask & 4) != 0 ? modifier : different);
                    var result = WarningKeyConflict.find(selector, key, modifier, mappings, screenshot, fullscreen);
                    boolean free = key.equals(InputConstants.UNKNOWN) || mask == 0;
                    assertEquals(free, history.canRestore(change, selector, mappings, screenshot, fullscreen));
                    if (free) assertNull(result);
                    else expect(result, (mask & 1) != 0 ? screenshot : (mask & 2) != 0 ? fullscreen : owner,
                            Integer.bitCount(mask) - 1);
                }
            }
        }
    }
}
