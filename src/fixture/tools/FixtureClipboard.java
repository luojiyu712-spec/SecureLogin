package com.securelogin.client;

import java.util.List;
import net.minecraft.network.chat.Component;

/** Test client only. All actions run on the client thread. */
public final class FixtureClipboard {
    private static final String EXTERNAL = "fixture external text";
    private static String contents;
    private static long sequence;
    private static long offset;
    private static boolean fail;
    static boolean focused = true;
    public static int capsMode = 0;

    static boolean capsLock() {
        if (capsMode == 2) throw new UnsupportedOperationException();
        return capsMode == 1;
    }

    private FixtureClipboard() {}

    static long now() {
        return System.nanoTime() + offset;
    }

    static RecoveryClipboard.Receipt write(String text) {
        if (fail) return null;
        long mine = ++sequence;
        contents = text;
        return () -> {
            if (mine == sequence) {
                contents = null;
                sequence++;
            }
            return true;
        };
    }

    public static void action(String a) {
        switch (a) {
            case "clip-blur" -> focused = false;
            case "clip-focus" -> focused = true;
            case "clip-advance" -> offset += 31_000_000_000L;
            case "clip-next" -> {
                sequence++;
                contents = EXTERNAL;
            }
            case "clip-empty" -> {
                if (contents != null) throw new IllegalStateException("Clipboard was not cleared");
            }
            case "clip-kept" -> {
                if (!EXTERNAL.equals(contents)) throw new IllegalStateException("External copy lost");
            }
            case "clip-fail" -> fail = true;
            case "clip-normal" -> fail = false;
            case "clip-present" -> {
                if (contents == null || contents.isEmpty() || EXTERNAL.equals(contents))
                    throw new IllegalStateException("Recovery copy missing");
            }
            default -> throw new IllegalArgumentException("Unknown clipboard action");
        }
    }

    public static void verify(List<?> codes) {
        if (codes == null || codes.size() != 10 || codes.stream().anyMatch(c -> !(c instanceof String s) || s.isBlank()))
            throw new IllegalStateException("Invalid recovery code list");
        String warning = Component.translatable("securelogin.codes_clipboard_warning").getString();
        String expected = warning + "\n\n" + String.join("\n", codes.stream().map(String.class::cast).toList());
        if (warning.isBlank() || warning.equals("securelogin.codes_clipboard_warning") || !expected.equals(contents))
            throw new IllegalStateException("Incorrect recovery clipboard payload");
    }
}
