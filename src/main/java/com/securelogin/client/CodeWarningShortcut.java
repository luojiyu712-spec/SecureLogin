package com.securelogin.client;

import org.lwjgl.glfw.GLFW;

/** Keep text entry, editing, navigation and the game's reserved function keys available. */
final class CodeWarningShortcut {
    static final int DEFAULT_KEY = GLFW.GLFW_KEY_F6;

    private CodeWarningShortcut() {}

    static boolean supported(int key) {
        return (key >= GLFW.GLFW_KEY_F4 && key <= GLFW.GLFW_KEY_F10) || key == GLFW.GLFW_KEY_F12;
    }

    static boolean matches(int boundKey, int key, int modifiers) {
        return key == boundKey && supported(boundKey)
                && (modifiers & ~(GLFW.GLFW_MOD_CAPS_LOCK | GLFW.GLFW_MOD_NUM_LOCK)) == 0;
    }
}
