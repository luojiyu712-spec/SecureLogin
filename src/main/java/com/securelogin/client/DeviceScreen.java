package com.securelogin.client;

import com.securelogin.mixin.ConnectScreenAccessor;
import com.securelogin.network.DeviceChallenge;
import com.securelogin.transport.SecureTransport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

abstract class DeviceScreen extends PlayerScreen {
    final ConnectScreen parent;
    final Connection connection;
    final DeviceChallenge challenge;

    DeviceScreen(String title, ConnectScreen parent, Connection connection, DeviceChallenge challenge) {
        super(Component.translatable(title));
        this.parent = parent;
        this.connection = connection;
        this.challenge = challenge;
    }

    static boolean matchesPeer(Connection connection, DeviceChallenge challenge) {
        return matchesPeer(connection, challenge.serverFingerprint());
    }

    static boolean matchesPeer(Connection connection, String fingerprint) {
        if (!connection.isConnected() || !SecureTransport.isProtected(connection)) return false;
        try {
            return fingerprint.equals(SecureTransport.serverFingerprint(connection));
        } catch (IllegalStateException lostTransport) {
            return false;
        }
    }

    final boolean canSubmit() {
        return minecraft.screen == this && ((ConnectScreenAccessor) parent).securelogin$connection() == connection
                && connection.getPacketListener() instanceof ClientHandshakePacketListenerImpl && matchesPeer(connection, challenge);
    }

    final void fail(String reason) {
        connection.disconnect(Component.translatable(reason));
        if (minecraft.screen == this) parent.tick();
    }

    final void show(Screen next) {
        Minecraft mc = Minecraft.getInstance();
        mc.setScreen(next);
        if (mc.screen != next) connection.disconnect(Component.translatable("securelogin.cancelled"));
    }

    @Override public void onClose() {
        fail("securelogin.cancelled");
    }

    @Override public void tick() {
        parent.tick();
    }
}
