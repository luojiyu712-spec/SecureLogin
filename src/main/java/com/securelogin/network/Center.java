package com.securelogin.network;

import java.util.List;
import java.util.UUID;

/** The account and current device are resolved from the authenticated PLAY connection. */
public final class Center {
    public enum Action {
        HOME, DEVICES, HISTORY, ALERTS, RENAME, REVOKE, PASSWORD, BEGIN_TOTP, CONFIRM_TOTP, DISABLE_TOTP, BEGIN_CODES, CONFIRM_CODES, UNBLOCK, ALLOW_PASSWORDLESS, REQUIRE_PASSWORD, DELETE_DEVICE;
        public boolean needsPassword() {
            return switch (this) {
                case RENAME, REVOKE, UNBLOCK, DELETE_DEVICE, ALLOW_PASSWORDLESS, REQUIRE_PASSWORD, PASSWORD, BEGIN_TOTP, DISABLE_TOTP, BEGIN_CODES -> true;
                default -> false;
            };
        }
    }
    public record Request(UUID nonce, Action action, int page, UUID target, String password, String value) {
        @Override public String toString() { return "Security center request " + action; }
    }
    public record View(UUID nonce, Action action, String account, UUID device, boolean enabled, int page,
                       boolean more, List<String> rows, String notice) {
        @Override public String toString() { return "Security center view " + action; }
    }
    private Center() {}
}
