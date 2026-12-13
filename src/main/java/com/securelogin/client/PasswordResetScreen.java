package com.securelogin.client;

import com.securelogin.network.LoginProtocol;
import java.util.UUID;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

import static com.securelogin.client.AuthPanel.*;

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

    @Override public void tick() {
        super.tick();
        entry.tick();
        if (confirmation != null) confirmation.tick();
    }

    @Override protected void init() {
        layout(title, 306, settingPassword ? 195 : 166);
        entry = field(settingPassword ? "securelogin.center.new_password" : "securelogin.recovery_code",
                settingPassword ? "new_password" : "factor", top + 17, entry);
        if (settingPassword) confirmation = field("securelogin.confirm_password", "confirm_password", top + 56, confirmation);
        submit = actions(Component.translatable(settingPassword ? "securelogin.reset_save" : "securelogin.reset_verify"),
                settingPassword ? Icon.LOCK : Icon.CHECK, this::submit);
        submit.active = !submitted;
        setInitialFocus(entry);
    }

    private SecretEditBox field(String label, String hint, int y, SecretEditBox previous) {
        var box = new SecretEditBox(font, left, y, inner, Component.translatable(label), hint, key -> error = key);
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

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        String hint = error != null ? error : submitted ? "securelogin.wait"
                : settingPassword ? "securelogin.password_length" : "securelogin.reset_factor_hint";
        paragraph(g, Component.translatable(hint), top + (settingPassword ? 85 : 48), error == null ? MUTED : ROSE);
    }
}
