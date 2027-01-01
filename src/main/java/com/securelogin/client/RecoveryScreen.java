package com.securelogin.client;

import com.securelogin.network.LoginProtocol;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

import static com.securelogin.client.AuthPanel.*;

final class RecoveryScreen extends DeviceScreen {
    private SecretEditBox code;
    private Button submit;
    private String errorKey;
    private final CredentialCorrection correction = new CredentialCorrection(key -> errorKey = key);
    private boolean submitted;
    private boolean sent;

    boolean onlineAvailable;
    RecoveryScreen(LoginScreen previous, boolean onlineAvailable) {
        super("securelogin.recovery_title", previous.parent, previous.connection, previous.challenge);
        this.onlineAvailable=onlineAvailable;
    }

    @Override protected void init() {
        layout(title, 322, 202);
        var previous = code;
        code = new SecretEditBox(font, left, top + 73, inner, Component.translatable("securelogin.recovery_code"), "factor", correction);
        if (previous != null) code.takeValueFrom(previous);
        code.setEditable(!submitted);
        addRenderableWidget(code);
        addRenderableWidget(code.visibilityButton());
        submit = actions(Component.translatable("securelogin.authorize_device"), Icon.SHIELD, this::submit);
        submit.active = !submitted;
        setInitialFocus(code);
    }

    private void submit() {
        if (submitted) return;
        if (!canSubmit()) {
            code.setValue("");
            fail("securelogin.tls_required");
            return;
        }
        if (code.rejectedInput() || !CredentialInput.validFactor(code.getValue())) {
            rejectInput(correction, "securelogin.recovery_invalid", code);
            return;
        }
        correction.clear();
        submitted = true;
        code.setEditable(false);
        submit.active = false;
    }

    void answer(NetworkEvent.Context ctx, UUID query) {
        if (!submitted || sent) {
            LoginProtocol.respondWait(ctx, query);
            return;
        }
        try {
            sent = true;
            LoginProtocol.recover(ctx, query, challenge.connectionId(), code.getValue());
        } finally {
            code.setValue("");
        }
    }

    @Override public void onClose() {
        if (code != null) code.setValue("");
        super.onClose();
    }

    @Override public void removed() {
        if (code != null) code.setValue("");
    }

    @Override public void tick() {
        super.tick();
        code.tick();
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == 257 || key == 335) {
            submit();
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        paragraph(g, Component.translatable("securelogin.recovery_note"), top + 3, MUTED);
        if (onlineAvailable) paragraph(g, Component.translatable("securelogin.chat_wait", challenge.pairing(false)), top + 39, AMBER);
        if (submitted || errorKey != null) {
            paragraph(g, Component.translatable(submitted ? "securelogin.wait" : errorKey), top + 99, submitted ? MUTED : ROSE);
        }
    }
}
