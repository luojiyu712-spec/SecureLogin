package com.securelogin.client;

/** Local feedback for a new password. Store only the count and the result, never the input. */
record PasswordLength(int count, State state) {
    static final int MIN = 12;
    static final int MAX = 128;

    enum State { TOO_SHORT, IN_RANGE, TOO_LONG, INVALID }

    static PasswordLength measure(String value) {
        int count = 0;
        boolean malformed = false;
        for (int i = 0; i < value.length(); count++) {
            int cp = value.codePointAt(i);
            if (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE) malformed = true;
            i += Character.charCount(cp);
        }
        State state = malformed ? State.INVALID : count < MIN ? State.TOO_SHORT
                : count > MAX ? State.TOO_LONG : State.IN_RANGE;
        return new PasswordLength(count, state);
    }
}
