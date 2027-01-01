package com.securelogin.client;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.BaseTSD.SIZE_T;
import com.sun.jna.win32.StdCallLibrary;
import java.util.Map;

/** Windows only. Both the ownership check and the clear run under OpenClipboard. */
final class WindowsRecoveryClipboard {
    private static final Map<String, Integer> SYSTEM32 = Map.of(Library.OPTION_OPEN_FLAGS, 0x800);
    private static final int CF_UNICODETEXT = 13;
    private static final int GMEM_MOVEABLE = 2;
    private static final int GMEM_ZEROINIT = 0x40;

    private interface User extends StdCallLibrary {
        User API = Native.load("user32", User.class, SYSTEM32);
        boolean OpenClipboard(Pointer window);
        boolean CloseClipboard();
        boolean EmptyClipboard();
        int RegisterClipboardFormatW(WString name);
        Pointer SetClipboardData(int format, Pointer data);
        Pointer GetClipboardOwner();
        int GetClipboardSequenceNumber();
    }

    private interface Kernel extends StdCallLibrary {
        Kernel API = Native.load("kernel32", Kernel.class, SYSTEM32);
        Pointer GlobalAlloc(int flags, SIZE_T bytes);
        Pointer GlobalFree(Pointer handle);
        Pointer GlobalLock(Pointer handle);
        boolean GlobalUnlock(Pointer handle);
    }

    // Ownership of a movable HGLOBAL transfers to the OS on successful SetClipboardData.
    private static final class Block implements AutoCloseable {
        private Pointer handle;
        private final int size;

        Block(int size) {
            this.size = size;
            handle = Kernel.API.GlobalAlloc(GMEM_MOVEABLE | GMEM_ZEROINIT, new SIZE_T(size));
            if (handle == null) throw new IllegalStateException("Clipboard allocation failed");
        }

        void fill(String value) {
            Pointer address = Kernel.API.GlobalLock(handle);
            if (address == null) throw new IllegalStateException("Clipboard allocation unavailable");
            try {
                if (value == null) address.setInt(0, 1);
                else address.setWideString(0, value);
            } finally {
                Kernel.API.GlobalUnlock(handle);
            }
        }

        boolean publish(int format) {
            if (User.API.SetClipboardData(format, handle) == null) return false;
            handle = null;
            return true;
        }

        @Override public void close() {
            if (handle == null) return;
            try {
                Pointer address = Kernel.API.GlobalLock(handle);
                if (address != null) {
                    try { address.clear(size); }
                    finally { Kernel.API.GlobalUnlock(handle); }
                }
            } finally {
                Kernel.API.GlobalFree(handle);
            }
        }
    }

    static RecoveryClipboard.Receipt write(long hwnd, String text) {
        if (hwnd == 0) return null;
        Pointer window = new Pointer(hwnd);
        int exclusion = User.API.RegisterClipboardFormatW(new WString("ExcludeClipboardContentFromMonitorProcessing"));
        if (exclusion == 0) return null;
        try (var marker = new Block(4); var content = new Block((text.length() + 1) * Native.WCHAR_SIZE)) {
            marker.fill(null);
            content.fill(text);
            if (!User.API.OpenClipboard(window)) return null;
            try {
                if (!User.API.EmptyClipboard() || !marker.publish(exclusion) || !content.publish(CF_UNICODETEXT))
                    return null;
                int sequence = User.API.GetClipboardSequenceNumber();
                if (sequence == 0) {
                    User.API.EmptyClipboard();
                    return null;
                }
                return () -> clear(window, sequence);
            } finally {
                User.API.CloseClipboard();
            }
        }
    }

    private static boolean clear(Pointer window, int sequence) {
        if (!User.API.OpenClipboard(window)) return false;
        try {
            int current = User.API.GetClipboardSequenceNumber();
            if (current == 0) return false;
            if (current != sequence || !window.equals(User.API.GetClipboardOwner()))
                return true;
            return User.API.EmptyClipboard();
        } finally {
            User.API.CloseClipboard();
        }
    }

    private WindowsRecoveryClipboard() {}
}
