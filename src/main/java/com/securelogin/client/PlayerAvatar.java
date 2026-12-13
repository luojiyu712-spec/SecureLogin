package com.securelogin.client;

import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.PlayerModelPart;

/** Resolves the same in-game skin used by the player list, including the hat layer. */
final class PlayerAvatar {
    private final String name;
    private final ResourceLocation fallback;
    private static ResourceLocation localSkin;
    private static java.util.UUID localProfile;

    PlayerAvatar(String name) {
        this.name = name;
        fallback = DefaultPlayerSkin.getDefaultSkin(UUIDUtil.createOfflinePlayerUUID(name));
    }

    void draw(GuiGraphics g, int x, int y, int size) {
        var mc = Minecraft.getInstance();
        ResourceLocation skin = fallback;
        boolean hat = true;
        if (mc.player != null && mc.player.getGameProfile().getName().equalsIgnoreCase(name)) {
            skin = mc.player.getSkinTextureLocation();
            hat = mc.player.isModelPartShown(PlayerModelPart.HAT);
        } else {
            var info = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(name);
            if (info != null) {
                skin = info.getSkinLocation();
                var player = mc.level == null ? null : mc.level.getPlayerByUUID(info.getProfile().getId());
                if (player != null) hat = player.isModelPartShown(PlayerModelPart.HAT);
            } else if (mc.getUser().getName().equalsIgnoreCase(name)) {
                var id = mc.getUser().getProfileId();
                if (!id.equals(localProfile)) {
                    localProfile = id;
                    localSkin = DefaultPlayerSkin.getDefaultSkin(id);
                    mc.getSkinManager().registerSkins(mc.getUser().getGameProfile(), (type, location, texture) -> {
                        if (type == MinecraftProfileTexture.Type.SKIN && id.equals(localProfile)) localSkin = location;
                    }, true);
                }
                skin = localSkin;
            }
        }
        AuthPanel.rounded(g, x-2, y-2, x+size+2, y+size+2, 0xff72688e);
        PlayerFaceRenderer.draw(g, skin, x, y, size, hat, false);
    }

    void card(GuiGraphics g, Font font, int x, int y, int width, int size, Component subtitle, int reserve) {
        int h = size + 10;
        AuthPanel.rounded(g, x, y, x+width, y+h, AuthPanel.SURFACE);
        draw(g, x+6, y+5, size);
        int textX = x+size+13;
        int available = x+width-6-textX-reserve;
        int textY = y+(h-21)/2;
        g.drawString(font, AuthPanel.fit(font, name, available), textX, textY, AuthPanel.TEXT, false);
        g.drawString(font, AuthPanel.fit(font, subtitle.getString(), available), textX, textY+12, AuthPanel.MUTED, false);
    }
}
