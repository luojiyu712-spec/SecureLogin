package com.securelogin.client;

/** Map a local validation result to its field, without reading or retaining credentials. */
final class CredentialFocus {
    private CredentialFocus() {}

    static <T> T target(String error, T password, T confirmation, T token) {
        if (error == null) return null;
        return switch (error) {
            case "securelogin.password_length" -> password;
            case PasswordConfirmation.ERROR -> confirmation;
            case "securelogin.invite_missing", "securelogin.invite_invalid", "securelogin.binding_invalid" -> token;
            default -> null;
        };
    }
}
