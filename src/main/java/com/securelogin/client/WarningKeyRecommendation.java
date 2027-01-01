package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.settings.KeyModifier;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/** The exact change shown for confirmation. Never substitute a different key on acceptance. */
record WarningKeyRecommendation(KeyMapping binding, InputConstants.Key original, KeyModifier modifier, int key) {
    static WarningKeyRecommendation propose(KeyMapping selector, KeyMapping[] mappings,
                                             KeyMapping screenshot, KeyMapping fullscreen) {
        int key = preferred(WarningKeyConflict.choices(selector, mappings, screenshot, fullscreen));
        if (key == GLFW.GLFW_KEY_UNKNOWN) return null;
        return new WarningKeyRecommendation(selector, selector.getKey(), selector.getKeyModifier(), key);
    }

    static int preferred(List<Integer> available) {
        if (available.isEmpty()) return GLFW.GLFW_KEY_UNKNOWN;
        return available.contains(CodeWarningShortcut.DEFAULT_KEY) ? CodeWarningShortcut.DEFAULT_KEY : available.get(0);
    }

    WarningKeyConflict conflict(KeyMapping[] mappings, KeyMapping screenshot, KeyMapping fullscreen) {
        return WarningKeyConflict.find(binding, original, modifier, mappings, screenshot, fullscreen);
    }

    boolean unsupportedOriginal() {
        return !original.equals(InputConstants.UNKNOWN)
                && (modifier != KeyModifier.NONE || original.getType() != InputConstants.Type.KEYSYM
                || !CodeWarningShortcut.supported(original.getValue()));
    }

    boolean stillValid(KeyMapping selector, KeyMapping[] mappings, KeyMapping screenshot, KeyMapping fullscreen) {
        return binding == selector && original.equals(selector.getKey()) && modifier == selector.getKeyModifier()
                && WarningKeyConflict.choices(selector, mappings, screenshot, fullscreen).contains(key);
    }
}
