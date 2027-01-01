package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.network.Connection;

final class DeviceCheckScreen extends DeviceScreen {
    DeviceKeyStore.ChoiceRequired choice;
    DeviceCheckScreen(ConnectScreen parent, Connection connection, DeviceChallenge challenge) {
        super("securelogin.check_trusted_device", parent, connection, challenge);
    }

    @Override protected void init() {
        layout(title, 278, 96);
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        waiting(g, top + 8);
    }
}
