package com.securelogin.client;

import com.securelogin.mixin.ConnectScreenAccessor;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Prompts for a particular TLS peer before the client may submit any credential. */
public final class ClientPinPrompt extends Screen {
    private final AuthPanel panel = new AuthPanel();
    private final Connection connection;
    private final ConnectScreen parent;
    private final String endpoint;
    private final String previous;
    private final String fingerprint;
    private final BooleanSupplier live;
    private final CompletableFuture<Boolean> decision;
    private boolean leaving;

    private ClientPinPrompt(Connection connection, ConnectScreen parent, String endpoint, String previous, String fingerprint,
                            BooleanSupplier live, CompletableFuture<Boolean> decision) {
        super(Component.translatable(previous == null ? "securelogin.pin_first" : "securelogin.pin_changed"));
        this.connection = connection;
        this.parent = parent;
        this.endpoint = endpoint;
        this.previous = previous;
        this.fingerprint = fingerprint;
        this.live = live;
        this.decision = decision;
    }

    public static CompletableFuture<Boolean> confirm(Connection connection, String endpoint, String previousFingerprint,
                                                      String presentedFingerprint, BooleanSupplier isLive) {
        var result = new CompletableFuture<Boolean>();
        Minecraft mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (!isLive.getAsBoolean() || !connection.isConnected() || !(mc.screen instanceof ConnectScreen parent)
                    || ((ConnectScreenAccessor) parent).securelogin$connection() != connection) {
                result.complete(false);
                return;
            }
            var screen = new ClientPinPrompt(connection, parent, endpoint, previousFingerprint, presentedFingerprint, isLive, result);
            mc.setScreen(screen);
            if (mc.screen != screen) result.complete(false);
        });
        return result;
    }

    private int top() {
        return Math.max(4, (height - (previous == null ? 166 : 205)) / 2);
    }

    @Override
    protected void init() {
        int width = Math.min(this.width - 16, 302);
        int x = (this.width - width) / 2;
        int y = top() + (previous == null ? 130 : 169);
        addRenderableWidget(Button.builder(Component.translatable(previous == null ? "securelogin.trust" : "securelogin.replace_pin"),
                button -> finish(true)).bounds(x, y, width * 2 / 3 - 2, 20).build(AuthPanel.Control::new));
        Button cancel = addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> finish(false))
                .bounds(x + width * 2 / 3 + 2, y, width / 3 - 2, 20).build(AuthPanel.Control::new));
        setInitialFocus(cancel);
    }

    @Override
    public void tick() {
        parent.tick();
        if (minecraft.screen == this && (!connection.isConnected() || !live.getAsBoolean() || decision.isDone())) {
            finish(false);
        }
    }

    @Override
    public void onClose() {
        finish(false);
    }

    private void finish(boolean accept) {
        if (leaving) return;
        boolean valid = accept && minecraft.screen == this && live.getAsBoolean() && connection.isConnected()
                && ((ConnectScreenAccessor) parent).securelogin$connection() == connection;
        leaving = true;
        if (minecraft.screen == this) minecraft.setScreen(parent);
        decision.complete(valid && minecraft.screen == parent);
    }

    @Override
    public void removed() {
        // A disconnect, another connection, or any other screen replacement abandons this decision.
        if (!leaving) decision.complete(false);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderBackground(g);
        panel.draw(g, width, height, top(), top() + (previous == null ? 151 : 190), 344);
        int y = top();
        AuthPanel.title(g, font, title, width / 2, y, previous == null ? AuthPanel.TEXT : AuthPanel.ERROR);
        int textWidth = Math.min(340, width - 16);
        g.drawCenteredString(font, font.plainSubstrByWidth(endpoint, textWidth), width / 2, y + 15, AuthPanel.TEXT);
        int row = y + 34;
        if (previous != null) {
            drawFingerprint(g, "securelogin.pin_previous", previous, row);
            row += 39;
        }
        drawFingerprint(g, "securelogin.pin_presented", fingerprint, row);
        int explanationY = row + 40;
        Component explanation = Component.translatable(previous == null ? "securelogin.pin_first_note" : "securelogin.pin_changed_note");
        for (var line : font.split(explanation, Math.min(width - 16, 340))) {
            g.drawCenteredString(font, line, width / 2, explanationY, AuthPanel.SECONDARY);
            explanationY += font.lineHeight + 1;
        }
        super.render(g, mouseX, mouseY, delta);
        if (mouseY >= y + 14 && mouseY <= y + 25 && font.width(endpoint) > textWidth) {
            g.renderTooltip(font, Component.literal(endpoint), mouseX, mouseY);
        }
    }

    private void drawFingerprint(GuiGraphics g, String label, String hex, int y) {
        g.drawCenteredString(font, Component.translatable(label), width / 2, y, AuthPanel.SECONDARY);
        // Two lines preserve every SHA-256 digit at the minimum game-window size.
        int split = hex.length() / 2;
        g.drawCenteredString(font, hex.substring(0, split), width / 2, y + 12, AuthPanel.TEXT);
        g.drawCenteredString(font, hex.substring(split), width / 2, y + 23, AuthPanel.TEXT);
    }
}
