package com.securelogin.client;

/** Display only. Submission still uses CredentialInput with both original strings. */
final class PasswordConfirmation {
    static final String ERROR = "securelogin.password_mismatch";

    private PasswordConfirmation() {}

    static boolean shouldWarn(String password, String confirmation, boolean confirmationFocused) {
        if (password.isEmpty() || confirmation.isEmpty()) return false;
        // Wait for the full character count or a focus change, without checking prefixes.
        if (confirmationFocused && confirmation.codePointCount(0, confirmation.length())
                < password.codePointCount(0, password.length())) return false;
        return !password.equals(confirmation);
    }
}
