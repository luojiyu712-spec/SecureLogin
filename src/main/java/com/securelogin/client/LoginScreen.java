package com.securelogin.client;

import com.securelogin.mixin.ClientLoginDataAccessor;
import com.securelogin.mixin.ConnectScreenAccessor;
import com.securelogin.network.DeviceChallenge;
import com.securelogin.network.DeviceChallenge.Mode;
import com.securelogin.network.LoginProtocol;
import java.nio.file.Path;
import java.security.Signature;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.multiplayer.ClientHandshakePacketListenerImpl;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

public final class LoginScreen extends DeviceScreen {
    private static final ThreadPoolExecutor KEY_WORKER = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), task -> {
                var thread = new Thread(task, "SecureLogin device key");
                thread.setDaemon(true);
                return thread;
            });

    private final boolean registration;
    private final String destination;
    private final PlayerAvatar avatar = new PlayerAvatar(Minecraft.getInstance().getUser().getName());
    private SecretEditBox password;
    private SecretEditBox confirmation;
    private SecretEditBox invite;
    private Button submit;
    private String errorKey;
    private boolean submitted;
    private boolean sent;
    private byte[] publicKey;
    private byte[] signature;

    private LoginScreen(ConnectScreen parent, Connection connection, ClientHandshakePacketListenerImpl listener,
                       DeviceChallenge challenge) {
        super(action(challenge.mode()), parent, connection, challenge);
        registration = challenge.mode() == Mode.REGISTER || challenge.mode() == Mode.INVITE;
        var target = ((ClientLoginDataAccessor) listener).securelogin$target();
        destination = target == null ? String.valueOf(connection.getRemoteAddress()) : target.name + " (" + target.ip + ")";
    }

    private static String action(Mode mode) {
        return switch (mode) {
            case LOGIN -> "securelogin.login";
            case MIGRATE -> "securelogin.bind_device";
            case REGISTER, INVITE -> "securelogin.register";
        };
    }

    public static void answer(NetworkEvent.Context ctx, UUID query, LoginProtocol.Prompt prompt) {
        Minecraft mc = Minecraft.getInstance();
        Connection connection = ctx.getNetworkManager();
        DeviceChallenge challenge = prompt.challenge();
        if (!connection.isConnected() || !(connection.getPacketListener() instanceof ClientHandshakePacketListenerImpl listener)) return;
        if (!matchesPeer(connection, challenge)) {
            connection.disconnect(Component.translatable("securelogin.tls_required"));
            return;
        }
        if (mc.screen instanceof ConnectScreen parent && ((ConnectScreenAccessor) parent).securelogin$connection() == connection
                && prompt.stage() == LoginProtocol.Stage.CHECK_DEVICE && challenge.mode() == Mode.LOGIN) {
            var probe = new DeviceCheckScreen(parent, connection, challenge);
            probe.show(probe);
            if (probe.canSubmit()) sign(probe, (key, sig) -> LoginProtocol.deviceProof(ctx, query, challenge, key, sig),
                    () -> LoginProtocol.request(ctx, query, challenge.connectionId()));
            return;
        }
        if (mc.screen instanceof DeviceCheckScreen probe && prompt.stage() == LoginProtocol.Stage.CREDENTIALS
                && probe.connection == connection && probe.challenge.equals(challenge) && probe.canSubmit()) {
            probe.show(new LoginScreen(probe.parent, connection, listener, challenge));
        }
        if (mc.screen instanceof ConnectScreen parent && ((ConnectScreenAccessor) parent).securelogin$connection() == connection
                && prompt.stage() == LoginProtocol.Stage.CREDENTIALS && prompt.codes().isEmpty()) {
            var form = new LoginScreen(parent, connection, listener, challenge);
            form.show(form);
        }
        if (!(mc.screen instanceof DeviceScreen screen) || screen.connection != connection || !screen.challenge.equals(challenge)
                || !screen.canSubmit()) {
            connection.disconnect(Component.translatable("securelogin.cancelled"));
            return;
        }
        switch (prompt.stage()) {
            case CHECK_DEVICE -> screen.fail("securelogin.denied");
            case CREDENTIALS -> {
                if (screen instanceof LoginScreen form && prompt.codes().isEmpty()) form.answerCredentials(ctx, query);
                else if (screen instanceof PasswordResetScreen reset && !reset.settingPassword) reset.answer(ctx, query);
                else screen.fail("securelogin.denied");
            }
            case RESET_PASSWORD -> {
                if (screen instanceof PasswordResetScreen reset && challenge.mode() == Mode.LOGIN) {
                    if (reset.settingPassword) reset.answer(ctx, query);
                    else if (reset.sent) {
                        reset.show(new PasswordResetScreen(reset, true));
                        LoginProtocol.respondWait(ctx, query);
                    } else screen.fail("securelogin.denied");
                } else screen.fail("securelogin.denied");
            }
            case SAVE_CODES -> {
                if (screen instanceof RecoveryCodesScreen codes && prompt.codes().isEmpty()) codes.answer(ctx, query);
                else if (screen instanceof LoginScreen form && form.sent && challenge.mode() != Mode.LOGIN
                        && CredentialInput.validCodes(prompt.codes())) {
                    var codes = new RecoveryCodesScreen(form, prompt.codes());
                    form.show(codes);
                    if (mc.screen == codes) LoginProtocol.respondWait(ctx, query);
                } else screen.fail("securelogin.denied");
            }
            case WAIT_DEVICE, WAIT_REPLACE -> {
                boolean replacement=prompt.stage()==LoginProtocol.Stage.WAIT_REPLACE;
                if (!(screen instanceof WaitingScreen w && w.replacement==replacement))
                    screen.show(new WaitingScreen(screen,replacement));
                LoginProtocol.respondWait(ctx,query);
            }
            case RECOVERY, RECOVERY_ONLINE -> {
                if (screen instanceof RecoveryScreen recovery && prompt.codes().isEmpty()) {
                    recovery.onlineAvailable = prompt.stage() == LoginProtocol.Stage.RECOVERY_ONLINE;
                    recovery.answer(ctx, query);
                }
                else if (screen instanceof LoginScreen form && form.sent && challenge.mode() == Mode.LOGIN && prompt.codes().isEmpty()) {
                    var recovery = new RecoveryScreen(form, prompt.stage()==LoginProtocol.Stage.RECOVERY_ONLINE);
                    form.show(recovery);
                    if (mc.screen == recovery) LoginProtocol.respondWait(ctx, query);
                } else screen.fail("securelogin.denied");
            }
        }
    }

    private void answerCredentials(NetworkEvent.Context ctx, UUID query) {
        if (signature == null || sent) {
            LoginProtocol.respondWait(ctx, query);
            return;
        }
        try {
            sent = true;
            LoginProtocol.submit(ctx, query, challenge, password.getValue(), invite == null ? "" : invite.getValue(), publicKey, signature);
        } finally {
            clearSecrets();
        }
    }

    private int rows() {
        return switch (challenge.mode()) {
            case INVITE -> 3;
            case REGISTER, MIGRATE -> 2;
            case LOGIN -> 1;
        };
    }

    private int top() {
        int contentHeight = 143 + 33 * (rows()-1) + (challenge.mode() == Mode.LOGIN ? 20 : 0);
        return Math.max(9, (height-contentHeight)/2);
    }

    @Override protected void init() {
        int fieldWidth = Math.min(296, width - 20);
        int x = (width - fieldWidth) / 2;
        int y = top() + 64;
        password = field("securelogin.password", registration ? "new_password" : "password", x, y, fieldWidth, password);
        if (registration) {
            confirmation = field("securelogin.confirm_password", "confirm_password", x, y + 33, fieldWidth, confirmation);
            if (challenge.mode() == Mode.INVITE)
                invite = field("securelogin.invite_required_label", "invite", x, y + 66, fieldWidth, invite);
        } else if (challenge.mode() == Mode.MIGRATE) {
            invite = field("securelogin.binding_token", "binding", x, y + 33, fieldWidth, invite);
        }
        int row = top() + 118 + 33 * (rows() - 1);
        submit = addRenderableWidget(Button.builder(title, button -> submit()).bounds(x, row, fieldWidth / 2 - 2, 20).build(AuthPanel.Control::primary));
        submit.active = !submitted;
        addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> onClose())
                .bounds(x + fieldWidth / 2 + 2, row, fieldWidth / 2 - 2, 20).build(AuthPanel.Control::new));
        if (challenge.mode() == Mode.LOGIN) {
            addRenderableWidget(Button.builder(Component.translatable("securelogin.forgot"), b -> {
                if (!submitted && canSubmit()) show(new PasswordResetScreen(this, false));
            }).bounds(x, row + 22, fieldWidth, 18).build(AuthPanel.Control::new));
        }
        setInitialFocus(password);
    }

    private SecretEditBox field(String label, String hint, int x, int y, int width, SecretEditBox old) {
        var box = new SecretEditBox(font, x, y, width, Component.translatable(label), hint, key -> errorKey = key);
        if (old != null) box.takeValueFrom(old);
        box.setEditable(!submitted);
        addRenderableWidget(box.visibilityButton());
        return addRenderableWidget(box);
    }

    private void submit() {
        if (submitted) return;
        if (!canSubmit()) {
            clearSecrets();
            fail("securelogin.tls_required");
            return;
        }
        if (password.rejectedInput() || (confirmation != null && confirmation.rejectedInput()) || (invite != null && invite.rejectedInput())) {
            errorKey = "securelogin.input_rejected";
            return;
        }
        String token = invite == null ? "" : invite.getValue();
        errorKey = CredentialInput.error(password.getValue(), confirmation == null ? "" : confirmation.getValue(),
                token, !registration, challenge.mode() == Mode.INVITE);
        if (errorKey == null && challenge.mode() == Mode.MIGRATE && !CredentialInput.validToken(token)) {
            errorKey = "securelogin.binding_invalid";
        }
        if (errorKey != null) return;
        submitted = true;
        submit.active = false;
        password.setEditable(false);
        if (confirmation != null) {
            confirmation.setValue("");
            confirmation.setEditable(false);
        }
        if (invite != null) invite.setEditable(false);
        // The worker receives no passwords or recovery codes. Recheck the live TLS peer before using its proof.
        sign(this, (key, proof) -> {
            publicKey = key;
            signature = proof;
        }, () -> { clearSecrets(); fail("securelogin.key_unavailable"); });
    }

    private static void sign(DeviceScreen screen, BiConsumer<byte[], byte[]> ready, Runnable unavailable) {
        var client = Minecraft.getInstance();
        Path game = client.gameDirectory.toPath();
        var challenge = screen.challenge;
        try {
            KEY_WORKER.execute(() -> {
                try {
                    var key = new DeviceKeyStore(DeviceStorage.directory(game)).loadOrCreate(
                            challenge.serverFingerprint(), challenge.accountId());
                    byte[] encoded = key.getPublic().getEncoded();
                    var signer = Signature.getInstance("Ed25519");
                    signer.initSign(key.getPrivate());
                    signer.update(challenge.signingBytes(encoded));
                    byte[] proof = signer.sign();
                    client.execute(() -> { if (screen.canSubmit()) ready.accept(encoded, proof); });
                } catch (Exception e) {
                    client.execute(() -> { if (screen.canSubmit()) unavailable.run(); });
                }
            });
        } catch (RejectedExecutionException busy) {
            unavailable.run();
        }
    }

    private void clearSecrets() {
        if (password != null) password.setValue("");
        if (confirmation != null) confirmation.setValue("");
        if (invite != null) invite.setValue("");
        signature = null;
        publicKey = null;
    }

    @Override public void removed() { clearSecrets(); }

    @Override public void onClose() {
        clearSecrets();
        super.onClose();
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == 257 || key == 335) {
            submit();
            return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override public void tick() {
        super.tick();
        password.tick();
        if (confirmation != null) confirmation.tick();
        if (invite != null) invite.tick();
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        renderBackground(g);
        panel.draw(g, width, height, top(), submit.getY() + (challenge.mode() == Mode.LOGIN ? 40 : 20), 310);
        int y = top();
        AuthPanel.title(g, font, title, width / 2, y, AuthPanel.TEXT);
        int textWidth = Math.min(296, width - 20);
        int left = (width-textWidth)/2;
        avatar.card(g, font, left, y+16, textWidth, 24, Component.literal(destination));
        label(g, password);
        if (confirmation != null) label(g, confirmation);
        if (invite != null) label(g, invite);
        String hint = submitted ? "securelogin.wait" : errorKey;
        if (hint == null) hint = switch (challenge.mode()) {
            case REGISTER, INVITE -> "securelogin.password_length";
            case MIGRATE -> "securelogin.device_check_pending";
            case LOGIN -> "securelogin.login_next_step";
        };
        if (hint != null) {
            int lineY = submit.getY() - 25;
            for (var line : font.split(Component.translatable(hint), textWidth)) {
                g.drawCenteredString(font, line, width / 2, lineY, errorKey == null ? AuthPanel.SECONDARY : AuthPanel.ERROR);
                lineY += font.lineHeight;
            }
        }
        super.render(g, mouseX, mouseY, delta);
        if (mouseX >= left && mouseX < left+textWidth && mouseY >= y+16 && mouseY < y+50
                && font.width(destination) > textWidth-43) {
            g.renderTooltip(font, Component.literal(destination), mouseX, mouseY);
        }
    }

    private void label(GuiGraphics g, SecretEditBox box) {
        g.drawString(font, box.getMessage(), box.getX(), box.getY() - 10, AuthPanel.TEXT);
    }
}
