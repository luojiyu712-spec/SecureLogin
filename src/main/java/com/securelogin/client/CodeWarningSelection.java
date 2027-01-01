package com.securelogin.client;

/** UTF-16 offsets for the single code point identified by the current warning. */
record CodeWarningSelection(int start, int end) {
    static CodeWarningSelection resolve(String hintKey, String value, CodeFormatWarning.Match warning) {
        if (warning == null || !warning.equals(CodeFormatWarning.locate(hintKey, value))) return null;
        int start = value.offsetByCodePoints(0, warning.position() - 1);
        return new CodeWarningSelection(start, value.offsetByCodePoints(start, 1));
    }
}
