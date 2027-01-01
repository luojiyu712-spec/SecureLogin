package com.securelogin.client;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.glfw.GLFWNativeWin32;
import org.lwjgl.system.MemoryUtil;

final class RecoveryCodeCopy {
    private static final RecoveryClipboard CLIPBOARD = new RecoveryClipboard(RecoveryCodeCopy::write, System::nanoTime);

    static long copy(List<String> codes) {
        if (!CredentialInput.validCodes(codes)) return 0;
        String warning = Component.translatable("securelogin.codes_clipboard_warning").getString();
        return CLIPBOARD.copy(format(warning, codes));
    }

    static int secondsLeft(long ticket) { return CLIPBOARD.secondsLeft(ticket); }
    static void tick() { CLIPBOARD.tick(); }
    static void shutdown() { CLIPBOARD.shutdown(); }

    static String format(String warning, List<String> codes) {
        return warning + "\n\n" + String.join("\n", codes);
    }

    private static RecoveryClipboard.Receipt write(String text) {
        long window = Minecraft.getInstance().getWindow().getWindow();
        if (java.io.File.separatorChar == '\\')
            return WindowsRecoveryClipboard.write(GLFWNativeWin32.glfwGetWin32Window(window), text);
        var bytes = MemoryUtil.memUTF8(text);
        try {
            GLFW.glfwSetClipboardString(window, bytes);
        } finally {
            MemoryUtil.memSet(MemoryUtil.memAddress(bytes), 0, bytes.capacity());
            MemoryUtil.memFree(bytes);
        }
        if (!text.equals(GLFW.glfwGetClipboardString(window))) return null;
        // GLFW has no cross-platform ownership token. Retain only a fingerprint.
        int length = text.length();
        byte[] fingerprint = digest(text);
        return () -> {
            String current = Minecraft.getInstance().keyboardHandler.getClipboard();
            if (current == null || current.isEmpty()) return false;
            if (!matches(current, length, fingerprint)) return true;
            // KeyboardHandler.setClipboard ignores the empty string in 1.20.1.
            GLFW.glfwSetClipboardString(window, "");
            return !matches(Minecraft.getInstance().keyboardHandler.getClipboard(), length, fingerprint);
        };
    }

    private static boolean matches(String text, int length, byte[] fingerprint) {
        return text != null && text.length() == length && MessageDigest.isEqual(fingerprint, digest(text));
    }

    private static byte[] digest(String text) {
        byte[] data = text.getBytes(StandardCharsets.UTF_8);
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        } finally {
            java.util.Arrays.fill(data, (byte) 0);
        }
    }

    private RecoveryCodeCopy() {}
}
