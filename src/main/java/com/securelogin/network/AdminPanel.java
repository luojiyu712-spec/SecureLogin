package com.securelogin.network;

import java.util.List;
import java.util.UUID;

public final class AdminPanel {
    public static final int PAGE_SIZE = 4;
    public static final UUID OPEN = new UUID(0, 0);
    public enum Action { SEARCH, PREV, NEXT, SELECT, BACK, LOCK, UNLOCK, REVOKE, BLOCK }
    public record Request(UUID nonce, Action action, int index, String filter) {}
    public record Row(UUID id, String name, String status) {}
    public record Query(String filter, int accountsPage, String account, int devicesPage) {
        public boolean directory() { return account.isEmpty(); }
        public int page() { return directory() ? accountsPage : devicesPage; }
    }
    public record Page(String status, int trusted, boolean totp, List<Row> rows, boolean more) {}
    public record View(UUID nonce, UUID replyTo, Query query, Page page, String notice) {}

    private AdminPanel() {}
}
