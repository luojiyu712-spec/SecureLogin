package com.securelogin.client;

import net.minecraft.Util;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.controls.KeyBindsList;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

/** A short-lived marker on the original controls list. Never selects a key for editing. */
record WarningKeyLocator(WarningKeyConflict target, int index, KeyBindsList.KeyEntry row, int left, long started) {
    private static final int ROW_HEIGHT = 20;
    private static final int COLOR = 0xFFFFCC55;
    private static final Field MAPPING = mappingField();

    private static Field mappingField() {
        // In 1.20.1 KeyEntry keeps the binding private. Its field name changes in production.
        // Only accept a unique instance field of the exact type, otherwise keep the old tooltip.
        try {
            Field found = null;
            for (var field : KeyBindsList.KeyEntry.class.getDeclaredFields()) {
                if (field.getType() != KeyMapping.class || Modifier.isStatic(field.getModifiers())) continue;
                if (found != null) return null;
                found = field;
            }
            return found != null && found.trySetAccessible() ? found : null;
        } catch (SecurityException unavailable) {
            return null;
        }
    }

    static int findRow(KeyBindsList list, KeyMapping target) {
        if (MAPPING == null) return -1;
        var rows = list.children();
        try {
            for (int i = 0; i < rows.size(); i++) {
                var entry = rows.get(i);
                if (entry instanceof KeyBindsList.KeyEntry && MAPPING.get(entry) == target) return i;
            }
        } catch (IllegalAccessException unavailable) {
            return -1;
        }
        return -1;
    }

    private static boolean sameTarget(WarningKeyConflict previous, WarningKeyConflict live) {
        return previous != null && live != null && previous.first() == live.first()
                && previous.key().equals(live.key()) && previous.modifier() == live.modifier();
    }

    static boolean canLocate(WarningKeyConflict displayed, WarningKeyConflict live, int button, boolean recording) {
        return !recording && button == GLFW.GLFW_MOUSE_BUTTON_LEFT && sameTarget(displayed, live);
    }

    static boolean highlighted(WarningKeyConflict target, WarningKeyConflict live, boolean recording, long elapsedMs) {
        return !recording && elapsedMs >= 0 && elapsedMs < 3000 && sameTarget(target, live);
    }

    // Vanilla KeyBindsList has a four-pixel inset and truncates fractional scroll offsets.
    static int rowTop(int index, int top, double scroll) {
        return top + 4 + index * ROW_HEIGHT - (int) scroll;
    }

    static int scrollFor(int index, int top, int bottom, int maxScroll) {
        int center = rowTop(index, top, 0) + (ROW_HEIGHT - 1) / 2;
        return Math.max(0, Math.min(maxScroll, center - (top + bottom) / 2));
    }

    static int frameLeft(int rowLeft, int widestName) {
        // Vanilla aligns every name to the longest translated label. Keep a clipped label
        // clear of the vertical stroke by letting that stroke fall outside the viewport.
        int labelLeft = rowLeft + 90 - widestName;
        return Math.max(-1, Math.min(Math.max(3, rowLeft - 60), labelLeft - 6));
    }

    static WarningKeyLocator locate(KeyBindsList list, WarningKeyConflict conflict) {
        int index = findRow(list, conflict.first());
        if (index < 0) return null;
        var row = (KeyBindsList.KeyEntry) list.children().get(index);
        var client = Minecraft.getInstance();
        int widest = 0;
        for (var mapping : client.options.keyMappings) {
            if (mapping != null) widest = Math.max(widest, client.font.width(Component.translatable(mapping.getName())));
        }
        list.setScrollAmount(scrollFor(index, list.getTop(), list.getBottom(), list.getMaxScroll()));
        return new WarningKeyLocator(conflict, index, row, frameLeft(list.getRowLeft(), widest), Util.getMillis());
    }

    boolean draw(GuiGraphics graphics, KeyBindsList list, int width, WarningKeyConflict live, boolean recording) {
        if (!highlighted(target, live, recording, Util.getMillis() - started)
                || index >= list.children().size() || list.children().get(index) != row) return false;
        int y = rowTop(index, list.getTop(), list.getScrollAmount());
        if (y + ROW_HEIGHT <= list.getTop() || y >= list.getBottom()) return true;
        int right = Math.min(width - 3, list.getRowLeft() + 264);
        graphics.enableScissor(0, list.getTop(), width, list.getBottom());
        try {
            graphics.renderOutline(left, y, right - left, ROW_HEIGHT, COLOR);
        } finally {
            graphics.disableScissor();
        }
        return true;
    }
}
