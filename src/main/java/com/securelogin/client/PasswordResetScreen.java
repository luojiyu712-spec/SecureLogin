package com.securelogin.client;

import com.securelogin.network.LoginProtocol;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

final class PasswordResetScreen extends DeviceScreen {
    final boolean settingPassword;
    boolean sent;
    private boolean submitted;
    private SecretEditBox entry, confirmation;
    private Button submit;
    private String error;

    PasswordResetScreen(DeviceScreen previous, boolean settingPassword) {
        super(settingPassword ? "securelogin.reset_new" : "securelogin.forgot",
                previous.parent, previous.connection, previous.challenge);
        this.settingPassword = settingPassword;
    }

    private int top() { return Math.max(3, (height - 148) / 2); }

    @Override public void tick() {
        super.tick();
        entry.tick();
        if (confirmation != null) confirmation.tick();
    }

    @Override protected void init() {
        int w = Math.min(296, width - 20);
        int x = (width - w) / 2;
        entry = field(settingPassword ? "securelogin.center.new_password" : "securelogin.recovery_code",
                settingPassword ? "new_password" : "factor", x, top() + 45, w, entry);
        if (settingPassword) confirmation = field("securelogin.confirm_password", "confirm_password", x, top() + 80, w, confirmation);
        int y = top() + 125;
        submit = addRenderableWidget(Button.builder(Component.translatable(settingPassword
                ? "securelogin.reset_save" : "securelogin.reset_verify"), b -> submit())
                .bounds(x, y, w/2 - 2, 20).build(AuthPanel.Control::primary));
        submit.active = !submitted;
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, b -> onClose()).bounds(x+w/2+2, y, w/2-2, 20).build(AuthPanel.Control::new));
        setInitialFocus(entry);
    }

    private SecretEditBox field(String label, String hint, int x, int y, int w, SecretEditBox previous) {
        var box = new SecretEditBox(font, x, y, w, Component.translatable(label), hint, key -> error = key);
        if (previous != null) box.takeValueFrom(previous);
        box.setEditable(!submitted);
        addRenderableWidget(box.visibilityButton());
        return addRenderableWidget(box);
    }

    private void submit() {
        if (submitted || !canSubmit()) return;
        String value = entry.getValue();
        error = null;
        if (entry.rejectedInput() || (confirmation != null && confirmation.rejectedInput()))
            error = "securelogin.input_rejected";
        else if (settingPassword) error = CredentialInput.error(value, confirmation.getValue(), "", false, false);
        else if (!CredentialInput.validRecoveryCode(value) && !value.matches("[0-9]{6}"))
            error = "securelogin.recovery_invalid";
        if (error != null) return;
        submitted = true;
        submit.active = false;
        entry.setEditable(false);
        if (confirmation != null) { confirmation.setValue(""); confirmation.setEditable(false); }
    }

    void answer(NetworkEvent.Context ctx, UUID query) {
        if (!submitted || sent) { LoginProtocol.respondWait(ctx, query); return; }
        sent = true;
        try {
            if (settingPassword) LoginProtocol.setPassword(ctx, query, challenge.connectionId(), entry.getValue());
            else LoginProtocol.resetFactor(ctx, query, challenge.connectionId(), entry.getValue());
        } finally { entry.setValue(""); }
    }

    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == 257 || key == 335) { submit(); return true; }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override public void removed() {
        if (entry != null) entry.setValue("");
        if (confirmation != null) confirmation.setValue("");
    }

    @Override public void render(GuiGraphics g, int mx, int my, float delta) {
        renderBackground(g);
        panel.draw(g, width, height, top(), top()+146, 310);
        AuthPanel.title(g, font, title, width/2, top(), AuthPanel.TEXT);
        for (var box : children()) {
            if (box instanceof SecretEditBox secret)
                g.drawString(font, secret.getMessage(), secret.getX(), secret.getY()-10, AuthPanel.TEXT);
        }
        String hint = error != null ? error : submitted ? "securelogin.wait"
                : settingPassword ? "securelogin.password_length" : "securelogin.reset_factor_hint";
        int row = settingPassword ? top()+101 : top()+71;
        for (var line : font.split(Component.translatable(hint), Math.min(300, width-16))) {
            g.drawCenteredString(font, line, width/2, row, error == null ? AuthPanel.SECONDARY : AuthPanel.ERROR);
            row += font.lineHeight;
        }
        super.render(g, mx, my, delta);
    }
}
