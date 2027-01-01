package com.securelogin.client;

import com.securelogin.network.Center;
import com.securelogin.network.CenterProtocol;
import com.securelogin.network.DeviceChallenge;
import io.netty.util.AttributeKey;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

/** Bound to the proof actually submitted on one connection. No private keys are cached in PLAY. */
final class DeviceSession {
    private static final AttributeKey<DeviceSession> KEY = AttributeKey.valueOf("securelogin.client-device");
    private static final ThreadPoolExecutor BACKUPS = new ThreadPoolExecutor(0, 1, 20, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(2), task -> {
                var thread = new Thread(task, "SecureLogin verified backup");
                thread.setDaemon(true);
                return thread;
            });
    private final DeviceKeyStore store;
    private final String fingerprint;
    private final UUID account;
    private final byte[] current;
    private final DeviceKeyStore.Protection protection;
    private final String fileDigest;
    private final boolean promoteOnJoin;
    private final DeviceKeyStore.Sidecars declined;
    private final DeviceKeyStore.ChoiceRequired restore;
    private Rotation rotation;

    private record Rotation(UUID nonce, UUID device, byte[] key) {}

    DeviceSession(DeviceKeyStore store, DeviceChallenge challenge, DeviceKeyStore.LoginProof proof,
                  DeviceKeyStore.Source source, DeviceKeyStore.ChoiceRequired observed) {
        this.store = store;
        fingerprint = challenge.serverFingerprint();
        account = challenge.accountId();
        current = proof.key().clone();
        protection = proof.protection();
        fileDigest = proof.fileDigest();
        promoteOnJoin = source == DeviceKeyStore.Source.RECOVER || source == DeviceKeyStore.Source.PENDING;
        declined = source == DeviceKeyStore.Source.ORIGINAL && observed instanceof DeviceKeyStore.PendingChoice pending
                ? pending.sidecars : null;
        restore = source == DeviceKeyStore.Source.BACKUP ? observed : null;
    }

    void attach(Connection connection) {
        connection.channel().attr(KEY).set(this);
    }

    static DeviceSession attached(Connection connection) {
        return connection == null || connection.channel() == null ? null : connection.channel().attr(KEY).get();
    }

    DeviceKeyStore.Check inspect() {
        return store.inspect(fingerprint, account, current);
    }

    static String protection(Connection c) {
        var session = attached(c);
        if (session == null) return "protection_unknown";
        return switch (session.protection) {
            case TPM -> "protection_tpm";
            case DPAPI -> "protection_dpapi";
            case ANDROID_APP -> "protection_android_app";
            case ANDROID_KEYSTORE -> "protection_android_keystore";
            case ANDROID_HARDWARE -> "protection_android_hardware";
            case LINUX_TPM -> "protection_linux_tpm";
            case MAC_KEYCHAIN -> "protection_mac_keychain";
            case MAC_ENCLAVE -> "protection_mac_enclave";
            case FILE -> "protection_file";
        };
    }

    static void joined(Connection c) {
        if (c == null) return;
        var session = c.channel().attr(KEY).get();
        if (session == null) return;
        // Local replacements and backups require the server to have accepted this connection.
        if (session.promoteOnJoin) session.finish(c, session.current, Completion.PROMOTE);
        else if (session.restore != null) session.finish(c, session.current, Completion.RESTORE);
        else if (session.declined != null) session.finish(c, session.current, Completion.KEEP_ORIGINAL);
        else if (session.protection != DeviceKeyStore.Protection.FILE) session.backup(c, session.current, session.fileDigest);
    }

    static void rotate(SecurityScreen screen, Connection c, Center.View view, String password) {
        var session = c.channel().attr(KEY).get();
        if (session == null || !DeviceScreen.matchesPeer(c, session.fingerprint) || session.rotation != null) {
            screen.rotationFailed();
            return;
        }
        var mc = Minecraft.getInstance();
        try {
            LoginScreen.KEY_WORKER.execute(() -> {
                byte[] staged = null;
                try {
                    var signed = session.store.signRotation(session.fingerprint, session.account, session.current,
                            view.nonce(), view.device());
                    staged = signed.key();
                    var pending = new Rotation(view.nonce(), view.device(), staged);
                    mc.execute(() -> {
                        if (mc.screen != screen || mc.getConnection() == null || mc.getConnection().getConnection() != c
                                || !DeviceScreen.matchesPeer(c, session.fingerprint)) {
                            session.finish(c, pending.key(), Completion.DISCARD);
                            return;
                        }
                        session.rotation = pending;
                        CenterProtocol.request(c, new Center.Request(view.nonce(), Center.Action.ROTATE_KEY, 0,
                                view.device(), password, signed.proof()));
                    });
                } catch (Exception | LinkageError failed) {
                    if (staged != null) session.finish(c, staged, Completion.DISCARD);
                    boolean busy = failed instanceof DeviceKeyStore.Busy;
                    mc.execute(() -> screen.rotationFailed(busy));
                }
            });
        } catch (RejectedExecutionException busy) {
            screen.rotationFailed();
        }
    }

    static boolean receipt(Connection c, Center.View view) {
        var session = c.channel().attr(KEY).get();
        if (session == null || session.rotation == null) return false;
        var pending = session.rotation;
        boolean accepted = "key_rotated".equals(view.notice());
        if ((!accepted && !"denied".equals(view.notice())) || !view.device().equals(pending.device())
                || !view.rows().equals(List.of(pending.nonce().toString()))) return false;
        session.rotation = null;
        session.finish(c, pending.key(), accepted ? Completion.PROMOTE : Completion.DISCARD);
        return true;
    }

    private enum Completion { PROMOTE, KEEP_ORIGINAL, DISCARD, RESTORE }

    private static void warn(Connection c, String reason) {
        var mc = Minecraft.getInstance();
        mc.execute(() -> {
            if (mc.getConnection() == null || mc.getConnection().getConnection() != c || mc.player == null) return;
            mc.player.displayClientMessage(Component.translatable(reason), false);
        });
    }

    private void backup(Connection c, byte[] key, String digest) {
        if (digest == null) return;
        try {
            BACKUPS.execute(() -> {
                try {
                    store.refreshBackup(fingerprint, account, key, digest);
                } catch (Exception | LinkageError failed) {
                    warn(c, "securelogin.backup_failed");
                }
            });
        } catch (RejectedExecutionException busy) {
            warn(c, "securelogin.backup_failed");
        }
    }

    private void finish(Connection c, byte[] key, Completion action) {
        String failure = action == Completion.RESTORE ? "securelogin.restore_failed" : "securelogin.key_pending_retry";
        try {
            LoginScreen.KEY_WORKER.execute(() -> {
                try {
                    switch (action) {
                        case PROMOTE -> backup(c, key, store.promote(fingerprint, account, key));
                        case KEEP_ORIGINAL -> {
                            store.keepOriginal(fingerprint, account, current, declined);
                            backup(c, current, fileDigest);
                        }
                        case DISCARD -> store.discard(fingerprint, account, key);
                        case RESTORE -> store.restoreBackup(fingerprint, account, key, restore);
                    }
                } catch (Exception | LinkageError failed) {
                    warn(c, failure);
                }
            });
        } catch (RejectedExecutionException busy) {
            warn(c, failure);
        }
    }
}
