package com.securelogin.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import static com.securelogin.client.AuthPanel.*;

final class WaitingScreen extends DeviceScreen {
    final boolean replacement;
    WaitingScreen(DeviceScreen previous,boolean replacement) {
        super(replacement?"securelogin.replace_session":"securelogin.device_request",previous.parent,previous.connection,previous.challenge);
        this.replacement=replacement;
    }
    @Override protected void init() {
        layout(title, 282, 144);
        button(CommonComponents.GUI_CANCEL, null, Style.NORMAL, left, bottom - 20, inner, this::onClose);
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        paragraph(g, Component.translatable("securelogin.pair", challenge.pairing(replacement)), top + 7, AMBER);
        waiting(g, top + 30);
    }
}
