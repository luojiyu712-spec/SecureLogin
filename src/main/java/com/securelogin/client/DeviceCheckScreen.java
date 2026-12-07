package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.network.Connection;

final class DeviceCheckScreen extends DeviceScreen {
    DeviceCheckScreen(ConnectScreen parent, Connection connection, DeviceChallenge challenge) {
        super("securelogin.check_trusted_device", parent, connection, challenge);
    }

    @Override public void render(GuiGraphics g, int x, int y, float delta) {
        renderBackground(g);
        panel.draw(g, width, height, height/2-4, height/2+4, 260);
        AuthPanel.title(g, font, title, width/2, height/2-4, AuthPanel.TEXT);
        super.render(g,x,y,delta);
    }
}
