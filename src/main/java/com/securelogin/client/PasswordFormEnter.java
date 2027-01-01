package com.securelogin.client;

/** Choose a required field without receiving any credential text. */
final class PasswordFormEnter {
    static final int IGNORE = -2;
    static final int SUBMIT = -1;

    private PasswordFormEnter() {}

    static boolean isEnter(int key) {
        return key == 257 || key == 335; // GLFW Enter and keypad Enter
    }

    static int target(int focused, boolean... pending) {
        if (pending.length < 2 || focused < 0 || focused >= pending.length) return IGNORE;
        // Start at the current field so holding Enter cannot skip an empty field.
        for (int offset = 0; offset < pending.length; offset++) {
            int next = (focused + offset) % pending.length;
            if (pending[next]) return next;
        }
        return SUBMIT;
    }
}
