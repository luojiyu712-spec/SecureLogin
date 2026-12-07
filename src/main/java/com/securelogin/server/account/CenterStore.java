package com.securelogin.server.account;

import com.securelogin.network.Center.*;
import java.sql.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** A pending change is held by one expiring connection-bound exchange. */
public final class CenterStore {
    public record Pending(UUID account, UUID device, byte[] seed, List<byte[]> hashes) {
        @Override public String toString() { return "Pending security change"; }
    }
    public record Result(View view, Pending pending) {}
    private static final int PAGE = 5;
    private final AccountStore accounts;
    CenterStore(AccountStore accounts) { this.accounts = accounts; }

    Result perform(AccountService.Ticket ticket, Request request, Pending pending, String newHash, BooleanSupplier live, Runnable invalidate) throws Exception {
        try (Connection db = accounts.connect()) {
            db.setAutoCommit(false);
            try {
                if (!live.getAsBoolean() || !accounts.eligible(db,ticket)) throw new SecurityException();
                if (pending != null && (!pending.account().equals(ticket.accountId()) || !pending.device().equals(ticket.deviceId())))
                    throw new SecurityException();
                String account = ticket.accountId().toString();
                boolean enabled = exists(db, account);
                Action action = request.action();
                List<String> rows = new ArrayList<>();
                int page = request.page();
                if (page < 0 || page > 1000000) throw new IllegalArgumentException();
                String notice = "";
                Pending next = null;
                boolean more = false;
                switch (action) {
                    case HOME, DEVICES, HISTORY, ALERTS -> { }
                    case BEGIN_TOTP -> {
                        if (enabled) throw new SecurityException();
                        byte[] seed = Totp.random(20);
                        rows.add(Totp.base32(seed));
                        next = new Pending(ticket.accountId(),ticket.deviceId(),seed,List.of());
                    }
                    case CONFIRM_TOTP -> {
                        if (enabled || pending == null || pending.seed() == null) throw new SecurityException();
                        long step = Totp.match(pending.seed(), request.value(), System.currentTimeMillis()/1000, -1);
                        if (step < 0) throw new SecurityException();
                        try (var add = db.prepareStatement("INSERT INTO account_totp VALUES(?,?,?)")) {
                            add.setString(1, account);
                            add.setBytes(2, accounts.totp.encrypt(ticket.accountId(), pending.seed()));
                            add.setLong(3, step);
                            add.executeUpdate();
                        }
                        enabled = true;
                    }
                    case DISABLE_TOTP -> {
                        if (!enabled) throw new SecurityException();
                        try (var remove = db.prepareStatement("DELETE FROM account_totp WHERE account_id=?")) {
                            remove.setString(1, account);
                            remove.executeUpdate();
                        }
                        enabled = false;
                    }
                    case BEGIN_CODES -> {
                        List<byte[]> hashes = new ArrayList<>();
                        while (rows.size() < 10) {
                            String code = Base64.getUrlEncoder().withoutPadding().encodeToString(Totp.random(16));
                            if (!rows.contains(code)) { rows.add(code); hashes.add(AccountStore.digest(code)); }
                        }
                        next = new Pending(ticket.accountId(),ticket.deviceId(),null,List.copyOf(hashes));
                    }
                    case CONFIRM_CODES -> {
                        if (pending == null || pending.hashes().size() != 10) throw new SecurityException();
                        try (var del = db.prepareStatement("DELETE FROM recovery_codes WHERE account_id=?");
                             var add = db.prepareStatement("INSERT INTO recovery_codes VALUES(?,?,?,NULL)")) {
                            del.setString(1, account); del.executeUpdate();
                            for (byte[] hash : pending.hashes()) {
                                add.setString(1,account); add.setBytes(2,hash); add.setLong(3,System.currentTimeMillis()); add.addBatch();
                            }
                            add.executeBatch();
                        }
                    }
                    case PASSWORD -> {
                        if (newHash == null) throw new SecurityException();
                        try (var edit = db.prepareStatement("UPDATE accounts SET password_hash=?,updated_at=? WHERE account_id=?")) {
                            edit.setString(1,newHash); edit.setLong(2,System.currentTimeMillis()); edit.setString(3,account); edit.executeUpdate();
                        }
                    }
                    case ALLOW_PASSWORDLESS, REQUIRE_PASSWORD -> {
                        boolean enable = action == Action.ALLOW_PASSWORDLESS;
                        try (var edit = db.prepareStatement("""
                                UPDATE trusted_devices SET passwordless=? WHERE account_id=? AND device_id=?
                                  AND device_status='TRUSTED' AND passwordless<>?
                                """)) {
                            edit.setBoolean(1, enable);
                            edit.setString(2, account);
                            edit.setString(3, request.target().toString());
                            edit.setBoolean(4, enable);
                            if (edit.executeUpdate() != 1) throw new SecurityException();
                        }
                    }
                    case UNBLOCK -> {
                        try (var edit = db.prepareStatement("""
                                UPDATE trusted_devices SET device_status='PENDING',revoked_at=NULL,revision=revision+1
                                WHERE account_id=? AND device_id=? AND device_status='BLOCKED'
                                """)) {
                            edit.setString(1, account);
                            edit.setString(2, request.target().toString());
                            if (edit.executeUpdate() != 1) throw new SecurityException();
                        }
                    }
                    case DELETE_DEVICE -> {
                        try (var edit = db.prepareStatement("DELETE FROM trusted_devices WHERE account_id=? AND device_id=?")) {
                            edit.setString(1, account);
                            edit.setString(2, request.target().toString());
                            if (edit.executeUpdate() != 1) throw new SecurityException();
                        }
                    }
                    case RENAME, REVOKE -> {
                        String name = request.value().strip();
                        boolean rename = action == Action.RENAME;
                        if (rename && (name.isEmpty() || name.length()>32 || name.codePoints().anyMatch(c ->
                                Character.isISOControl(c) || Character.getType(c)==Character.FORMAT || c=='§' || c=='|'))) throw new IllegalArgumentException();
                        try (var edit = db.prepareStatement((rename ? "UPDATE trusted_devices SET device_name=?" :
                                "UPDATE trusted_devices SET revoked_at=?,passwordless=0,device_status='REVOKED',revision=revision+1")
                                + " WHERE account_id=? AND device_id=? AND device_status='TRUSTED'")) {
                            if (rename) edit.setString(1,name); else edit.setLong(1,System.currentTimeMillis());
                            edit.setString(2,account); edit.setString(3,request.target().toString());
                            if (edit.executeUpdate()!=1) throw new SecurityException();
                        }
                    }
                }
                if (switch(action) { case PASSWORD, CONFIRM_TOTP, DISABLE_TOTP, CONFIRM_CODES, REVOKE, RENAME, UNBLOCK, DELETE_DEVICE, ALLOW_PASSWORDLESS, REQUIRE_PASSWORD -> true; default -> false; }) {
                    UUID affected = switch (action) {
                        case RENAME, REVOKE, UNBLOCK, DELETE_DEVICE, ALLOW_PASSWORDLESS, REQUIRE_PASSWORD -> request.target();
                        default -> ticket.deviceId();
                    };
                    if(action==Action.PASSWORD || action==Action.CONFIRM_CODES) {
                        try(var cancel=db.prepareStatement("DELETE FROM admin_recovery WHERE account_id=?")) {
                            cancel.setString(1,account); cancel.executeUpdate();
                        }
                    }
                    AccountStore.audit(db,ticket.accountId(),affected,"PLAYER_"+action.name(),System.currentTimeMillis(),
                            "PLAYER_DEVICE",ticket.deviceId().toString());
                    notice = "saved";
                    action = action == Action.DELETE_DEVICE ? Action.DEVICES : Action.HOME;
                }
                if (action == Action.DEVICES || action == Action.HISTORY || action == Action.ALERTS) {
                    if (request.action() == Action.DELETE_DEVICE && page > 0) {
                        try (var count = db.prepareStatement("SELECT count(*) FROM trusted_devices WHERE account_id=?")) {
                            count.setString(1, account);
                            try (var result = count.executeQuery()) {
                                result.next();
                                page = Math.min(page, Math.max(0, (result.getInt(1) - 1) / PAGE));
                            }
                        }
                    }
                    readPage(db, account, action, page, rows);
                    more = rows.size() > PAGE;
                    if (more) rows.remove(PAGE);
                }
                if (!live.getAsBoolean()) throw new SecurityException();
                invalidate.run();
                db.commit();
                return new Result(new View(UUID.randomUUID(),action,ticket.identity.name(),ticket.deviceId(),enabled,page,
                        more,List.copyOf(rows),notice), next);
            } catch (Exception e) { db.rollback(); throw e; }
        }
    }

    private static boolean exists(Connection db,String account) throws SQLException {
        try(var q = db.prepareStatement("SELECT 1 FROM account_totp WHERE account_id=?")) {
            q.setString(1,account);
            try(var row=q.executeQuery()) { return row.next(); }
        }
    }

    private static void readPage(Connection db, String account, Action action, int page, List<String> rows) throws SQLException {
        String sql = action == Action.DEVICES
                ? "SELECT device_id,device_name,device_status,passwordless FROM trusted_devices WHERE account_id=? ORDER BY authorized_at DESC,device_id"
                : "SELECT at,event FROM login_history WHERE account_id=? AND event "+(action == Action.HISTORY ? "=" : "<>")+" 'JOINED' ORDER BY id DESC";
        try (var q = db.prepareStatement(sql+" LIMIT ? OFFSET ?")) {
            q.setString(1,account); q.setInt(2,PAGE+1); q.setInt(3,page*PAGE);
            try(var row = q.executeQuery()) {
                while(row.next()) rows.add(row.getString(1)+"|"+row.getString(2)+(action==Action.DEVICES ? "|"+row.getString(3)+"|"+row.getInt(4) : ""));
            }
        }
    }

}
