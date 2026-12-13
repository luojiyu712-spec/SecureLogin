package com.securelogin.server.account;

import java.sql.*;
import java.time.Instant;
import java.util.*;
import com.securelogin.network.AdminPanel;
import com.securelogin.network.AdminPanel.*;

final class AdminStore {
    static void migrate(Statement sql) throws SQLException {
        sql.executeUpdate("CREATE TABLE admin_recovery(account_id TEXT PRIMARY KEY NOT NULL REFERENCES accounts, token_hash BLOB NOT NULL UNIQUE CHECK(length(token_hash)=32), expires_at INTEGER NOT NULL)");
        sql.executeUpdate("CREATE TABLE account_controls(account_id TEXT PRIMARY KEY NOT NULL REFERENCES accounts, epoch INTEGER NOT NULL, restore_status TEXT)");
        sql.executeUpdate("CREATE TABLE admin_events(id INTEGER PRIMARY KEY, domain TEXT NOT NULL, username TEXT NOT NULL, action TEXT NOT NULL, at INTEGER NOT NULL)");
        sql.executeUpdate("CREATE INDEX admin_events_user ON admin_events(domain,username,at)");
        sql.executeUpdate("CREATE INDEX admin_events_time ON admin_events(at)");
        sql.executeUpdate("ALTER TABLE audit_logs ADD COLUMN actor_type TEXT NOT NULL DEFAULT 'UNKNOWN'");
        sql.executeUpdate("ALTER TABLE audit_logs ADD COLUMN actor_id TEXT");
        sql.executeUpdate("UPDATE audit_logs SET actor_type='CONSOLE',actor_id='local' WHERE action='ADMIN_REVOKED'");
        sql.executeUpdate("CREATE INDEX audit_time ON audit_logs(created_at)");
        sql.executeUpdate("CREATE INDEX audit_account ON audit_logs(account_id,created_at)");
        sql.executeUpdate("CREATE INDEX history_time ON login_history(at)");
        sql.execute("PRAGMA user_version=4");
    }

    // A historical target UUID outlives the device record. Keep account ownership and audit indexes.
    static void detachDeviceAudit(Statement sql) throws SQLException {
        sql.executeUpdate("""
                CREATE TABLE audit_history_copy(audit_id INTEGER PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts,
                    device_id TEXT NOT NULL, action TEXT NOT NULL, created_at INTEGER NOT NULL,
                    actor_type TEXT NOT NULL DEFAULT 'UNKNOWN', actor_id TEXT)
                """);
        sql.executeUpdate("""
                INSERT INTO audit_history_copy(audit_id,account_id,device_id,action,created_at,actor_type,actor_id)
                SELECT audit_id,account_id,device_id,action,created_at,actor_type,actor_id FROM audit_logs
                """);
        sql.executeUpdate("DROP TABLE audit_logs");
        sql.executeUpdate("ALTER TABLE audit_history_copy RENAME TO audit_logs");
        sql.executeUpdate("CREATE INDEX audit_time ON audit_logs(created_at)");
        sql.executeUpdate("CREATE INDEX audit_account ON audit_logs(account_id,created_at)");
    }

    static String actor(UUID operator) {
        return operator == null ? "CONSOLE" : "OP/" + operator;
    }

    static void event(Connection db,String domain,String name,String action,String actor) throws SQLException {
        try(var q=db.prepareStatement("INSERT INTO admin_events(domain,username,action,at,actor) VALUES(?,?,?,?,?)")) {
            q.setString(1,domain); q.setString(2,name); q.setString(3,action); q.setLong(4,System.currentTimeMillis());
            q.setString(5,actor); q.executeUpdate();
        }
    }

    static void purge(Connection db, ManagementPolicy policy) throws SQLException {
        long now=System.currentTimeMillis();
        for (String table : List.of("login_history","audit_logs","admin_events","admin_recovery","registration_invites")) {
            String column=switch(table) { case "audit_logs" -> "created_at"; case "admin_recovery","registration_invites" -> "expires_at"; default -> "at"; };
            int days=switch(table) { case "login_history" -> policy.historyDays(); case "audit_logs","admin_events" -> policy.auditDays(); default -> 0; };
            try (var del=db.prepareStatement("DELETE FROM "+table+" WHERE "+column+"<?")) {
                del.setLong(1,now-days*86_400_000L); del.executeUpdate();
            }
        }
    }

    static void issue(Connection db,String name,String domain,String token,ManagementPolicy policy,String actor) throws Exception {
        try (var q=db.prepareStatement("""
            INSERT INTO admin_recovery(account_id,token_hash,expires_at)
            SELECT account_id,?,? FROM accounts WHERE domain=? AND username=? AND account_status='ACTIVE'
            ON CONFLICT(account_id) DO UPDATE SET token_hash=excluded.token_hash,expires_at=excluded.expires_at
            """)) {
            q.setBytes(1,AccountStore.digest(token)); q.setLong(2,System.currentTimeMillis()+policy.recoveryMinutes()*60_000L);
            q.setString(3,domain); q.setString(4,name);
            if(q.executeUpdate()!=1) throw new SQLException("Active account required");
            event(db,domain,name,"RECOVERY_ISSUED",actor);
        }
    }

    static boolean consume(Connection db,UUID account,byte[] digest) throws SQLException {
        try(var q=db.prepareStatement("DELETE FROM admin_recovery WHERE account_id=? AND token_hash=? AND expires_at>?")) {
            q.setString(1,account.toString()); q.setBytes(2,digest); q.setLong(3,System.currentTimeMillis());
            return q.executeUpdate()==1;
        }
    }

    static boolean lock(Connection db,String name,String domain,boolean lock,String actor) throws SQLException {
        String account, status;
        try(var get=db.prepareStatement("SELECT account_id,account_status FROM accounts WHERE domain=? AND username=?")) {
            get.setString(1,domain); get.setString(2,name);
            try(var row=get.executeQuery()) { if(!row.next()) return false; account=row.getString(1); status=row.getString(2); }
        }
        if (lock == "LOCKED".equals(status)) return false;
        String next="LOCKED";
        if(!lock) {
            try(var get=db.prepareStatement("SELECT restore_status FROM account_controls WHERE account_id=?")) {
                get.setString(1,account);
                try(var row=get.executeQuery()) {
                    // A legacy lock has no trustworthy pre-lock state and requires explicit enrollment.
                    next=row.next() && "ACTIVE".equals(row.getString(1)) ? "ACTIVE" : "PENDING_DEVICE_ENROLLMENT";
                }
            }
        }
        try(var state=db.prepareStatement("UPDATE accounts SET account_status=?,updated_at=? WHERE account_id=?");
            var epoch=db.prepareStatement("INSERT INTO account_controls VALUES(?,1,?) ON CONFLICT(account_id) DO UPDATE SET epoch=epoch+1,restore_status=excluded.restore_status");
            var cancel=db.prepareStatement("DELETE FROM admin_recovery WHERE account_id=?");
            var invites=db.prepareStatement("DELETE FROM registration_invites WHERE domain=? AND bound_username=? COLLATE BINARY")) {
            state.setString(1,next); state.setLong(2,System.currentTimeMillis()); state.setString(3,account); state.executeUpdate();
            epoch.setString(1,account); epoch.setString(2,lock ? status : null); epoch.executeUpdate();
            cancel.setString(1,account); cancel.executeUpdate();
            invites.setString(1,domain); invites.setString(2,name); invites.executeUpdate();
            event(db,domain,name,lock ? "ACCOUNT_LOCKED" : "ACCOUNT_UNLOCKED",actor);
            return true;
        }
    }

    static String info(Connection db,String name,String domain) throws SQLException {
        var profile = profile(db, name, domain);
        if (profile == null) return "No matching account";
        return name+" ("+domain+") "+profile.status()+" | account="+profile.accountId()+" | minecraft="+profile.minecraftId()
                +" | trusted="+profile.trusted()+" | TOTP="+profile.totp();
    }

    private static Profile profile(Connection db, String name, String domain) throws SQLException {
        try(var q=db.prepareStatement("""
            SELECT account_id,account_status,minecraft_uuid,
            (SELECT count(*) FROM trusted_devices d WHERE d.account_id=a.account_id AND device_status='TRUSTED'),
            EXISTS(SELECT 1 FROM account_totp t WHERE t.account_id=a.account_id)
            FROM accounts a WHERE username=? AND domain=?
            """)) {
            q.setString(1,name); q.setString(2,domain);
            try(var row=q.executeQuery()) {
                if(!row.next()) return null;
                return new Profile(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(3)),
                        domain.equals("online"), row.getString(2), row.getInt(4), row.getBoolean(5));
            }
        }
    }

    static String audit(Connection db,String name,String domain) throws SQLException {
        var entries = entries(db,name,domain);
        if (entries.isEmpty()) return "No audit records";
        var lines = new StringJoiner("\n");
        for (var entry : entries) {
            lines.add(Instant.ofEpochMilli(entry.time())+" "+entry.actor()+" "+entry.action()+" "+entry.target());
        }
        return lines.toString();
    }

    static List<Entry> entries(Connection db, String name, String domain) throws SQLException {
        try(var q=db.prepareStatement("""
            SELECT at,action,actor,target FROM (
              SELECT at,action,actor,'' AS target FROM admin_events WHERE domain=? AND username=?
              UNION ALL SELECT l.created_at,l.action,l.actor_type||COALESCE('/'||l.actor_id,''),
              l.device_id FROM audit_logs l JOIN accounts a ON a.account_id=l.account_id WHERE a.domain=? AND a.username=?
              UNION ALL SELECT h.at,h.event,'LOGIN','' FROM login_history h JOIN accounts a ON a.account_id=h.account_id WHERE a.domain=? AND a.username=?
            ) ORDER BY at DESC LIMIT ?
            """)) {
            for(int i=1;i<=5;i+=2) {q.setString(i,domain); q.setString(i+1,name);}
            q.setInt(7,AdminPanel.AUDIT_LIMIT);
            var result = new ArrayList<Entry>();
            try (var r=q.executeQuery()) {
                while (r.next()) result.add(new Entry(r.getLong(1),r.getString(2),r.getString(3),r.getString(4)));
            }
            return List.copyOf(result);
        }
    }
    static Page panel(Connection db, String domain, Query query) throws SQLException {
        Profile profile = query.directory() ? null : profile(db,query.account(),domain);
        if (!query.directory() && profile == null) throw new SQLException("Unknown account");
        String sql = query.directory() ? """
                SELECT account_id,username,account_status FROM accounts
                WHERE domain=? AND instr(normalized_username,lower(?))>0 ORDER BY normalized_username
                """ : """
                SELECT d.device_id,d.device_name,d.device_status FROM trusted_devices d JOIN accounts a USING(account_id)
                WHERE a.domain=? AND a.username=? ORDER BY d.created_at,d.device_id
                """;
        var rows = new ArrayList<Row>();
        try (var q = db.prepareStatement(sql + " LIMIT ? OFFSET ?")) {
            q.setString(1, domain);
            q.setString(2, query.directory() ? query.filter() : query.account());
            q.setInt(3, AdminPanel.PAGE_SIZE + 1);
            q.setLong(4, (long)query.page() * AdminPanel.PAGE_SIZE);
            try (var r = q.executeQuery()) {
                while (r.next()) rows.add(new Row(UUID.fromString(r.getString(1)), r.getString(2), r.getString(3)));
            }
        }
        boolean more = rows.size() > AdminPanel.PAGE_SIZE;
        if (more) rows.remove(AdminPanel.PAGE_SIZE);
        return new Page(profile, List.copyOf(rows), more);
    }

    private AdminStore() {}
}
