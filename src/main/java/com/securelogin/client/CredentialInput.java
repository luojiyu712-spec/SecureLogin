package com.securelogin.client;

import java.util.HashSet;
import java.util.List;

final class CredentialInput {
    static String error(String password, String confirmation, String invite, boolean registered, boolean inviteRequired) {
        int count = password.codePointCount(0, password.length());
        if (count < 12 || count > 128 || password.codePoints().anyMatch(value -> value >= 0xd800 && value <= 0xdfff)) {
            return "securelogin.password_length";
        }
        if (!registered && !password.equals(confirmation)) return "securelogin.password_mismatch";
        if (!registered && inviteRequired && invite.isEmpty()) return "securelogin.invite_missing";
        if (!registered && !invite.isEmpty() && !validToken(invite)) return "securelogin.invite_invalid";
        return null;
    }

    static boolean validToken(String token) {
        return token.matches("[A-Za-z0-9_-]{32}");
    }

    static boolean validRecoveryCode(String code) {
        return code.matches("[A-Za-z0-9_-]{22}");
    }

    static boolean validOtp(String code) {
        return code.matches("[0-9]{6}");
    }

    static boolean validFactor(String code) {
        return validRecoveryCode(code) || validOtp(code);
    }

    static boolean validCodes(List<String> codes) {
        return codes.size() == 10 && codes.stream().allMatch(CredentialInput::validRecoveryCode)
                && new HashSet<>(codes).size() == codes.size();
    }

    private CredentialInput() {}
}
