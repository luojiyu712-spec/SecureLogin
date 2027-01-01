package com.securelogin.client;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeX11;

/** Read only the Caps Lock state on the client thread. Never inspect or transform input. */
final class CapsLockIndicator {
    private final boolean password;
    private final BooleanSupplier reader;
    private boolean warning;

    CapsLockIndicator(String hintKey) {
        this(hintKey, CapsLockIndicator::readSystem);
    }

    CapsLockIndicator(String hintKey, BooleanSupplier reader) {
        this.reader = reader;
        password = switch (hintKey) {
            case "password", "current_password", "new_password", "confirm_password" -> true;
            default -> false;
        };
    }

    void update(boolean windowActive, boolean focused, boolean editable) {
        warning = false;
        if (!password || !windowActive || !focused || !editable) return;
        try {
            warning = reader.getAsBoolean();
        } catch (RuntimeException | LinkageError unavailable) {
            // Missing native support must not prevent typing or signing in.
        }
    }

    boolean warning() { return warning; }

    static boolean windowsToggle(short state) {
        // The high bit is the physical key state. Only the low bit is the toggle.
        return (state & 1) != 0;
    }

    private static boolean readSystem() {
        if (Platform.isWindows()) return windowsToggle(Windows.API.GetKeyState(0x14)); // VK_CAPITAL
        if (Platform.isMac()) return (Mac.API.CGEventSourceFlagsState(0) & 0x10000L) != 0; // AlphaShift
        if (Platform.isLinux() && X11Display.AVAILABLE) {
            long address = GLFWNativeX11.glfwGetX11Display();
            if (address == 0) return false;
            Pointer display = new Pointer(address);
            // Look up the named XKB indicator. The LED index varies across keyboard layouts.
            NativeLong atom = X11.API.XInternAtom(display, "Caps Lock", 1);
            if (atom.longValue() == 0) return false;
            var state = new IntByReference();
            return X11.API.XkbGetNamedIndicator(display, atom, null, state, null, null) != 0
                    && state.getValue() != 0;
        }
        return false;
    }

    // Keep platform libraries lazy. No keyboard hooks, GLFW mode changes or global callbacks.
    private interface Windows extends StdCallLibrary {
        Windows API = Native.load("user32", Windows.class, Map.of(Library.OPTION_OPEN_FLAGS, 0x800));
        short GetKeyState(int key);
    }

    private interface Mac extends Library {
        Mac API = Native.load("/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics", Mac.class);
        long CGEventSourceFlagsState(int source);
    }

    private static final class X11Display {
        static final boolean AVAILABLE = System.getenv("DISPLAY") != null
                && GLFW.getLibrary().getFunctionAddress("glfwGetX11Display") != 0;
    }

    private interface X11 extends Library {
        X11 API = Native.load("X11", X11.class);
        NativeLong XInternAtom(Pointer display, String name, int onlyIfExists);
        int XkbGetNamedIndicator(Pointer display, NativeLong name, Pointer index, IntByReference state,
                                 Pointer mapping, Pointer physical);
    }
}
