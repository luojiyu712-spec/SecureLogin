package com.securelogin.client;

import com.securelogin.network.LoginProtocol;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

import static com.securelogin.client.AuthPanel.*;

final class RecoveryCodesScreen extends DeviceScreen {
    private List<String> codes;
    private final RecoveryCodeVisibility codeVisibility = new RecoveryCodeVisibility();
    private DeviceKeyStore.Registration registration;
    private boolean saved;
    private boolean ready;
    private boolean sent;

    RecoveryCodesScreen(LoginScreen previous, List<String> codes, DeviceKeyStore.Registration registration) {
        super("securelogin.codes_title", previous.parent, previous.connection, previous.challenge);
        this.codes = List.copyOf(codes);
        this.registration = registration;
    }

    @Override protected void init() {
        layout(title, 336, 228);
        int y = bottom - 44;
        Button visibility = codeVisibility.button(left, bottom - 20, inner / 2 - 2);
        visibility.active = !saved;
        Button copy = addRenderableWidget(Button.builder(Component.translatable("securelogin.copy_codes"), button -> {
            if (canSubmit() && !codes.isEmpty()) {
                codeVisibility.copy(codes);
            }
        }).bounds(left, y, inner / 2 - 2, 20).build(b -> new Control(b, Icon.COPY, Style.NORMAL, false)));
        copy.active = !saved;
        Button done = addRenderableWidget(Button.builder(Component.translatable("securelogin.codes_saved"), button -> {
            if (canSubmit() && !codes.isEmpty()) {
                saved = true;
                codes = List.of();
                button.active = false;
                copy.active = false;
                visibility.active = false;
                prepareConfirmation();
            }
        }).bounds(left + inner / 2 + 2, y, inner / 2 - 2, 20).build(b -> new Control(b, Icon.CHECK, Style.PRIMARY, false)));
        done.active = !saved;
        addRenderableWidget(visibility);
        setInitialFocus(button(CommonComponents.GUI_CANCEL, null, Style.GHOST,
                left + inner / 2 + 2, bottom - 20, inner / 2 - 2, this::onClose));
    }

    private void prepareConfirmation() {
        var pending = registration;
        if (pending == null) {
            ready = true; // Existing device or account migration.
            return;
        }
        // From here only the worker owns the temporary file. A disconnect after
        // confirmation can race server commit, so never remove the published key.
        registration = null;
        var client = minecraft;
        try {
            LoginScreen.KEY_WORKER.execute(() -> {
                try {
                    pending.confirm();
                    client.execute(() -> {
                        if (canSubmit()) ready = true;
                    });
                } catch (Exception | LinkageError failure) {
                    pending.discard();
                    String reason = failure instanceof DeviceKeyStore.Busy ? "securelogin.key_busy"
                            : failure instanceof DeviceKeyStore.Changed ? "securelogin.key_changed" : "securelogin.key_unavailable";
                    client.execute(() -> {
                        if (canSubmit()) fail(reason);
                    });
                }
            });
        } catch (RejectedExecutionException busy) {
            LoginScreen.discardRegistration(pending);
            fail("securelogin.key_busy");
        }
    }

    void answer(NetworkEvent.Context ctx, UUID query) {
        if (ready && !sent) {
            sent = true;
            LoginProtocol.confirmSaved(ctx, query, challenge.connectionId());
        } else LoginProtocol.respondWait(ctx, query);
    }

    void abandonRegistration() {
        LoginScreen.discardRegistration(registration);
        registration = null;
    }

    @Override public void onClose() {
        abandonRegistration();
        codes = List.of();
        super.onClose();
    }

    @Override public void removed() {
        abandonRegistration();
        codeVisibility.hide();
        codes = List.of();
    }

    @Override public void tick() {
        codeVisibility.tick();
        super.tick();
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        if (saved) waiting(g, top + 48);
        else {
            paragraph(g, Component.translatable("securelogin.codes_note"), top, AMBER);
            codeVisibility.draw(g, font, width / 2, top + 23, inner, codes);
        }
    }
}
