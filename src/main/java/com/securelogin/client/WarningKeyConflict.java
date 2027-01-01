package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.IKeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/** The first competing action and the number of other actions on the same binding. */
record WarningKeyConflict(KeyMapping first, int others, InputConstants.Key key, KeyModifier modifier) {
    static WarningKeyConflict find(KeyMapping selector, KeyMapping[] mappings) {
        if (selector.isUnbound() || selector.getKeyModifier() != KeyModifier.NONE) return null;
        return find(selector, selector.getKey(), KeyModifier.NONE, mappings, null, null);
    }

    static WarningKeyConflict find(KeyMapping selector, InputConstants.Key key, KeyModifier modifier,
                                   KeyMapping[] mappings, KeyMapping screenshot, KeyMapping fullscreen) {
        if (key.equals(InputConstants.UNKNOWN)) return null;
        // These two actions run before the current screen handles input. Count them once.
        KeyMapping first = null;
        int count = 0;
        if (screenshot != selector && matches(screenshot, key, modifier)) {
            first = screenshot;
            count++;
        }
        if (fullscreen != selector && fullscreen != screenshot && matches(fullscreen, key, modifier)) {
            if (first == null) first = fullscreen;
            count++;
        }
        var scope = selector.getKeyConflictContext();
        for (var candidate : mappings) {
            if (candidate == selector || candidate == screenshot || candidate == fullscreen) continue;
            // Only query mod-defined contexts for bindings on this particular key.
            if (!matches(candidate, key, modifier) || !overlaps(scope, candidate)) continue;
            if (first == null) first = candidate;
            count++;
        }
        return first == null ? null : new WarningKeyConflict(first, count - 1, key, modifier);
    }

    private static boolean matches(KeyMapping mapping, InputConstants.Key key, KeyModifier modifier) {
        return mapping != null && key.equals(mapping.getKey()) && modifier == mapping.getKeyModifier();
    }

    static boolean overlaps(IKeyConflictContext scope, KeyMapping candidate) {
        try {
            // In Forge 47.4.0 KeyMapping.same falls back to key equality for disjoint contexts.
            var other = candidate.getKeyConflictContext();
            return (scope.conflicts(other) || other.conflicts(scope)) && other.isActive();
        } catch (RuntimeException brokenContext) {
            // A key of uncertain availability is neither claimed nor recommended.
            return true;
        }
    }

    static int plainKey(KeyMapping mapping) {
        if (mapping == null || mapping.getKeyModifier() != KeyModifier.NONE) return GLFW.GLFW_KEY_UNKNOWN;
        var key = mapping.getKey();
        return key.getType() == InputConstants.Type.KEYSYM ? key.getValue() : GLFW.GLFW_KEY_UNKNOWN;
    }

    /** One read-only pass on demand. Never rebind the selector to probe another key. */
    static List<Integer> alternatives(KeyMapping selector, KeyMapping[] mappings,
                                      KeyMapping screenshot, KeyMapping fullscreen) {
        if (!CodeWarningShortcut.supported(plainKey(selector))) return List.of();
        return choices(selector, mappings, screenshot, fullscreen);
    }

    // In Controls, allow a player to repair even a cleared or unsupported binding.
    static List<Integer> choices(KeyMapping selector, KeyMapping[] mappings,
                                 KeyMapping screenshot, KeyMapping fullscreen) {
        int current = plainKey(selector);
        int capture = plainKey(screenshot);
        int toggle = plainKey(fullscreen);
        var available = new ArrayList<Integer>(8);
        for (int key = GLFW.GLFW_KEY_F4; key <= GLFW.GLFW_KEY_F12; key++) {
            if (CodeWarningShortcut.supported(key) && key != current && key != capture && key != toggle) {
                available.add(key);
            }
        }
        var scope = selector.getKeyConflictContext();
        for (var candidate : mappings) {
            if (available.isEmpty()) break;
            int key = plainKey(candidate);
            if (CodeWarningShortcut.supported(key) && available.contains(key) && overlaps(scope, candidate)) {
                available.remove(Integer.valueOf(key));
            }
        }
        return List.copyOf(available);
    }
}
