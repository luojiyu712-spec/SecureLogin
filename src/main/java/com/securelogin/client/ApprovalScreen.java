package com.securelogin.client;

import com.securelogin.network.ApprovalProtocol;
import com.securelogin.network.ApprovalProtocol.*;
import com.securelogin.transport.SecureTransport;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

public final class ApprovalScreen extends Screen {
    private final AuthPanel panel = new AuthPanel();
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
    private int top() { return Math.max(2,(height-181)/2); }
    @Override protected void init() {
        int x=width/2-144, y=top()+123;
        var deny = addRenderableWidget(Button.builder(Component.translatable("securelogin.approval_deny"), b -> decide(Choice.DENY)).bounds(x,y,140,20).build(AuthPanel.Control::new));
        addRenderableWidget(Button.builder(Component.translatable(notice.replacement() ? "securelogin.confirm_replace" : "securelogin.approval_allow"), b -> decide(Choice.ALLOW)).bounds(x+148,y,140,20).build(AuthPanel.Control::new));
        if (!notice.replacement()) addRenderableWidget(Button.builder(Component.translatable("securelogin.approval_block"), b -> decide(Choice.BLOCK)).bounds(x,y+24,288,20).build(AuthPanel.Control::new));
        setInitialFocus(deny);
    }
    private void decide(Choice choice) {
        if (current(owner)) ApprovalProtocol.answer(notice.id(),choice);
        close(owner,notice.id());
    }
    @Override public void onClose() { close(owner,notice.id()); }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void render(GuiGraphics g,int x,int y,float delta) {
        renderBackground(g);
        panel.draw(g, width, height, top(), top()+168, 310);
        int row=top();
        AuthPanel.title(g, font, title,width/2,row,AuthPanel.TEXT);
        g.drawCenteredString(font,Component.translatable("securelogin.approval_peer",notice.account(),notice.deviceName()),width/2,row+16,AuthPanel.TEXT);
        g.drawCenteredString(font,Component.translatable("securelogin.pair",notice.pairing()),width/2,row+31,AuthPanel.WARNING);
        String hash=notice.fingerprint();
        if (hash.length()==64) {
            g.drawCenteredString(font,hash.substring(0,32),width/2,row+47,AuthPanel.SECONDARY);
            g.drawCenteredString(font,hash.substring(32),width/2,row+59,AuthPanel.SECONDARY);
        }
        var fmt=java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault());
        String times=fmt.format(java.time.Instant.ofEpochMilli(notice.created()))+" – "+fmt.format(java.time.Instant.ofEpochMilli(notice.expires()));
        g.drawCenteredString(font,times,width/2,row+74,AuthPanel.SECONDARY);
        g.drawCenteredString(font,Component.translatable(notice.replacement()?"securelogin.replace_warning":"securelogin.pair_hint"),width/2,row+94,AuthPanel.TEXT);
        super.render(g,x,y,delta);
    }
}
