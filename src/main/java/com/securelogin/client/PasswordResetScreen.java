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
    private final CredentialCorrection correction = new CredentialCorrection(key -> error = key);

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
        var box = new SecretEditBox(font, left, y, inner, Component.translatable(label), hint, correction);
        if (previous != null) box.takeValueFrom(previous);
        box.setEditable(!submitted);
        addRenderableWidget(box.visibilityButton());
        return addRenderableWidget(box);
    }

    private void submit() {
        if (submitted || !canSubmit()) return;
        String value = entry.getValue();
        var rejected = SecretEditBox.firstRejected(entry, confirmation);
        if (rejected != null) {
            rejectInput(correction, "securelogin.input_rejected", rejected);
            return;
        }
        if (settingPassword) {
            String invalid = CredentialInput.error(value, confirmation.getValue(), "", false, false);
            if (invalid != null) {
                rejectInput(correction, invalid, CredentialFocus.target(invalid, entry, confirmation, null));
                return;
            }
        } else if (!CredentialInput.validFactor(value)) {
            rejectInput(correction, "securelogin.recovery_invalid", entry);
            return;
        }
        correction.clear();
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
        if (PasswordFormEnter.isEnter(key)) {
            if (submitted) return true;
            if (!settingPassword) {
                submit();
                return true;
            }
            if (SecretEditBox.handleEnter(this, this::submit, entry, confirmation)) return true;
        }
        return super.keyPressed(key, scan, modifiers);
    }

    @Override public void removed() {
        if (entry != null) entry.setValue("");
        if (confirmation != null) confirmation.setValue("");
    }

    private Component visibleError() {
        if (submitted) return null;
        if (error != null) return Component.translatable(error);
        return SecretEditBox.confirmationWarning(entry, confirmation);
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        Component problem = visibleError();
        String hint = submitted ? "securelogin.wait"
                : settingPassword ? "securelogin.password_length" : "securelogin.reset_factor_hint";
        paragraph(g, problem == null ? Component.translatable(hint) : problem,
                top + (settingPassword ? 85 : 48), problem == null ? MUTED : ROSE);
    }
}
