package com.securelogin.client;

import com.securelogin.mixin.ConnectScreenAccessor;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import static com.securelogin.client.AuthPanel.*;

/** Prompts for a particular TLS peer before the client may submit any credential. */
public final class ClientPinPrompt extends PlayerScreen {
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

    @Override protected void init() {
        layout(title, 344, previous == null ? 185 : 228);
        int w = inner * 2 / 3;
        button(Component.translatable(previous == null ? "securelogin.trust" : "securelogin.replace_pin"),
                previous == null ? Icon.SHIELD : Icon.WARNING, previous == null ? Style.NORMAL : Style.DANGER,
                left, bottom - 20, w, () -> finish(true));
        setInitialFocus(button(CommonComponents.GUI_CANCEL, null, Style.NORMAL,
                left + w + 5, bottom - 20, inner - w - 5, () -> finish(false)));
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

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        paragraph(g, Component.literal(fit(font, endpoint, inner)), top, TEXT);
        if (my >= top && my < top + 11 && font.width(endpoint) > inner)
            setTooltipForNextRenderPass(Component.literal(endpoint));

        int row = top + 15;
        if (previous != null) {
            drawFingerprint(g, "securelogin.pin_previous", previous, row, MUTED);
            row += 44;
        }
        drawFingerprint(g, "securelogin.pin_presented", fingerprint, row, previous == null ? LILAC : ROSE);
        var note = Component.translatable(previous == null ? "securelogin.pin_first_note" : "securelogin.pin_changed_note");
        paragraph(g, note, row + 47, previous == null ? MUTED : AMBER);
    }

    private void drawFingerprint(GuiGraphics g, String label, String hex, int y, int ink) {
        rounded(g, left, y, left + inner, y + 41, SURFACE);
        paragraph(g, Component.translatable(label), y + 4, ink);
        // Keep every SHA-256 digit visible, including at minimum GUI scale.
        int split = hex.length() / 2;
        paragraph(g, Component.literal(hex.substring(0, split)), y + 16, TEXT);
        paragraph(g, Component.literal(hex.substring(split)), y + 27, TEXT);
    }
}
