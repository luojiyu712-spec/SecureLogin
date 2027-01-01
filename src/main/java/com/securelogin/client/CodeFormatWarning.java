package com.securelogin.client;

/** Advisory only. Declaration order is the display priority, highest first. */
enum CodeFormatWarning {
    LINE_BREAK("securelogin.code_line_break", "securelogin.code_at_line_break"),
    EDGE_SPACE("securelogin.code_edge_space", "securelogin.code_at_space"),
    INNER_SPACE("securelogin.code_inner_space", "securelogin.code_at_space"),
    INVISIBLE("securelogin.code_invisible", "securelogin.code_at_invisible"),
    FULLWIDTH_DIGIT("securelogin.code_fullwidth_digit", "securelogin.code_at_fullwidth_digit");

    private final String key;
    private final String positionKey;

    CodeFormatWarning(String key, String positionKey) {
        this.key = key;
        this.positionKey = positionKey;
    }

    String messageKey(boolean rejected) {
        return rejected && this == LINE_BREAK ? "securelogin.code_line_rejected" : key;
    }

    /** One-based code point index, consistent with CodeLength. Never retain the input. */
    record Match(CodeFormatWarning warning, int position) {
        String positionKey() {
            return warning.positionKey;
        }
    }

    /** Only the current target and the number of other affected code points. */
    record Summary(Match first, int remaining) {}

    static CodeFormatWarning detect(String hintKey, String value) {
        Match match = locate(hintKey, value);
        return match == null ? null : match.warning();
    }

    static Match locate(String hintKey, String value) {
        Summary summary = summarize(hintKey, value);
        return summary == null ? null : summary.first();
    }

    private static boolean isCodeField(String hintKey) {
        return "six".equals(hintKey) || "factor".equals(hintKey)
                || "invite".equals(hintKey) || "binding".equals(hintKey);
    }

    private static boolean lineBreak(int c) {
        return c == '\r' || c == '\n' || c == '\u0085' || c == '\u2028' || c == '\u2029';
    }

    // Rejected text may exceed the edit limit. Only its line-break notice applies.
    static boolean rejectedLineBreak(String hintKey, String text) {
        if (!isCodeField(hintKey)) return false;
        for (int i = 0; i < text.length(); i++) {
            if (lineBreak(text.charAt(i))) return true;
        }
        return false;
    }

    static Summary summarize(String hintKey, String value) {
        if (value == null || value.isEmpty() || !isCodeField(hintKey)) return null;

        Match best = null;
        int count = 0;
        for (int i = 0, position = 1; i < value.length(); position++) {
            int c = value.codePointAt(i);
            i += Character.charCount(c);
            // U+2028 and U+2029 are also space characters. Count each code point once.
            CodeFormatWarning cause;
            if (lineBreak(c)) cause = LINE_BREAK;
            else if (Character.isSpaceChar(c)) cause = position == 1 || i == value.length() ? EDGE_SPACE : INNER_SPACE;
            else if (isInvisible(c)) cause = INVISIBLE;
            else if (c >= '\uff10' && c <= '\uff19') cause = FULLWIDTH_DIGIT;
            else continue;
            count++;
            // Keep the earliest occurrence when priorities are equal.
            if (best == null || cause.compareTo(best.warning()) < 0) best = new Match(cause, position);
        }
        return best == null ? null : new Summary(best, count - 1);
    }

    private static boolean isInvisible(int c) {
        // Format controls include zero-width spaces, joiners, direction marks and BOM.
        if (Character.getType(c) == Character.FORMAT) return true;
        // Include blank fillers, the combining grapheme joiner and variation selectors,
        // without treating ordinary combining accents or supplementary letters as invisible.
        return switch (c) {
            case 0x034F, 0x115F, 0x1160, 0x2800, 0x3164, 0xFFA0,
                    0x180B, 0x180C, 0x180D, 0x180F -> true;
            default -> (c >= 0xFE00 && c <= 0xFE0F) || (c >= 0xE0100 && c <= 0xE01EF);
        };
    }
}
