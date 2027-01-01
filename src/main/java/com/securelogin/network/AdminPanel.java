package com.securelogin.network;

import java.util.List;
import java.util.UUID;

public final class AdminPanel {
    public static final int PAGE_SIZE = 4;
    public static final int SESSION_PAGE_SIZE = 8;
    public static final int AUDIT_LIMIT = 50;
    public static final UUID OPEN = new UUID(0, 0);
    public enum Action {
        SEARCH, PREV, NEXT, SELECT, BACK, LOCK, UNLOCK, REVOKE, BLOCK,
        AUDIT, SESSIONS, INVITE, ENROLL, RECOVERY, RELOAD
    }
    public record Request(UUID nonce, Action action, int index, String filter) {
        // BLOCK previously sent an empty filter. The marker cannot be a player name.
        private static final String KICK = "!kick";
        public static Request blockAndKick(UUID nonce, int index) {
            return new Request(nonce, Action.BLOCK, index, KICK);
        }
        public boolean kickAfterBlock() { return action == Action.BLOCK && KICK.equals(filter); }
    }
    public record Row(UUID id, String name, String status) {}
    public record Query(String filter, int accountsPage, String account, int devicesPage) {
        public boolean directory() { return account.isEmpty(); }
        public int page() { return directory() ? accountsPage : devicesPage; }
    }
    public record Profile(UUID accountId, UUID minecraftId, boolean onlineMode, String status, int trusted, boolean totp) {}
    public record Page(Profile profile, List<Row> rows, boolean more) {
        public static final Page EMPTY = new Page(null, List.of(), false);
    }
    public sealed interface Report permits Audit, Sessions, Handoff {}
    public record Entry(long time, String action, String actor, String target) {}
    public record Audit(String name, List<Entry> entries) implements Report {}
    public record Sessions(int pending, int reservedOrOnline, int online, int page, List<String> players) implements Report {}
    public record Handoff(String name, String path) implements Report {}
    public record View(UUID nonce, UUID replyTo, Query query, Page page, String notice, Report report) {}

    private AdminPanel() {}
}
