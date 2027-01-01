package com.securelogin.client;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.Component;
import net.minecraftforge.fml.ModList;

import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Display-only attribution. A Forge key mapping does not record the mod that registered it. */
final class WarningKeySource {
    private static final Set<String> RESERVED = Set.of("minecraft", "categories", "misc", "movement",
            "gameplay", "inventory", "multiplayer", "ui", "creative");
    private static final Pattern ACTION = Pattern.compile("key\\.([a-z][a-z0-9_]{1,63})\\..+");
    private static final Pattern CATEGORY = Pattern.compile("key\\.categories\\.([a-z][a-z0-9_]{1,63})(?:\\..+)?");

    private static String namespace(String translation, Pattern pattern, Predicate<String> loaded) {
        if (translation == null) return null;
        var match = pattern.matcher(translation);
        if (!match.matches()) return null;
        String id = match.group(1);
        return !RESERVED.contains(id) && loaded.test(id) ? id : null;
    }

    static String modId(String action, String category, Predicate<String> loaded) {
        if (loaded == null) return null;
        try {
            String fromAction = namespace(action, ACTION, loaded);
            String fromCategory = namespace(category, CATEGORY, loaded);
            if (fromAction == null) return fromCategory;
            return fromCategory == null || fromAction.equals(fromCategory) ? fromAction : null;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private static boolean vanilla(KeyMapping key, Options o) {
        // A mod can reuse a vanilla translation key or category. Compare the actual objects.
        for (var slot : o.keyHotbarSlots) if (key == slot) return true;
        return key == o.keyScreenshot || key == o.keyFullscreen || key == o.keyTogglePerspective
                || key == o.keyUp || key == o.keyDown || key == o.keyLeft || key == o.keyRight
                || key == o.keyJump || key == o.keyShift || key == o.keySprint || key == o.keyInventory
                || key == o.keySwapOffhand || key == o.keyDrop || key == o.keyUse || key == o.keyAttack
                || key == o.keyPickItem || key == o.keyChat || key == o.keyPlayerList || key == o.keyCommand
                || key == o.keySocialInteractions || key == o.keySmoothCamera || key == o.keySpectatorOutlines
                || key == o.keyAdvancements || key == o.keySaveHotbarActivator || key == o.keyLoadHotbarActivator;
    }

    static Component source(KeyMapping key) {
        if (vanilla(key, Minecraft.getInstance().options)) return Component.translatable("securelogin.source_game");
        String category = key.getCategory();
        var mods = ModList.get();
        if (mods != null) {
            String id = modId(key.getName(), category, mods::isLoaded);
            if (id != null) {
                var name = mods.getModContainerById(id).map(mod -> mod.getModInfo().getDisplayName()).orElse(id);
                return Component.translatable("securelogin.source_mod", name);
            }
        }
        if (category != null && I18n.exists(category)) {
            return Component.translatable("securelogin.source_category", Component.translatable(category));
        }
        return Component.translatable("securelogin.source_unknown");
    }

    static Component details(WarningKeyConflict conflict) {
        var first = conflict.first();
        var action = Component.translatable(first.getName());
        var key = WarningKeyHint.displayName(conflict.key(), conflict.modifier());
        var line = conflict.others() == 0
                ? Component.translatable("securelogin.owner_action", action, key)
                : Component.translatable("securelogin.owner_more", action, conflict.others(), key);
        return line.append("\n").append(source(first));
    }

    private WarningKeySource() {}
}
