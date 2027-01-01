package com.securelogin.client;

/** Advisory only. Leave the password, its length and its exact comparison to the existing form. */
final class PasswordSpaceWarning {
    private PasswordSpaceWarning() {}

    static boolean shouldShow(String hintKey, String value) {
        if (!"new_password".equals(hintKey) && !"confirm_password".equals(hintKey)) return false;
        return !value.isEmpty() && (Character.isSpaceChar(value.codePointAt(0))
                || Character.isSpaceChar(value.codePointBefore(value.length())));
    }
}
