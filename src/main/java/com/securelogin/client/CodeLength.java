package com.securelogin.client;

/** Length feedback only. The same number of digits, letters or spaces looks identical. */
record CodeLength(int count, int target, boolean dual) {
    private static final int OTP = 6;
    private static final int RECOVERY = 22;
    private static final int TOKEN = 32;

    static CodeLength measure(String hintKey, String value) {
        if (hintKey == null || value == null || value.isEmpty()) return null;
        int target = switch (hintKey) {
            case "six" -> OTP;
            case "factor" -> RECOVERY;
            case "invite", "binding" -> TOKEN;
            default -> 0;
        };
        if (target == 0) return null;
        int count = value.codePointCount(0, value.length());
        // A short entry could be either a complete OTP or the start of a recovery code.
        return new CodeLength(count, target, target == RECOVERY && count <= OTP);
    }

    boolean complete() {
        return count == target || (dual && count == OTP);
    }

    boolean tooLong() {
        return count > target;
    }

    String label() {
        String progress = count + "/" + target;
        return dual ? count + "/" + OTP + " · " + progress : progress;
    }
}
