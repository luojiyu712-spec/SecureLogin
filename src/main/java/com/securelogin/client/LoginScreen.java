package com.securelogin.client;

import com.securelogin.mixin.ClientLoginDataAccessor;
import com.securelogin.mixin.ConnectScreenAccessor;
import com.securelogin.network.DeviceChallenge;
import com.securelogin.network.DeviceChallenge.Mode;
import com.securelogin.network.LoginProtocol;
import java.nio.file.Path;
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
import net.minecraft.network.chat.Component;
import net.minecraftforge.network.NetworkEvent;

import static com.securelogin.client.AuthPanel.*;

public final class LoginScreen extends DeviceScreen {
    static final ThreadPoolExecutor KEY_WORKER = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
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
    private final CredentialCorrection correction = new CredentialCorrection(key -> errorKey = key);
    private boolean submitted;
    private boolean sent;
    private byte[] publicKey;
    private byte[] signature;
    private DeviceKeyStore.Registration pendingRegistration;
    DeviceKeyStore.Source keyChoice = DeviceKeyStore.Source.ACTIVE;
    DeviceKeyStore.ChoiceRequired observed;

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
            var form = new LoginScreen(probe.parent, connection, listener, challenge);
            probe.show(probe.choice != null ? new DeviceRecoveryScreen(form, probe.choice) : form);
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
                else if (screen instanceof DeviceRecoveryScreen && prompt.codes().isEmpty()) LoginProtocol.respondWait(ctx, query);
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
                    // Transfer ownership before setScreen calls removed() on the form.
                    var codes = new RecoveryCodesScreen(form, prompt.codes(), form.takeRegistration());
                    form.show(codes);
                    if (mc.screen == codes) LoginProtocol.respondWait(ctx, query);
                    else codes.abandonRegistration();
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

    @Override protected void init() {
        layout(title, 296, switch (rows()) { case 1 -> 192; case 2 -> 218; default -> 228; });
        int y = top + (rows() == 3 ? 44 : rows() == 2 ? 53 : 60);
        int step = rows() == 3 ? 32 : 37;
        password = field("securelogin.password", registration ? "new_password" : "password", y, password);
        if (registration) {
            confirmation = field("securelogin.confirm_password", "confirm_password", y + step, confirmation);
            if (challenge.mode() == Mode.INVITE)
                invite = field("securelogin.invite_required_label", "invite", y + 2 * step, invite);
        } else if (challenge.mode() == Mode.MIGRATE) {
            invite = field("securelogin.binding_token", "binding", y + step, invite);
        }
        if (challenge.mode() == Mode.LOGIN) {
            var forgot = Component.translatable("securelogin.forgot");
            int w = font.width(forgot) + 10;
            addRenderableWidget(Button.builder(forgot, b -> {
                if (!submitted && canSubmit()) show(new PasswordResetScreen(this, false));
            }).bounds(left + inner - w, y - 14, w, 14).build(builder -> new Control(builder, null, Style.GHOST, false)));
        }
        submit = actions(title, registration ? Icon.PERSON : Icon.UNLOCK, this::submit);
        submit.active = !submitted;
        setInitialFocus(password);
    }

    private SecretEditBox field(String label, String hint, int y, SecretEditBox old) {
        var box = new SecretEditBox(font, left, y, inner, Component.translatable(label), hint, correction);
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
        var rejected = SecretEditBox.firstRejected(password, confirmation, invite);
        if (rejected != null) {
            rejectInput(correction, "securelogin.input_rejected", rejected);
            return;
        }
        String token = invite == null ? "" : invite.getValue();
        String invalid = CredentialInput.error(password.getValue(), confirmation == null ? "" : confirmation.getValue(),
                token, !registration, challenge.mode() == Mode.INVITE);
        if (invalid == null && challenge.mode() == Mode.MIGRATE && !CredentialInput.validToken(token)) {
            invalid = "securelogin.binding_invalid";
        }
        if (invalid != null) {
            rejectInput(correction, invalid, CredentialFocus.target(invalid, password, confirmation, invite));
            return;
        }
        correction.clear();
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
        var source = screen instanceof LoginScreen form ? form.keyChoice : DeviceKeyStore.Source.ACTIVE;
        var observed = screen instanceof LoginScreen form ? form.observed : null;
        try {
            KEY_WORKER.execute(() -> {
                try {
                    var store = new DeviceKeyStore(DeviceStorage.directory(game));
                    var proof = store.signLogin(challenge, source, observed);
                    try {
                        var session = new DeviceSession(store, challenge, proof, source, observed);
                        client.execute(() -> {
                            if (!screen.canSubmit()) {
                                discardRegistration(proof.registration());
                                return;
                            }
                            if (screen instanceof LoginScreen form) form.pendingRegistration = proof.registration();
                            session.attach(screen.connection);
                            ready.accept(proof.key(), proof.signature());
                        });
                    } catch (RuntimeException | LinkageError failure) {
                        if (proof.registration() != null) proof.registration().release();
                        throw failure;
                    }
                } catch (DeviceKeyStore.ChoiceRequired choice) {
                    if (source == DeviceKeyStore.Source.ACTIVE)
                        client.execute(() -> chooseKey(screen, choice, unavailable));
                    else client.execute(() -> { if (screen.canSubmit()) screen.fail("securelogin.key_locked"); });
                } catch (DeviceKeyStore.Changed | DeviceKeyStore.Busy conflict) {
                    client.execute(() -> {
                        if (!screen.canSubmit()) return;
                        if (screen instanceof LoginScreen form) form.clearSecrets();
                        screen.fail(conflict instanceof DeviceKeyStore.Busy
                                ? "securelogin.key_busy" : "securelogin.key_changed");
                    });
                } catch (Exception | LinkageError e) {
                    client.execute(() -> { if (screen.canSubmit()) unavailable.run(); });
                }
            });
        } catch (RejectedExecutionException busy) {
            unavailable.run();
        }
    }

    private static void chooseKey(DeviceScreen screen, DeviceKeyStore.ChoiceRequired observed, Runnable requestPassword) {
        if (!screen.canSubmit()) return;
        if (screen instanceof DeviceCheckScreen probe) {
            probe.choice = observed;
            requestPassword.run();
        } else if (screen instanceof LoginScreen form
                && screen.connection.getPacketListener() instanceof ClientHandshakePacketListenerImpl listener) {
            form.clearSecrets();
            var fresh = new LoginScreen(screen.parent, screen.connection, listener, screen.challenge);
            screen.show(new DeviceRecoveryScreen(fresh, observed));
        }
    }

    private void clearSecrets() {
        if (password != null) password.setValue("");
        if (confirmation != null) confirmation.setValue("");
        if (invite != null) invite.setValue("");
        signature = null;
        publicKey = null;
    }

    private DeviceKeyStore.Registration takeRegistration() {
        var pending = pendingRegistration;
        pendingRegistration = null;
        return pending;
    }

    static void discardRegistration(DeviceKeyStore.Registration pending) {
        if (pending == null) return;
        try {
            KEY_WORKER.execute(pending::discard);
        } catch (RejectedExecutionException busy) {
            pending.release();
            System.getLogger("SecureLogin").log(System.Logger.Level.WARNING,
                    "Device worker busy. Temporary registration file retained.");
        }
    }

    @Override public void removed() {
        clearSecrets();
        discardRegistration(takeRegistration());
    }

    @Override public void onClose() {
        clearSecrets();
        discardRegistration(takeRegistration());
        super.onClose();
    }

    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (PasswordFormEnter.isEnter(key)) {
            if (submitted) return true;
            if (!registration) {
                submit();
                return true;
            }
            boolean handled = invite == null
                    ? SecretEditBox.handleEnter(this, this::submit, password, confirmation)
                    : SecretEditBox.handleEnter(this, this::submit, password, confirmation, invite);
            if (handled) return true;
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    @Override public void tick() {
        super.tick();
        password.tick();
        if (confirmation != null) confirmation.tick();
        if (invite != null) invite.tick();
    }

    private Component visibleError() {
        if (submitted) return null;
        if (errorKey != null) return Component.translatable(errorKey);
        return SecretEditBox.confirmationWarning(password, confirmation);
    }

    @Override protected void renderContent(GuiGraphics g, int mx, int my) {
        int face = rows() == 3 ? 18 : 24;
        int cardHeight = face + 10;
        avatar.card(g, font, left, top, inner, face, Component.literal(destination), 21);
        Icon.LOCK.draw(g, left + inner - 20, top + cardHeight / 2 - 6, MINT);
        if (mx >= left && mx < left + inner && my >= top && my < top + cardHeight
                && font.width(destination) > inner - face - 40) {
            setTooltipForNextRenderPass(Component.literal(destination));
        }
        Component error = visibleError();
        String hint = submitted ? "securelogin.wait" : switch (challenge.mode()) {
            case REGISTER, INVITE -> "securelogin.password_length";
            case MIGRATE -> "securelogin.device_check_pending";
            case LOGIN -> "securelogin.login_next_step";
        };
        int y = submit.getY() - (rows() == 3 ? 23 : 27);
        paragraph(g, error == null ? Component.translatable(hint) : error, y, error == null ? MUTED : ROSE);
    }
}
