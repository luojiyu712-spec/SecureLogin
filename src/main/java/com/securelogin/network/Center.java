package com.securelogin.network;

import java.util.List;
import java.util.UUID;

/** The account and current device are resolved from the authenticated PLAY connection. */
public final class Center {
    public static final String RECOVERY_LEFT_PREFIX = "RECOVERY_LEFT=";

    public enum Action {
        HOME, DEVICES, HISTORY, ALERTS, RENAME, REVOKE, PASSWORD, BEGIN_TOTP, CONFIRM_TOTP, DISABLE_TOTP, BEGIN_CODES, CONFIRM_CODES, UNBLOCK, ALLOW_PASSWORDLESS, REQUIRE_PASSWORD, DELETE_DEVICE,
        SIGN_OUT_OTHERS, ROTATE_KEY, DEVICE_HISTORY, PASSWORD_CLEAR_QUICK;
        public boolean changesPassword() {
            return this == PASSWORD || this == PASSWORD_CLEAR_QUICK;
        }
        public boolean needsPassword() {
            return switch (this) {
                case RENAME, REVOKE, UNBLOCK, DELETE_DEVICE, ALLOW_PASSWORDLESS, REQUIRE_PASSWORD, PASSWORD, PASSWORD_CLEAR_QUICK, BEGIN_TOTP, DISABLE_TOTP, BEGIN_CODES, SIGN_OUT_OTHERS, ROTATE_KEY -> true;
                default -> false;
            };
        }
    }
    public record Request(UUID nonce, Action action, int page, UUID target, String password, String value) {
        @Override public String toString() { return "Security center request " + action; }
    }
    public record View(UUID nonce, Action action, String account, UUID device, boolean enabled, int page,
                       boolean more, List<String> rows, String notice) {
        public boolean offersPasswordClear() {
            return action == Action.HOME && rows.contains(Action.PASSWORD_CLEAR_QUICK.name());
        }

        /** A missing or ambiguous count from a legacy or incompatible server is not a zero balance. */
        public int remainingCodes() {
            if (action != Action.HOME) return -1;
            int count = -1;
            for (String row : rows) {
                if (!row.startsWith(RECOVERY_LEFT_PREFIX)) continue;
                String value = row.substring(RECOVERY_LEFT_PREFIX.length());
                if (count >= 0 || !value.matches("[0-9]|10")) return -1;
                count = Integer.parseInt(value);
            }
            return count;
        }

        @Override public String toString() { return "Security center view " + action; }
    }
    private Center() {}
}
