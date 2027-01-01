package com.securelogin.server;

import java.util.concurrent.TimeUnit;

/** Per online session, used on the server thread. Suppression only affects chat. */
final class LoginNotices {
    private boolean warned;
    private long lastWarning;

    String next(String event, long now) {
        if ("PASSWORD_RESET".equals(event)) return "reset";
        String key = switch (event) {
            case "CREDENTIAL_DENIED" -> "credentials";
            case "SECOND_FACTOR_DENIED" -> "factor";
            default -> null;
        };
        if (key == null || (warned && now - lastWarning < TimeUnit.MINUTES.toNanos(1))) return null;
        warned = true;
        lastWarning = now;
        return key;
    }
}
