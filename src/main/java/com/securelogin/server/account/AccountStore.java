package com.securelogin.server.account;

import com.google.gson.stream.JsonReader;
import com.securelogin.internal.AccountLibraries;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BooleanSupplier;

final class AccountStore {
    enum Mode { OPEN, PROTECTED_OPEN, INVITE_ONLY, ADMIN_ONLY, DISABLED }
    record Snapshot(AccountService.Prompt prompt, UUID accountId, String hash, long epoch) {
        Snapshot(AccountService.Prompt prompt, UUID accountId, String hash) { this(prompt,accountId,hash,0); }
    }
    record Device(UUID id, String status, long revision, boolean passwordless) {}
    record Plan(Snapshot before, AccountService.Decision decision, UUID deviceId, Device previous, Rules rules) {}
    ManagementPolicy policy;
    record Rules(Mode mode, boolean allowRevoked, int maximumTrusted) {}
    Rules rules;
    private final Path directory;
    private final Path playerData;


    AccountStore(Path directory, Path playerData) {
        this.directory = directory.toAbsolutePath().normalize();
        this.playerData = playerData.toAbsolutePath().normalize();
    }

    Totp totp;
    Connection connect() throws SQLException {
        Properties options = new Properties();
        options.setProperty("busy_timeout", "3000");
        options.setProperty("foreign_keys", "true");
        options.setProperty("transaction_mode", "IMMEDIATE");
        return AccountLibraries.BACKEND.connect("jdbc:sqlite:" + directory.resolve("securelogin.db"), options);
    }

    Rules readRules(ManagementPolicy management) throws Exception {
        Path config = directory.resolve("accounts.properties");
        if (Files.notExists(config)) Files.writeString(config, "registrationMode=OPEN\nallowRevokedDeviceReauthorization=true\n", java.nio.file.StandardOpenOption.CREATE_NEW);
        var settings = new Properties();
        try (var reader = Files.newBufferedReader(config)) { settings.load(reader); }
        Mode mode = Mode.valueOf(settings.getProperty("registrationMode", "").trim());
        String revokedSetting = settings.getProperty("allowRevokedDeviceReauthorization", "true").trim();
        if (!"false".equals(revokedSetting) && !"true".equals(revokedSetting)) throw new IllegalArgumentException("Invalid revoked-device policy");
        // Accept the retired 1.0.3 per-name setting when upgrading existing configurations.
        if (!java.util.Set.of("registrationMode","allowRevokedDeviceReauthorization","localRegistrationName").containsAll(settings.stringPropertyNames()))
            throw new IllegalArgumentException("Unknown account setting");
        return new Rules(mode,Boolean.parseBoolean(revokedSetting),management.maximumTrustedDevices());
    }

    void initialize() throws Exception {
        Files.createDirectories(directory);
        policy=ManagementPolicy.load(directory);
        rules=readRules(policy);
        try (Connection db = connect(); Statement sql = db.createStatement()) {
            sql.execute("PRAGMA journal_mode=WAL");
            db.setAutoCommit(false);
            try {
                int version;
                try (var row = sql.executeQuery("PRAGMA user_version")) { row.next(); version = row.getInt(1); }
                if (version == 0) {
                    try (var tables = sql.executeQuery("SELECT 1 FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%' LIMIT 1")) {
                        if (tables.next()) throw new SQLException("Unknown unversioned SecureLogin database");
                    }
                    sql.executeUpdate("""
                        CREATE TABLE accounts(account_id TEXT PRIMARY KEY NOT NULL, domain TEXT NOT NULL, username TEXT NOT NULL,
                            normalized_username TEXT NOT NULL, minecraft_uuid TEXT UNIQUE NOT NULL, password_hash TEXT NOT NULL,
                            account_status TEXT NOT NULL CHECK(account_status IN ('PENDING_DEVICE_ENROLLMENT','LOCKED')),
                            created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, UNIQUE(domain,normalized_username))
                        """);
                    sql.executeUpdate("""
                        CREATE TABLE registration_invites(token_hash BLOB PRIMARY KEY NOT NULL, domain TEXT NOT NULL,
                           bound_username TEXT COLLATE NOCASE NOT NULL, expires_at INTEGER NOT NULL, UNIQUE(domain,bound_username))
                        """);
                    sql.executeUpdate("CREATE TABLE reserved_names(name TEXT PRIMARY KEY NOT NULL)");
                    sql.executeUpdate("CREATE TABLE migration_flags(flag TEXT PRIMARY KEY NOT NULL)");
                    version = 1;
                }
                if (version < 0) throw new SQLException("Unsupported SecureLogin schema version");
                if (version == 1) migratePhaseTwo(sql);
                if (version < 3) {
                    sql.executeUpdate("CREATE TABLE account_totp(account_id TEXT PRIMARY KEY REFERENCES accounts, secret BLOB NOT NULL, last_step INTEGER NOT NULL)");
                    sql.executeUpdate("CREATE TABLE login_history(id INTEGER PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts, event TEXT NOT NULL, at INTEGER NOT NULL)");
                    sql.executeUpdate("CREATE INDEX login_history_account ON login_history(account_id,id)");
                    sql.execute("PRAGMA user_version=3");
                }
                if (version < 4) AdminStore.migrate(sql);
                if (version < 5) {
                    // Every pre-v5 key could have travelled in a shared game instance.
                    // Retire those exact public keys, including formerly revoked keys eligible for reauthorization.
                    try (var retire = db.prepareStatement("UPDATE trusted_devices SET device_status='BLOCKED',revoked_at=?,revision=revision+1 WHERE device_status<>'BLOCKED'")) {
                        retire.setLong(1, System.currentTimeMillis());
                        retire.executeUpdate();
                    }
                    sql.execute("PRAGMA user_version=5");
                }
                if (version < 6) {
                    sql.executeUpdate("""
                            ALTER TABLE trusted_devices ADD COLUMN passwordless INTEGER NOT NULL DEFAULT 0
                            CHECK(passwordless IN (0,1) AND (passwordless=0 OR device_status='TRUSTED'))
                            """);
                    sql.execute("PRAGMA user_version=6");
                }
                if (version < 8) {
                    AdminStore.detachDeviceAudit(sql);
                    if (version == 7) {
                        sql.executeUpdate("DELETE FROM trusted_devices WHERE removed=1");
                        sql.executeUpdate("ALTER TABLE trusted_devices DROP COLUMN removed");
                    }
                    sql.execute("PRAGMA user_version=8");
                }
                if (version < 9) {
                    sql.executeUpdate("ALTER TABLE admin_events ADD COLUMN actor TEXT NOT NULL DEFAULT 'CONSOLE'");
                    sql.execute("PRAGMA user_version=9");
                } else if (version != 9) throw new SQLException("Unsupported SecureLogin schema version");
                // Additive to v9. Older servers can keep writing and pruning login_history unchanged.
                sql.executeUpdate("""
                        CREATE TABLE IF NOT EXISTS login_device_details(
                            history_id INTEGER PRIMARY KEY REFERENCES login_history(id) ON DELETE CASCADE,
                            device_id TEXT NOT NULL, device_name TEXT NOT NULL, method TEXT NOT NULL,
                            takeover INTEGER NOT NULL CHECK(takeover IN (0,1)))
                        """);
                AdminStore.purge(db,policy);
                try (var rows=sql.executeQuery("SELECT account_id,secret FROM account_totp LIMIT 1")) {
                    boolean enrolled = rows.next();
                    totp = new Totp(directory,enrolled);
                    if (enrolled) java.util.Arrays.fill(totp.decrypt(UUID.fromString(rows.getString(1)),rows.getBytes(2)),(byte)0);
                }
                if (rules.mode()==Mode.PROTECTED_OPEN) loadHistoricalNames(db);
                db.commit();
            } catch (Exception e) {
                db.rollback();
                throw e;
            }
        }
    }

    private static void migratePhaseTwo(Statement sql) throws SQLException {
        sql.executeUpdate("ALTER TABLE accounts RENAME TO phase2_accounts");
        sql.executeUpdate("""
            CREATE TABLE accounts(account_id TEXT PRIMARY KEY NOT NULL, domain TEXT NOT NULL, username TEXT NOT NULL,
                normalized_username TEXT NOT NULL, minecraft_uuid TEXT UNIQUE NOT NULL, password_hash TEXT NOT NULL,
                account_status TEXT NOT NULL CHECK(account_status IN ('PENDING_DEVICE_ENROLLMENT','ACTIVE','LOCKED')),
                created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, UNIQUE(domain,normalized_username))
            """);
        sql.executeUpdate("INSERT INTO accounts SELECT * FROM phase2_accounts");
        sql.executeUpdate("DROP TABLE phase2_accounts");
        sql.executeUpdate("ALTER TABLE registration_invites ADD COLUMN purpose TEXT NOT NULL DEFAULT 'REGISTER' CHECK(purpose IN ('REGISTER','ENROLL'))");
        sql.executeUpdate("""
            CREATE TABLE trusted_devices(device_id TEXT PRIMARY KEY NOT NULL, account_id TEXT NOT NULL REFERENCES accounts,
                 public_key BLOB NOT NULL CHECK(length(public_key)=44), device_name TEXT NOT NULL, device_status TEXT NOT NULL
                 CHECK(device_status IN ('PENDING','TRUSTED','REVOKED','BLOCKED')), approval_method TEXT NOT NULL,
                 created_at INTEGER NOT NULL, authorized_at INTEGER NOT NULL, last_used_at INTEGER NOT NULL, revoked_at INTEGER,
                 revision INTEGER NOT NULL DEFAULT 1, UNIQUE(account_id,public_key))
            """);
        sql.executeUpdate("""
            CREATE TABLE recovery_codes(account_id TEXT NOT NULL REFERENCES accounts, code_hash BLOB NOT NULL CHECK(length(code_hash)=32),
                 created_at INTEGER NOT NULL, used_at INTEGER, PRIMARY KEY(account_id,code_hash))
            """);
        sql.executeUpdate("""
            CREATE TABLE audit_logs(audit_id INTEGER PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts,
                 device_id TEXT NOT NULL REFERENCES trusted_devices, action TEXT NOT NULL, created_at INTEGER NOT NULL)
            """);
        sql.execute("PRAGMA user_version=2");
    }

    void loadHistoricalNames(Connection db) throws Exception {
        boolean legacyWorld;
        // A UUID file alone does not reveal the original spelling of an offline username.
        // One unidentified player file protects the whole legacy world from first-claim registration.
        try (var marker = db.prepareStatement("SELECT 1 FROM migration_flags WHERE flag='legacy_world'");
             var rows = marker.executeQuery()) { legacyWorld = rows.next(); }
        if (!legacyWorld && !Files.notExists(playerData)) {
            try (var files = Files.newDirectoryStream(playerData);
                 var known = db.prepareStatement("SELECT 1 FROM accounts WHERE minecraft_uuid=?")) {
                for (Path path : files) {
                    String filename = path.getFileName().toString();
                    if (!filename.endsWith(".dat") && !filename.endsWith(".dat_old")) continue;
                    known.setString(1, filename.substring(0, filename.indexOf('.')).toLowerCase(Locale.ROOT));
                    try (var rows = known.executeQuery()) { if (rows.next()) continue; }
                    legacyWorld = true;
                    try (var flag = db.createStatement()) { flag.executeUpdate("INSERT INTO migration_flags VALUES('legacy_world')"); }
                    break;
                }
            }
        }
        Path serverRoot = directory.getParent().getParent();
        for (String file : new String[]{"usercache.json", "ops.json", "whitelist.json"}) {
            Path source = serverRoot.resolve(file);
            if (Files.notExists(source)) continue;
            try (var reader = new JsonReader(Files.newBufferedReader(source));
                 var save = db.prepareStatement("INSERT OR IGNORE INTO reserved_names VALUES(?)")) {
                reader.beginArray();
                while (reader.hasNext()) {
                    reader.beginObject();
                    while (reader.hasNext()) {
                        if ("name".equals(reader.nextName())) {
                            save.setString(1, reader.nextString().toLowerCase(Locale.ROOT));
                            save.executeUpdate();
                        } else reader.skipValue();
                    }
                    reader.endObject();
                }
                reader.endArray();
            }
        }
    }

    Snapshot inspect(AccountService.Identity id,Rules options) throws SQLException {
        try (Connection db = connect()) { return inspect(db, id,options); }
    }

    private Snapshot inspect(Connection db, AccountService.Identity id,Rules options) throws SQLException {
        try (var sql = db.prepareStatement("""
              SELECT domain, username, minecraft_uuid, account_status, password_hash, account_id,
              COALESCE((SELECT epoch FROM account_controls c WHERE c.account_id=a.account_id),0) FROM accounts a
              WHERE (domain=? AND normalized_username=?) OR minecraft_uuid=?
              """)) {
            sql.setString(1, id.domain()); sql.setString(2, id.key()); sql.setString(3, id.uuid().toString());
            try (var row = sql.executeQuery()) {
                if (row.next()) {
                    if (!id.domain().equals(row.getString(1)) || !id.name().equals(row.getString(2))
                            || !id.uuid().toString().equals(row.getString(3))) return new Snapshot(AccountService.Prompt.DENIED, null, null);
                    AccountService.Prompt prompt = switch (row.getString(4)) {
                        case "ACTIVE" -> AccountService.Prompt.LOGIN;
                        case "PENDING_DEVICE_ENROLLMENT" -> AccountService.Prompt.MIGRATE;
                        default -> AccountService.Prompt.DENIED;
                    };
                    Snapshot result = new Snapshot(prompt, UUID.fromString(row.getString(6)), row.getString(5),row.getLong(7));
                    return row.next() ? new Snapshot(AccountService.Prompt.DENIED, null, null) : result;
                }
            }
        }
        if (options.mode() == Mode.DISABLED) return new Snapshot(AccountService.Prompt.DENIED, null, null);
        if (options.mode() == Mode.OPEN) return new Snapshot(AccountService.Prompt.REGISTER, null, null);
        if (options.mode() != Mode.PROTECTED_OPEN) return new Snapshot(AccountService.Prompt.INVITE, null, null);
        try (var sql = db.prepareStatement("""
                SELECT 1 FROM reserved_names WHERE name=?
                UNION ALL SELECT 1 FROM migration_flags WHERE flag='legacy_world' LIMIT 1
                """)) {
            sql.setString(1, id.key());
            try (var rows = sql.executeQuery()) {
                return new Snapshot(rows.next() ? AccountService.Prompt.INVITE : AccountService.Prompt.REGISTER, null, null);
            }
        }
    }

    static byte[] digest(String secret) throws Exception {
        byte[] encoded = secret.getBytes(StandardCharsets.US_ASCII);
        try { return MessageDigest.getInstance("SHA-256").digest(encoded); }
        finally { java.util.Arrays.fill(encoded, (byte) 0); }
    }

    boolean offersPasswordless(UUID account) throws SQLException {
        try (var db = connect(); var q = db.prepareStatement(
                "SELECT 1 FROM trusted_devices WHERE account_id=? AND device_status='TRUSTED' AND passwordless=1 LIMIT 1")) {
            q.setString(1, account.toString());
            try (var row = q.executeQuery()) { return row.next(); }
        }
    }

    private static Device findDevice(Connection db, UUID account, byte[] key) throws SQLException {
        try (var q = db.prepareStatement("SELECT device_id,device_status,revision,passwordless FROM trusted_devices WHERE account_id=? AND public_key=?")) {
            q.setString(1, account.toString()); q.setBytes(2, key);
            try (var row = q.executeQuery()) {
                return row.next() ? new Device(UUID.fromString(row.getString(1)), row.getString(2), row.getLong(3), row.getBoolean(4)) : null;
            }
        }
    }

    private boolean inviteValid(Connection db, AccountService.Identity id, byte[] invite, String purpose, boolean consume) throws SQLException {
        String predicate = " WHERE token_hash=? AND domain=? AND bound_username=? COLLATE BINARY AND purpose=? AND expires_at>?";
        String operation = consume ? "DELETE FROM registration_invites" : "SELECT 1 FROM registration_invites";
        try (var q = db.prepareStatement(operation + predicate)) {
            q.setBytes(1, invite); q.setString(2, id.domain()); q.setString(3, id.name()); q.setString(4, purpose);
            q.setLong(5, System.currentTimeMillis());
            if (consume) return q.executeUpdate() == 1;
            try (var row = q.executeQuery()) { return row.next(); }
        }
    }

    private static String purpose(AccountService.Prompt prompt) {
        return switch (prompt) {
            case INVITE -> "REGISTER";
            case MIGRATE -> "ENROLL";
            default -> null;
        };
    }

    Plan plan(AccountService.Identity id, Snapshot before, UUID account, byte[] key, byte[] invite,Rules options) throws SQLException {
        try (Connection db = connect()) {
            if (!before.equals(inspect(db, id,options)) || before.prompt() == AccountService.Prompt.DENIED) return null;
            String purpose = purpose(before.prompt());
            if (purpose != null && !inviteValid(db, id, invite, purpose, false)) return null;
            Device previous = findDevice(db, account, key);
            AccountService.Decision decision;
            if (before.prompt() != AccountService.Prompt.LOGIN) {
                if (previous != null) return null;
                decision = AccountService.Decision.NEW;
            } else if (previous == null) decision = AccountService.Decision.RECOVERY;
            else decision = switch (previous.status()) {
                case "TRUSTED" -> AccountService.Decision.TRUSTED;
                case "PENDING" -> AccountService.Decision.RECOVERY;
                case "REVOKED" -> options.allowRevoked() ? AccountService.Decision.RECOVERY : null;
                default -> null;
            };
            if (decision == null) return null;
            return new Plan(before, decision, previous == null ? UUID.randomUUID() : previous.id(), previous,options);
        }
    }

    private boolean consumeRecoveryCode(Connection db, UUID account, byte[] hash) throws SQLException {
        try (var use = db.prepareStatement("UPDATE recovery_codes SET used_at=? WHERE account_id=? AND code_hash=? AND used_at IS NULL")) {
            use.setLong(1, System.currentTimeMillis());
            use.setString(2, account.toString());
            use.setBytes(3, hash);
            return use.executeUpdate() == 1;
        }
    }

    Snapshot verifyResetFactor(AccountService.Identity id, AccountService.Context context, String code,
                               boolean otp, BooleanSupplier valid) throws Exception {
        try (var db = connect()) {
            db.setAutoCommit(false);
            var before = inspect(db, id, context.rules());
            if (!valid.getAsBoolean() || before.prompt() != AccountService.Prompt.LOGIN
                    || !before.accountId().equals(context.accountId()) || before.epoch() != context.epoch()) return null;
            boolean accepted = otp ? consumeTotp(db, before.accountId(), code)
                    : consumeRecoveryCode(db, before.accountId(), digest(code));
            if (!accepted || !valid.getAsBoolean()) return null;
            db.commit();
            return before;
        }
    }

    /** Invalidate outstanding challenges without changing device trust or other accounts. */
    static void advanceEpoch(Connection db, String account) throws SQLException {
        try (var epoch = db.prepareStatement("INSERT INTO account_controls(account_id,epoch) VALUES(?,1) ON CONFLICT(account_id) DO UPDATE SET epoch=epoch+1")) {
            epoch.setString(1, account);
            epoch.executeUpdate();
        }
    }

    static void clearPasswordless(Connection db, String account, UUID keepDevice) throws SQLException {
        String sql = "UPDATE trusted_devices SET passwordless=0 WHERE account_id=? AND passwordless=1";
        try (var edit = db.prepareStatement(keepDevice == null ? sql : sql + " AND device_id<>?")) {
            edit.setString(1, account);
            if (keepDevice != null) edit.setString(2, keepDevice.toString());
            edit.executeUpdate();
        }
    }

    boolean replaceForgottenPassword(AccountService.Identity id, Snapshot before, Rules rules, String hash,
                                      BooleanSupplier valid) throws SQLException {
        try (var db = connect()) {
            db.setAutoCommit(false);
            if (!valid.getAsBoolean() || !before.equals(inspect(db, id, rules))) return false;
            String account = before.accountId().toString();
            try (var update = db.prepareStatement("UPDATE accounts SET password_hash=?, updated_at=? WHERE account_id=?");
                 var clear = db.prepareStatement("DELETE FROM admin_recovery WHERE account_id=?")) {
                update.setString(1, hash); update.setLong(2, System.currentTimeMillis()); update.setString(3, account);
                if (update.executeUpdate() != 1) return false;
                advanceEpoch(db, account);
                clearPasswordless(db, account, null);
                clear.setString(1, account); clear.executeUpdate();
                appendHistory(db, account, "PASSWORD_RESET");
            }
            if (!valid.getAsBoolean()) return false;
            db.commit();
            return true;
        }
    }

    boolean finish(AccountService.Ticket t, byte[] recovery, BooleanSupplier valid) throws Exception {
        return finish(t, recovery, valid, null, false, null);
    }

    boolean finish(AccountService.Ticket t, byte[] recovery, BooleanSupplier valid, AccountService.Ticket issuer, boolean block, String otp) throws Exception {
        try (Connection db = connect()) {
            db.setAutoCommit(false);
            try {
                if (issuer != null && (!issuer.accountId().equals(t.accountId()) || !eligible(issuer)
                        || t.decision() != AccountService.Decision.RECOVERY)) return false;
                var p = t.plan;
                UUID account = t.accountId();
                if (!valid.getAsBoolean() || !p.before().equals(inspect(db, t.identity,p.rules()))
                        || !java.util.Objects.equals(p.previous(), findDevice(db, account, t.key))) {
                    db.rollback(); return false;
                }
                long now = System.currentTimeMillis();
                String purpose = purpose(p.before().prompt());
                if (purpose != null && !inviteValid(db, t.identity, t.inviteHash, purpose, true)) { db.rollback(); return false; }
                if (p.before().accountId() == null) {
                    try (var add = db.prepareStatement("INSERT INTO accounts VALUES(?,?,?,?,?,?,'ACTIVE',?,?)")) {
                        add.setString(1, account.toString()); add.setString(2, t.identity.domain()); add.setString(3, t.identity.name());
                        add.setString(4, t.identity.key()); add.setString(5, t.identity.uuid().toString()); add.setString(6, t.replacement);
                        add.setLong(7, now); add.setLong(8, now); add.executeUpdate();
                    }
                } else if (t.replacement != null || p.before().prompt() == AccountService.Prompt.MIGRATE) {
                    try (var edit = db.prepareStatement("UPDATE accounts SET password_hash=COALESCE(?,password_hash),account_status='ACTIVE',updated_at=? WHERE account_id=?")) {
                        edit.setString(1, t.replacement); edit.setLong(2, now); edit.setString(3, account.toString()); edit.executeUpdate();
                    }
                }
                if (!block && p.decision()!=AccountService.Decision.TRUSTED) {
                    try (var count=db.prepareStatement("SELECT count(*) FROM trusted_devices WHERE account_id=? AND device_status='TRUSTED'")) {
                        count.setString(1,account.toString());
                        try(var row=count.executeQuery()) { row.next(); if(row.getInt(1)>=p.rules().maximumTrusted()) return false; }
                    }
                }
                boolean adminRecovery=false;
                if (otp != null) {
                    if (p.decision()!=AccountService.Decision.RECOVERY) { db.rollback(); return false; }
                    if (!consumeTotp(db,account,otp)) { t.invalidFactor = true; db.rollback(); return false; }
                } else if (p.decision() == AccountService.Decision.RECOVERY && issuer == null) {
                    if (!consumeRecoveryCode(db, account, recovery)) {
                        adminRecovery = AdminStore.consume(db, account, recovery);
                        if (!adminRecovery) { t.invalidFactor = true; db.rollback(); return false; }
                    }
                } else if (p.decision() == AccountService.Decision.NEW) {
                    try (var add = db.prepareStatement("INSERT INTO recovery_codes VALUES(?,?,?,NULL)")) {
                        for (byte[] hash : t.recoveryHashes) {
                            add.setString(1, account.toString()); add.setBytes(2, hash); add.setLong(3, now); add.addBatch();
                        }
                        add.executeBatch();
                    }
                }
                String method = switch (p.decision()) {
                    case NEW -> p.before().prompt() == AccountService.Prompt.MIGRATE ? "ADMIN_ENROLLMENT" : "INITIAL_ENROLLMENT";
                    case RECOVERY -> adminRecovery ? "ADMIN_RECOVERY" : otp!=null ? "TOTP" : issuer == null ? "RECOVERY_CODE" : block ? "ONLINE_BLOCKED" : "ONLINE_APPROVAL";
                    case TRUSTED -> t.passwordlessLogin ? "PASSWORDLESS_LOGIN" : "DEVICE_LOGIN";
                };
                if (p.previous() == null) {
                    try (var add = db.prepareStatement("""
                            INSERT INTO trusted_devices(device_id,account_id,public_key,device_name,device_status,approval_method,
                                created_at,authorized_at,last_used_at) VALUES(?,?,?,'Device','TRUSTED',?,?,?,?)
                            """)) {
                        add.setString(1, p.deviceId().toString()); add.setString(2, account.toString()); add.setBytes(3, t.key);
                        add.setString(4, method); add.setLong(5, now); add.setLong(6, now); add.setLong(7, now); add.executeUpdate();
                    }
                } else if (p.decision() == AccountService.Decision.RECOVERY) {
                    try (var edit = db.prepareStatement("""
                             UPDATE trusted_devices SET device_status='TRUSTED',approval_method=?,authorized_at=?,last_used_at=?,
                               revoked_at=NULL,revision=revision+1 WHERE device_id=?
                             """)) {
                        edit.setString(1, method); edit.setLong(2, now); edit.setLong(3, now);
                        edit.setString(4, p.deviceId().toString()); edit.executeUpdate();
                    }
                } else {
                    try (var edit = db.prepareStatement("UPDATE trusted_devices SET last_used_at=? WHERE device_id=?")) {
                        edit.setLong(1, now); edit.setString(2, p.deviceId().toString()); edit.executeUpdate();
                    }
                }
                if (block) {
                    try (var q = db.prepareStatement("UPDATE trusted_devices SET device_status='BLOCKED',passwordless=0 WHERE device_id=?")) {
                        q.setString(1, p.deviceId().toString());
                        q.executeUpdate();
                    }
                }
                UUID actor=issuer==null ? t.deviceId() : issuer.deviceId();
                audit(db, account, p.deviceId(), method, now,issuer==null ? "LOGIN_DEVICE" : "PLAYER_DEVICE",actor.toString());
                if (!valid.getAsBoolean()) { db.rollback(); return false; }
                db.commit();
                if (!block) t.loginMethod = method;
                return true;
            } catch (Exception e) { db.rollback(); throw e; }
        }
    }

    boolean consumeTotp(Connection db,UUID account,String input) throws Exception {
        try(var get=db.prepareStatement("SELECT secret,last_step FROM account_totp WHERE account_id=?")) {
            get.setString(1,account.toString());
            long step;
            try(var row=get.executeQuery()) {
                if(!row.next()) return false;
                byte[] secret=totp.decrypt(account,row.getBytes(1));
                try {step=Totp.match(secret,input,System.currentTimeMillis()/1000,row.getLong(2));}
                finally {java.util.Arrays.fill(secret,(byte)0);}
            }
            if(step<0) return false;
            try(var set=db.prepareStatement("UPDATE account_totp SET last_step=? WHERE account_id=? AND last_step<?")) {
                set.setLong(1,step); set.setString(2,account.toString()); set.setLong(3,step); return set.executeUpdate()==1;
            }
        }
    }

    private static void appendHistory(Connection db, String account, String event) throws SQLException {
        try (var insert = db.prepareStatement("INSERT INTO login_history(account_id,event,at) VALUES(?,?,?)");
             var trim = db.prepareStatement("""
                     DELETE FROM login_history WHERE account_id=? AND id <
                       (SELECT id FROM login_history WHERE account_id=? ORDER BY id DESC LIMIT 1 OFFSET 199)
                     """)) {
            insert.setString(1, account);
            insert.setString(2, event);
            insert.setLong(3, System.currentTimeMillis());
            if (insert.executeUpdate() != 1) throw new SQLException("Login history write failed");
            trim.setString(1, account);
            trim.setString(2, account);
            trim.executeUpdate();
        }
    }

    void history(UUID account, String event) throws SQLException {
        try (var db = connect()) {
            db.setAutoCommit(false);
            appendHistory(db, account.toString(), event);
            db.commit();
        }
    }

    int joined(AccountService.Ticket ticket, boolean takeover) throws SQLException {
        String account = ticket.accountId().toString();
        String device = ticket.deviceId().toString();
        try (var db = connect()) {
            db.setAutoCommit(false);
            // Use insertion order so events in the same millisecond aren't counted twice or skipped.
            int alerts;
            try (var count = db.prepareStatement("""
                    SELECT count(*) FROM login_history WHERE account_id=?
                      AND id > COALESCE((SELECT MAX(id) FROM login_history WHERE account_id=? AND event='JOINED'),0)
                      AND event IN ('CREDENTIAL_DENIED','SECOND_FACTOR_DENIED','PASSWORD_RESET')
                    """)) {
                count.setString(1, account);
                count.setString(2, account);
                try (var row = count.executeQuery()) { row.next(); alerts = row.getInt(1); }
            }
            appendHistory(db, account, "JOINED");
            // Snapshot the display name, so renaming or deleting a trusted device won't rewrite history.
            try (var detail = db.prepareStatement("""
                    INSERT INTO login_device_details(history_id,device_id,device_name,method,takeover)
                    VALUES(last_insert_rowid(),?,
                           COALESCE((SELECT device_name FROM trusted_devices WHERE account_id=? AND device_id=?),'Device'),
                           ?,?)
                    """)) {
                detail.setString(1, device);
                detail.setString(2, account);
                detail.setString(3, device);
                detail.setString(4, ticket.loginMethod);
                detail.setBoolean(5, takeover);
                if (detail.executeUpdate() != 1) throw new SQLException("Login device history write failed");
            }
            db.commit();
            return alerts;
        }
    }

    boolean eligible(AccountService.Ticket t) throws SQLException {
        try (var db = connect()) { return eligible(db,t); }
    }

    boolean eligible(Connection db, AccountService.Ticket t) throws SQLException {
        try (var q = db.prepareStatement("""
              SELECT 1 FROM accounts a JOIN trusted_devices d ON a.account_id=d.account_id
              WHERE a.account_id=? AND a.domain=? AND a.username=? AND a.normalized_username=? AND a.minecraft_uuid=?
                AND a.account_status='ACTIVE' AND a.password_hash=? AND d.device_id=? AND d.public_key=?
                AND d.device_status='TRUSTED' AND d.revision=?
                AND COALESCE((SELECT epoch FROM account_controls c WHERE c.account_id=a.account_id),0)=?
              """)) {
            q.setString(1, t.accountId().toString()); q.setString(2, t.identity.domain()); q.setString(3, t.identity.name());
            q.setString(4, t.identity.key()); q.setString(5, t.identity.uuid().toString()); q.setString(6, t.verifiedHash());
            q.setString(7, t.deviceId().toString()); q.setBytes(8, t.key); q.setLong(9, t.authorizedRevision()); q.setLong(10,t.epoch());
            try (var row = q.executeQuery()) { return row.next(); }
        }
    }

    static void audit(Connection db, UUID account, UUID device, String event, long now,String actorType,String actorId) throws SQLException {
        try (var add = db.prepareStatement("INSERT INTO audit_logs(account_id,device_id,action,created_at,actor_type,actor_id) VALUES(?,?,?,?,?,?)")) {
            add.setString(1, account.toString()); add.setString(2, device.toString()); add.setString(3, event);
            add.setLong(4, now); add.setString(5,actorType); add.setString(6,actorId); add.executeUpdate();
        }
    }

    List<String> devices(String name, boolean online) throws SQLException {
        try (var db = connect(); var q = db.prepareStatement("""
              SELECT d.device_id,d.device_status FROM trusted_devices d JOIN accounts a ON a.account_id=d.account_id
               WHERE a.domain=? AND a.username=? ORDER BY d.created_at,d.device_id
              """)) {
            q.setString(1, online ? "online" : "offline"); q.setString(2, name);
            List<String> devices = new ArrayList<>();
            try (var row = q.executeQuery()) { while (row.next()) devices.add(row.getString(1) + " " + row.getString(2)); }
            return List.copyOf(devices);
        }
    }

    boolean restrictDevice(String name, boolean online, UUID device,boolean block,UUID operator,Runnable invalidate) throws SQLException {
        try (var db = connect()) {
            db.setAutoCommit(false);
            boolean changed = restrictDevice(db,name,online,device,block,operator);
            if (changed) invalidate.run();
            db.commit();
            return changed;
        }
    }

    static boolean restrictDevice(Connection db, String name, boolean online, UUID device, boolean block, UUID op) throws SQLException {
        try (var q = db.prepareStatement("""
                SELECT a.account_id FROM accounts a JOIN trusted_devices d ON a.account_id=d.account_id
                  WHERE d.device_id=? AND a.username=? AND a.domain=? AND
                  (d.device_status IN ('TRUSTED','PENDING') OR (? AND d.device_status='REVOKED'))
                """);
             var edit = db.prepareStatement("UPDATE trusted_devices SET device_status=?,passwordless=0,revoked_at=?,revision=revision+1 WHERE device_id=?")) {
            q.setString(1, device.toString()); q.setString(2, name); q.setString(3, online ? "online" : "offline");
            q.setBoolean(4,block);
            UUID account;
            try (var row = q.executeQuery()) {
                if (!row.next()) return false;
                account = UUID.fromString(row.getString(1));
            }
            long now = System.currentTimeMillis();
            edit.setString(1,block ? "BLOCKED" : "REVOKED"); edit.setLong(2, now); edit.setString(3, device.toString()); edit.executeUpdate();
            audit(db, account, device, block ? "ADMIN_BLOCKED" : "ADMIN_REVOKED", now,
                    op == null ? "CONSOLE" : "OP", op == null ? "local" : op.toString());
            return true;
        }
    }

    void invite(String name, boolean online, String token, boolean enroll, String actor) throws Exception {
        if (!enroll && rules.mode() == Mode.DISABLED) throw new IllegalStateException("Registration disabled");
        try (Connection db = connect()) {
            db.setAutoCommit(false);
            try (var clean = db.prepareStatement("DELETE FROM registration_invites WHERE expires_at<=?");
                 var write = db.prepareStatement("""
                     INSERT INTO registration_invites(token_hash,domain,bound_username,expires_at,purpose) VALUES(?,?,?,?,?)
                     ON CONFLICT(domain,bound_username) DO UPDATE SET token_hash=excluded.token_hash,
                       bound_username=excluded.bound_username,expires_at=excluded.expires_at,purpose=excluded.purpose
                     """)) {
                if (enroll) {
                    try (var q = db.prepareStatement("SELECT 1 FROM accounts WHERE domain=? AND username=? AND account_status='PENDING_DEVICE_ENROLLMENT'")) {
                        q.setString(1, online ? "online" : "offline"); q.setString(2, name);
                        try (var row = q.executeQuery()) { if (!row.next()) throw new SQLException("Not pending enrollment"); }
                    }
                }
                long now = System.currentTimeMillis();
                clean.setLong(1, now); clean.executeUpdate();
                write.setBytes(1, digest(token)); write.setString(2, online ? "online" : "offline");
                write.setString(3, name); write.setLong(4, now + 900_000L); write.setString(5, enroll ? "ENROLL" : "REGISTER");
                write.executeUpdate();
                AdminStore.event(db,online ? "online" : "offline",name,enroll ? "ENROLLMENT_ISSUED" : "INVITE_ISSUED",actor);
                db.commit();
            } catch (Exception e) { db.rollback(); throw e; }
        }
    }
}
