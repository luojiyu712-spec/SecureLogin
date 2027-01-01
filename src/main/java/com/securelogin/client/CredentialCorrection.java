package com.securelogin.client;

import java.util.function.Consumer;

/** Tracks only the local message and its field. No credential or edit box is retained. */
final class CredentialCorrection {
    private final Consumer<String> display;
    private String error;
    private String owner;

    CredentialCorrection(Consumer<String> display) {
        this.display = display;
    }

    void report(String key, String field) {
        error = key;
        owner = field;
        display.accept(key);
    }

    void edited(String field, String value) {
        if (resolves(error, owner, field, value)) clear();
    }

    void clear() {
        report(null, null);
    }

    static boolean resolves(String error, String owner, String edited, String value) {
        if (error == null || owner == null || edited == null || value == null) return false;
        // Editing either password returns the comparison to the existing live warning.
        if (PasswordConfirmation.ERROR.equals(error)) {
            return "confirm_password".equals(owner)
                    && ("new_password".equals(edited) || "confirm_password".equals(edited));
        }
        if (!owner.equals(edited)) return false;
        boolean rejected = "securelogin.input_rejected".equals(error);
        return switch (edited) {
            case "password", "new_password", "current_password" ->
                    (rejected || "securelogin.password_length".equals(error))
                            && CredentialInput.error(value, "", "", true, false) == null;
            case "confirm_password" -> rejected && CredentialInput.error(value, "", "", true, false) == null;
            case "invite" -> (rejected || "securelogin.invite_missing".equals(error)
                    || "securelogin.invite_invalid".equals(error)) && CredentialInput.validToken(value);
            case "binding" -> (rejected || "securelogin.binding_invalid".equals(error)) && CredentialInput.validToken(value);
            case "factor" -> (rejected || "securelogin.recovery_invalid".equals(error)) && CredentialInput.validFactor(value);
            case "six" -> (rejected || "securelogin.center.six".equals(error)) && CredentialInput.validOtp(value);
            default -> false;
        };
    }
}
