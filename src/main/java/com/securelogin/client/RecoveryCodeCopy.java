package com.securelogin.client;

import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

final class RecoveryCodeCopy {
    static void copy(List<String> codes) {
        if (!CredentialInput.validCodes(codes)) return;
        String warning = Component.translatable("securelogin.codes_clipboard_warning").getString();
        Minecraft.getInstance().keyboardHandler.setClipboard(format(warning, codes));
    }

    static String format(String warning, List<String> codes) {
        return warning + "\n\n" + String.join("\n", codes);
    }

    private RecoveryCodeCopy() {}
}
