package com.securelogin.client;

import com.securelogin.client.DeviceDiagnostics.Signing;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

import static com.securelogin.client.AuthPanel.*;

/** A local-only view. Never uses a Center request, login challenge, or login work queue. */
final class DeviceDiagnosticsScreen extends PlayerScreen {
    private final SecurityScreen parent;
    private final Connection connection;
    private final DeviceSession session;
    private final long opened = System.nanoTime();
    private Button retry;
    private DeviceKeyStore.Check file;
    private Signing signing;
    private DeviceDiagnostics run;

    DeviceDiagnosticsScreen(SecurityScreen parent, Connection connection, DeviceSession session) {
        super(text("title"));
        this.parent = parent;
        this.connection = connection;
        this.session = session;
    }

    private static Component text(String key) {
        return Component.translatable("securelogin.check." + key);
    }

    @Override protected void init() {
        layout(title, 350, 228);
        int half = (inner - 6) / 2;
        retry = button(text("retry"), Icon.REFRESH, Style.PRIMARY, left, bottom - 20, half, this::check);
        button(Component.translatable("securelogin.center.back"), Icon.BACK, Style.NORMAL,
                left + half + 6, bottom - 20, inner - half - 6, this::onClose);
        retry.active = file != null && signing != null;
        if (run == null) check();
    }

    private boolean current() {
        return minecraft.screen == this && minecraft.getConnection() != null
                && minecraft.getConnection().getConnection() == connection && connection.isConnected()
                && DeviceSession.attached(connection) == session;
    }

    private void check() {
        if (!current() || (run != null && !retry.active)) return;
        retry.active = false;
        file = null;
        signing = null;
        run = new DeviceDiagnostics(session);
    }

    @Override public void tick() {
        if (!current() || System.nanoTime() - opened >= TimeUnit.MINUTES.toNanos(2)) {
            super.onClose();
            return;
        }
        if (run == null || retry.active) return;
        file = run.file();
        signing = run.signing();
        retry.active = file != null && signing != null;
    }

    @Override public void onClose() {
        if (current()) minecraft.setScreen(parent);
        else super.onClose();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        int fileInk = file == null ? LILAC : switch (file) {
            case MATCH -> MINT;
            case PENDING, UNREADABLE, BUSY, CHANGED, TIMED_OUT -> AMBER;
            case DAMAGED, MISSING, LOCKED, DIFFERENT -> ROSE;
        };
        int signingInk = signing == null ? LILAC : switch (signing) {
            case VERIFIED -> MINT;
            case BUSY, TIMED_OUT, FAILED -> AMBER;
            default -> MUTED;
        };
        row(g, top, Icon.KEY, "file", file, fileInk);
        row(g, top + 55, Icon.SHIELD, "signing", signing, signingInk);
        paragraph(g, text("local"), top + 116, MUTED);
    }

    private void row(GuiGraphics g, int y, Icon icon, String name, Enum<?> result, int ink) {
        String key = result == null ? "checking" : result.name().toLowerCase(Locale.ROOT);
        rounded(g, left, y, left + inner, y + 51, SURFACE);
        icon.draw(g, left + 8, y + 6, LILAC);
        g.drawString(font, text(name), left + 25, y + 8, TEXT, false);
        String status = text(key).getString();
        badge(g, font, status, left + inner - 23 - font.width(status), y + 12, ink);
        int lineY = y + 24;
        String hint = (result == null || "busy".equals(key)) ? name + "_" + key : key;
        for (var line : font.split(text(hint + "_hint"), inner - 16)) {
            g.drawString(font, line, left + 8, lineY, MUTED, false);
            lineY += font.lineHeight + 1;
        }
    }
}
