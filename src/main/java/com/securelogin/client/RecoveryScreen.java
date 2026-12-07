package com.securelogin.client;

import com.securelogin.network.LoginProtocol;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

final class RecoveryScreen extends DeviceScreen {
    private SecretEditBox code;
    private Button submit;
    private String errorKey;
    private boolean submitted;
    private boolean sent;

    boolean onlineAvailable;
    RecoveryScreen(LoginScreen previous, boolean onlineAvailable) {
        super("securelogin.recovery_title", previous.parent, previous.connection, previous.challenge);
        this.onlineAvailable=onlineAvailable;
    }

    private int top() {
        return Math.max(3, (height - 144) / 2);
    }

    @Override protected void init() {
        int w = Math.min(306, width - 20);
        int x = (width - w) / 2;
        int y = top();
        var previous = code;
        code = new SecretEditBox(font, x, y + 70, w, Component.translatable("securelogin.recovery_code"), "factor", key -> errorKey = key);
        if (previous != null) code.takeValueFrom(previous);
        code.setEditable(!submitted);
        addRenderableWidget(code);
        addRenderableWidget(code.visibilityButton());
        submit = addRenderableWidget(Button.builder(Component.translatable("securelogin.authorize_device"), button -> submit())
                .bounds(x, y + 117, w / 2 - 2, 20).build(AuthPanel.Control::primary));
        submit.active = !submitted;
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(x + w / 2 + 2, y + 117, w / 2 - 2, 20).build(AuthPanel.Control::new));
        setInitialFocus(code);
    }

    private void submit() {
        if (submitted) return;
        if (!canSubmit()) {
            code.setValue("");
            fail("securelogin.tls_required");
            return;
        }
        if (code.rejectedInput() || !(CredentialInput.validRecoveryCode(code.getValue()) || code.getValue().matches("[0-9]{6}"))) {
            errorKey = "securelogin.recovery_invalid";
            return;
        }
        submitted = true;
        code.setEditable(false);
        submit.active = false;
        errorKey = null;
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

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderBackground(g);
        panel.draw(g, width, height, top(), top()+138, 342);
        int y = top();
        AuthPanel.title(g, font, title, width / 2, y, AuthPanel.TEXT);
        int row = y + 18;
        for (var line : font.split(Component.translatable("securelogin.recovery_note"), Math.min(340, width - 16))) {
            g.drawCenteredString(font, line, width / 2, row, AuthPanel.SECONDARY);
            row += font.lineHeight + 1;
        }
        if (onlineAvailable) g.drawCenteredString(font, Component.translatable("securelogin.chat_wait",
                challenge.pairing(false)), width / 2, y + 46, AuthPanel.WARNING);
        g.drawString(font, code.getMessage(), code.getX(), code.getY() - 10, AuthPanel.TEXT);
        if (submitted || errorKey != null) {
            g.drawCenteredString(font, Component.translatable(submitted ? "securelogin.wait" : errorKey), width / 2, y + 95,
                    submitted ? AuthPanel.SECONDARY : AuthPanel.ERROR);
        }
        super.render(g, mouseX, mouseY, delta);
    }
}
