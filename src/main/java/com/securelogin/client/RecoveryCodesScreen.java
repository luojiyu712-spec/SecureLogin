package com.securelogin.client;

import com.securelogin.network.LoginProtocol;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

import static com.securelogin.client.AuthPanel.*;

final class RecoveryCodesScreen extends DeviceScreen {
    private List<String> codes;
    private boolean saved;
    private boolean sent;

    RecoveryCodesScreen(LoginScreen previous, List<String> codes) {
        super("securelogin.codes_title", previous.parent, previous.connection, previous.challenge);
        this.codes = List.copyOf(codes);
    }

    @Override protected void init() {
        layout(title, 336, 228);
        int y = bottom - 44;
        Button copy = addRenderableWidget(Button.builder(Component.translatable("securelogin.copy_codes"), button -> {
            if (canSubmit() && !codes.isEmpty()) {
                RecoveryCodeCopy.copy(codes);
                button.setMessage(Component.translatable("securelogin.codes_copied"));
            }
        }).bounds(left, y, inner / 2 - 2, 20).build(b -> new Control(b, Icon.COPY, Style.NORMAL, false)));
        copy.active = !saved;
        Button done = addRenderableWidget(Button.builder(Component.translatable("securelogin.codes_saved"), button -> {
            if (canSubmit() && !codes.isEmpty()) {
                saved = true;
                codes = List.of();
                button.active = false;
                copy.active = false;
            }
        }).bounds(left + inner / 2 + 2, y, inner / 2 - 2, 20).build(b -> new Control(b, Icon.CHECK, Style.PRIMARY, false)));
        done.active = !saved;
        setInitialFocus(button(CommonComponents.GUI_CANCEL, null, Style.GHOST, left, bottom - 20, inner, this::onClose));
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

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        if (saved) waiting(g, top + 48);
        else {
            paragraph(g, Component.translatable("securelogin.codes_note"), top, AMBER);
            drawCodes(g, font, width / 2, top + 23, inner, codes);
        }
    }
}
