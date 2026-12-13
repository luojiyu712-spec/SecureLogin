package com.securelogin.client;

import com.securelogin.network.ApprovalProtocol;
import com.securelogin.network.ApprovalProtocol.*;
import com.securelogin.transport.SecureTransport;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

import static com.securelogin.client.AuthPanel.*;

public final class ApprovalScreen extends PlayerScreen {
    private final Connection owner;
    private final Screen parent;
    private final Notice notice;
    private ApprovalScreen(Connection owner, Screen parent, Notice notice) {
        super(Component.translatable(notice.replacement() ? "securelogin.replace_session" : "securelogin.device_request"));
        this.owner = owner;
        this.parent = parent;
        this.notice = notice;
    }
    private static boolean current(Connection c) {
        var listener = Minecraft.getInstance().getConnection();
        return listener != null && listener.getConnection() == c && SecureTransport.isProtected(c);
    }
    public static void open(Connection c, Notice n) {
        var mc = Minecraft.getInstance();
        if (current(c) && !(mc.screen instanceof ApprovalScreen)) mc.setScreen(new ApprovalScreen(c, mc.screen, n));
    }
    public static void close(Connection c, UUID id) {
        var mc = Minecraft.getInstance();
        if (mc.screen instanceof ApprovalScreen s && s.owner == c && s.notice.id().equals(id)) mc.setScreen(s.parent);
    }
    @Override protected void init() {
        layout(title, 330, notice.replacement() ? 202 : 226);
        int y = bottom - (notice.replacement() ? 20 : 44);
        var deny = button(Component.translatable("securelogin.approval_deny"), Icon.CLOSE, Style.NORMAL,
                left, y, inner / 2 - 2, () -> decide(Choice.DENY));
        var allow = Component.translatable(notice.replacement() ? "securelogin.confirm_replace" : "securelogin.approval_allow");
        button(allow, Icon.CHECK, Style.NORMAL, left + inner / 2 + 2, y, inner / 2 - 2, () -> decide(Choice.ALLOW));
        if (!notice.replacement()) button(Component.translatable("securelogin.approval_block"), Icon.BLOCK, Style.DANGER,
                left, bottom - 20, inner, () -> decide(Choice.BLOCK));
        setInitialFocus(deny);
    }

    private void decide(Choice choice) {
        if (current(owner)) ApprovalProtocol.answer(notice.id(),choice);
        close(owner,notice.id());
    }
    @Override public void onClose() { close(owner,notice.id()); }
    @Override public boolean isPauseScreen() { return false; }
    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        paragraph(g, Component.translatable("securelogin.approval_peer", notice.account(), notice.deviceName()), top, TEXT);
        rounded(g, left, top + 25, left + inner, top + 84, SURFACE);
        paragraph(g, Component.translatable("securelogin.pair", notice.pairing()), top + 31, AMBER);
        String hash = notice.fingerprint();
        if (hash.length() == 64) {
            paragraph(g, Component.literal(hash.substring(0, 32)), top + 44, TEXT);
            paragraph(g, Component.literal(hash.substring(32)), top + 55, TEXT);
        }
        var fmt=java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault());
        String times=fmt.format(java.time.Instant.ofEpochMilli(notice.created()))+" – "+fmt.format(java.time.Instant.ofEpochMilli(notice.expires()));
        paragraph(g, Component.literal(times), top + 69, MUTED);
        paragraph(g, Component.translatable(notice.replacement() ? "securelogin.replace_warning" : "securelogin.pair_hint"),
                top + 93, notice.replacement() ? AMBER : TEXT);
    }
}
