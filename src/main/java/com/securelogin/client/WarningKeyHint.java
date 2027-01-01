package com.securelogin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.settings.KeyModifier;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/** A snapshot for the tooltip only. Click and confirmation still check the live bindings. */
record WarningKeyHint(Kind kind, InputConstants.Key target, KeyModifier modifier, WarningKeyConflict conflict) {
    enum Kind { SUGGEST, NO_CHOICE, NO_HISTORY, RESTORE, UNBIND, UNSUPPORTED, BUSY }

    WarningKeyHint(Kind kind, InputConstants.Key target, KeyModifier modifier) {
        this(kind, target, modifier, null);
    }

    static WarningKeyHint suggestion(List<Integer> choices) {
        return suggestion(choices, null);
    }

    static WarningKeyHint suggestion(List<Integer> choices, WarningKeyConflict conflict) {
        int key = WarningKeyRecommendation.preferred(choices);
        return key == GLFW.GLFW_KEY_UNKNOWN
                ? new WarningKeyHint(Kind.NO_CHOICE, InputConstants.UNKNOWN, KeyModifier.NONE, conflict)
                : new WarningKeyHint(Kind.SUGGEST, InputConstants.Type.KEYSYM.getOrCreate(key), KeyModifier.NONE, conflict);
    }

    static WarningKeyHint undo(WarningKeyUndo history, KeyMapping selector, KeyMapping[] mappings,
                               KeyMapping screenshot, KeyMapping fullscreen) {
        var change = history.current(selector);
        if (change == null) return new WarningKeyHint(Kind.NO_HISTORY, InputConstants.UNKNOWN, KeyModifier.NONE);
        var conflict = change.conflict(mappings, screenshot, fullscreen);
        Kind kind;
        if (conflict != null) kind = Kind.BUSY;
        else if (change.original().equals(InputConstants.UNKNOWN)) kind = Kind.UNBIND;
        else if (change.unsupportedOriginal()) kind = Kind.UNSUPPORTED;
        else kind = Kind.RESTORE;
        return new WarningKeyHint(kind, change.original(), change.modifier(), conflict);
    }

    static Component displayName(InputConstants.Key key, KeyModifier modifier) {
        return modifier.getCombinedName(key, key::getDisplayName);
    }

    Component message() {
        var hint = switch (kind) {
            case SUGGEST -> Component.translatable("securelogin.hint_suggest", target.getDisplayName());
            case NO_CHOICE -> Component.translatable("securelogin.hint_no_choice");
            case NO_HISTORY -> Component.translatable("securelogin.hint_no_history");
            case RESTORE -> Component.translatable("securelogin.hint_restore", displayName(target, modifier));
            case UNBIND -> Component.translatable("securelogin.hint_unbind");
            case UNSUPPORTED -> Component.translatable("securelogin.hint_unsupported", displayName(target, modifier));
            case BUSY -> Component.translatable("securelogin.hint_busy", displayName(target, modifier));
        };
        if (conflict != null) hint.append("\n").append(WarningKeySource.details(conflict));
        return hint;
    }
}
