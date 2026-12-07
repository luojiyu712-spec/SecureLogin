package com.securelogin.client;

import com.securelogin.network.LoginProtocol;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

final class RecoveryCodesScreen extends DeviceScreen {
    private List<String> codes;
    private boolean saved;
    private boolean sent;

    RecoveryCodesScreen(LoginScreen previous, List<String> codes) {
        super("securelogin.codes_title", previous.parent, previous.connection, previous.challenge);
        this.codes = List.copyOf(codes);
    }

    @Override protected void init() {
        int w = Math.min(width - 20, 304);
        int x = (width - w) / 2;
        int y = top() + 157;
        Button copy = addRenderableWidget(Button.builder(Component.translatable("securelogin.copy_codes"), button -> {
            if (canSubmit() && !codes.isEmpty()) {
                RecoveryCodeCopy.copy(codes);
                button.setMessage(Component.translatable("securelogin.codes_copied"));
            }
        }).bounds(x, y, w / 2 - 2, 20).build(AuthPanel.Control::new));
        copy.active = !saved;
        Button done = addRenderableWidget(Button.builder(Component.translatable("securelogin.codes_saved"), button -> {
            if (canSubmit() && !codes.isEmpty()) {
                saved = true;
                codes = List.of();
                button.active = false;
                copy.active = false;
            }
        }).bounds(x + w / 2 + 2, y, w / 2 - 2, 20).build(AuthPanel.Control::primary));
        done.active = !saved;
        Button cancel = addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(x, y + 24, w, 20).build(AuthPanel.Control::new));
        setInitialFocus(cancel);
    }

    void answer(NetworkEvent.Context ctx, UUID query) {
        if (saved && !sent) {
            sent = true;
            LoginProtocol.confirmSaved(ctx, query, challenge.connectionId());
        } else LoginProtocol.respondWait(ctx, query);
    }

    @Override public void onClose() {
        codes = List.of();
        super.onClose();
    }

    @Override public void removed() {
        codes = List.of();
    }

    private int top() {
        return Math.max(3, (height - 204) / 2);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderBackground(g);
        panel.draw(g, width, height, top(), top()+201, 340);
        int y = top();
        AuthPanel.title(g, font, title, width / 2, y, AuthPanel.TEXT);
        int row = y + 16;
        for (var line : font.split(Component.translatable(saved ? "securelogin.wait" : "securelogin.codes_note"),
                Math.min(340, width - 18))) {
            g.drawCenteredString(font, line, width / 2, row, AuthPanel.SECONDARY);
            row += font.lineHeight + 1;
        }
        AuthPanel.drawCodes(g, font, width/2, y+46, Math.min(304,width-20), codes);
        super.render(g, mouseX, mouseY, delta);
    }
}
