package com.securelogin.client;

import java.time.Instant;
import java.util.UUID;

/** A pre-upgrade JOINED row has no device information. Never infer it from today's devices. */
record LoginHistoryRow(Instant at, String event, UUID device, String name, String method, boolean takeover) {
    static LoginHistoryRow parse(String row) {
        String[] f = row.split("[|]", -1);
        if (f.length < 2 || !f[1].matches("[A-Z_]{1,32}")) return null;
        Instant at;
        try {
            at = Instant.ofEpochMilli(Long.parseLong(f[0]));
        } catch (NumberFormatException badTime) {
            return null;
        }
        var basic = new LoginHistoryRow(at, f[1], null, "", "", false);
        if (f.length != 6 || !"JOINED".equals(f[1]) || f[2].length() != 36
                || f[3].isBlank() || f[3].length() > 32 || f[3].codePoints().anyMatch(c ->
                Character.isISOControl(c) || Character.getType(c) == Character.FORMAT || c == '§'
                        || c == 0x2028 || c == 0x2029)
                || !f[4].matches("[A-Z_]{1,24}") || !f[5].matches("[01]")) return basic;
        try {
            var id = UUID.fromString(f[2]);
            if (!id.toString().equals(f[2])) return basic;
            return new LoginHistoryRow(at, f[1], id, f[3], f[4], "1".equals(f[5]));
        } catch (IllegalArgumentException malformed) {
            return basic;
        }
    }
}
