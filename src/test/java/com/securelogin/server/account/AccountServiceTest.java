package com.securelogin.server.account;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import com.securelogin.network.Center.Action;
import com.securelogin.network.Center.Request;
import com.securelogin.network.AdminPanel;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class AccountServiceTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final AccountService.Identity player = new AccountService.Identity("TestPlayer", UUID.randomUUID(), false);
    private static final String SECRET = "长密码🍀测试用口令不少于十二字符";

    private Path config() { return temp.getRoot().toPath().resolve("config/securelogin"); }
    private Path players() { return temp.getRoot().toPath().resolve("world/playerdata"); }
    private AccountService start(String mode) throws Exception {
        Files.createDirectories(config());
        Files.writeString(config().resolve("accounts.properties"), "registrationMode=" + mode);
        return new AccountService(config(), players());
    }
    private static <T> T waitFor(CompletionStage<T> result) throws Exception {
        return result.toCompletableFuture().get(15, TimeUnit.SECONDS);
    }
    private final byte[] firstKey = new byte[44];
    private AccountService.Prompt lookup(AccountService service, AccountService.Identity id) throws Exception {
        return waitFor(service.lookupContext(id)).prompt();
    }
    private AccountService.Ticket prepare(AccountService service, byte[] key, String invite) throws Exception {
        return waitFor(service.prepare(player, "local", waitFor(service.lookupContext(player)), key, SECRET.toCharArray(), invite,
                () -> true, () -> true));
    }

    private boolean attempt(AccountService service, AccountService.Identity id, boolean register, String secret, String invite) throws Exception {
        char[] data = secret.toCharArray();
        var context = waitFor(service.lookupContext(id));
        boolean isNew = context.prompt() == AccountService.Prompt.REGISTER || context.prompt() == AccountService.Prompt.INVITE;
        if (register != isNew) return false;
        var ticket = waitFor(service.prepare(id, "127.0.0.1", context, firstKey, data, invite, () -> true, () -> true));
        boolean accepted = ticket != null && waitFor(service.finish(ticket, "", () -> true));
        assertArrayEquals(new char[data.length], data);
        return accepted;
    }

    @Test public void resetRequiresLiveSingleUseAccountProofAndKeepsOldPasswordUntilSaved() throws Exception {
        try (var service = start("OPEN")) {
            var initial = prepare(service, firstKey, "");
            var codes = initial.recoveryCodes();
            assertTrue(waitFor(service.finish(initial, "", () -> true)));
            var ctx = waitFor(service.lookupContext(player));
            var permit = waitFor(service.verifyResetFactor(player, "local", ctx, codes.get(0), () -> true));
            assertNotNull(permit);
            assertNull(waitFor(service.verifyResetFactor(player, "local", ctx, codes.get(0), () -> true)));
            assertNull(waitFor(service.verifyResetFactor(player, "local", ctx, "invalid", () -> true)));
            assertTrue(attempt(service, player, false, SECRET, ""));
            var stale = waitFor(service.verifyResetFactor(player, "local", ctx, codes.get(1), () -> true));
            char[] password = (SECRET + "-new").toCharArray();
            assertTrue(waitFor(service.resetPassword(permit, password, () -> true)));
            assertArrayEquals(new char[password.length], password);
            assertFalse(waitFor(service.resetPassword(stale, SECRET.toCharArray(), () -> true)));
            assertFalse(waitFor(service.resetPassword(permit, SECRET.toCharArray(), () -> true)));
            assertFalse(attempt(service, player, false, SECRET, ""));
            assertTrue(attempt(service, player, false, SECRET + "-new", ""));
            assertEquals(1, count("trusted_devices"));
        }
    }

    @Test public void lockingAccountAfterFactorVerificationPreventsReset() throws Exception {
        try (var service = start("OPEN")) {
            var initial = prepare(service, firstKey, "");
            String code = initial.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(initial, "", () -> true)));
            var ctx = waitFor(service.lookupContext(player));
            var permit = waitFor(service.verifyResetFactor(player, "local", ctx, code, () -> true));
            assertNotNull(permit);
            assertTrue(waitFor(service.lock(player.name(), false, true)));
            assertFalse(waitFor(service.resetPassword(permit, (SECRET+"new").toCharArray(), () -> true)));
        }
    }

    @Test public void freshDefaultsRegisterNewPlayerWithoutCreatingAnInvitation() throws Exception {
        try (var service = new AccountService(config(), players())) {
            assertEquals(AccountService.Prompt.REGISTER, lookup(service, player));
            assertTrue(attempt(service, player, true, SECRET, ""));
            assertEquals(0, count("registration_invites"));
            assertEquals(10, count("recovery_codes"));
            assertEquals(AccountService.Prompt.LOGIN, lookup(service, player));
        }
    }

    @Test public void invitedRegistrationConsumesTokenAndRestartKeepsAccount() throws Exception {
        try (var service = start("INVITE_ONLY")) {
            assertEquals(AccountService.Prompt.INVITE, lookup(service, player));
            Path handoff = waitFor(service.issueInviteFile(player.name(), false));
            String token = Files.readString(handoff).strip();
            assertEquals(32, token.length());
            assertFalse(attempt(service, new AccountService.Identity("testplayer", UUID.randomUUID(), false), true, SECRET, token));
            assertFalse(attempt(service, new AccountService.Identity(player.name(), UUID.randomUUID(), true), true, SECRET, token));
            assertTrue(attempt(service, player, true, SECRET, token));
            assertFalse(attempt(service, player, true, SECRET, token));
        }
        try (var service = start("DISABLED")) {
            assertEquals(AccountService.Prompt.LOGIN, lookup(service, player));
            assertTrue(attempt(service, player, false, SECRET, ""));
            assertFalse(attempt(service, player, false, SECRET + "X", ""));
            assertEquals(AccountService.Prompt.DENIED, lookup(service, new AccountService.Identity(player.name().toLowerCase(), UUID.randomUUID(), false)));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + config().resolve("securelogin.db"));
             var stmt = db.createStatement()) {
            try (var row = stmt.executeQuery("SELECT account_status,password_hash FROM accounts")) {
                assertTrue(row.next());
                assertEquals("ACTIVE", row.getString(1));
                assertTrue(row.getString(2).startsWith(Passwords.CURRENT));
            }
            try (var row = stmt.executeQuery("SELECT count(*) FROM registration_invites")) {
                row.next(); assertEquals(0, row.getInt(1));
            }
        }
    }

    @Test public void migrationReservesNamesAndUnknownPlayerFiles() throws Exception {
        Files.writeString(temp.getRoot().toPath().resolve("usercache.json"), "[{\"name\":\"TestPlayer\"}]");
        try (var service = start("PROTECTED_OPEN")) {
            assertEquals(AccountService.Prompt.INVITE, lookup(service, player));
            assertEquals(AccountService.Prompt.REGISTER, lookup(service, new AccountService.Identity("Other", UUID.randomUUID(), false)));
        }
        Files.createDirectories(players());
        Files.createFile(players().resolve(UUID.randomUUID() + ".dat_old"));
        try (var service = start("PROTECTED_OPEN")) {
            assertEquals(AccountService.Prompt.INVITE, lookup(service, new AccountService.Identity("Other", UUID.randomUUID(), false)));
            assertFalse(attempt(service, player, true, SECRET, ""));
        }
    }

    @Test public void openRegistrationIgnoresPreviousReservationsAndAnObsoletePerNameSetting() throws Exception {
        Files.writeString(temp.getRoot().toPath().resolve("ops.json"), "[{\"name\":\"TestPlayer\"},{\"name\":\"OtherOp\"}]");
        Files.createDirectories(players());
        Files.createFile(players().resolve(UUID.randomUUID() + ".dat"));
        try (var service = start("PROTECTED_OPEN")) {
            assertEquals(AccountService.Prompt.INVITE, lookup(service, player));
        }
        try (var service = start("OPEN\nlocalRegistrationName=SomeoneElse")) {
            var other = new AccountService.Identity("OtherOp", UUID.randomUUID(), false);
            assertEquals(AccountService.Prompt.REGISTER, lookup(service, player));
            assertEquals(AccountService.Prompt.REGISTER, lookup(service, other));
            assertTrue(attempt(service, player, true, SECRET, ""));
            assertTrue(attempt(service, other, true, SECRET, ""));
            assertEquals(0, count("registration_invites"));
            assertEquals(AccountService.Prompt.LOGIN, lookup(service, player));
        }
    }

    @Test public void competingRegistrationsPublishExactlyOneAccount() throws Exception {
        try (var service = start("OPEN")) {
            var a = prepare(service, firstKey, "");
            var b = prepare(service, firstKey, "");
            assertNotEquals(a.accountId(), b.accountId());
            var first = service.finish(a, "", () -> true);
            var second = service.finish(b, "", () -> true);
            assertNotEquals(waitFor(first), waitFor(second));
            assertEquals(AccountService.Prompt.LOGIN, lookup(service, player));
        }
    }

    @Test public void revokedWorkCannotRegisterOrConsumeAnInvite() throws Exception {
        try (var service = start("ADMIN_ONLY")) {
            var file = waitFor(service.issueInviteFile(player.name(), false));
            var invite = Files.readString(file).strip();
            var password = SECRET.toCharArray();
            assertNull(waitFor(service.prepare(player, "local", waitFor(service.lookupContext(player)), firstKey, password, invite, () -> true, () -> false)));
            var prepared = prepare(service, firstKey, invite);
            assertFalse(waitFor(service.finish(prepared, "", () -> false)));
            assertTrue(prepared.recoveryCodes().isEmpty());
            assertArrayEquals(new char[password.length], password);
            assertTrue(attempt(service, player, true, SECRET, invite));
        }
    }

    @Test public void disabledOrInvalidConfigFailsClosed() throws Exception {
        try (var service = start("DISABLED")) {
            assertEquals(AccountService.Prompt.DENIED, lookup(service, player));
            assertFalse(attempt(service, player, true, SECRET, ""));
        }
        try (var service = start("TYPO")) {
            assertThrows(ExecutionException.class, () -> lookup(service, player));
        }
    }

    @Test public void unicodeBoundariesNoTruncationAndDistinctSalts() {
        String high = "🍀".repeat(128);
        assertTrue(Passwords.valid(high.toCharArray()));
        assertFalse(Passwords.valid((high + "X").toCharArray()));
        assertFalse(Passwords.valid("短".repeat(11).toCharArray()));
        assertFalse(Passwords.valid((SECRET + "\udc00").toCharArray()));
        String first = Passwords.hash(high.toCharArray());
        String second = Passwords.hash(high.toCharArray());
        assertNotEquals(first, second);
        assertTrue(Passwords.matches(high.toCharArray(), first));
        assertFalse(Passwords.matches(("🍀".repeat(127) + "X").toCharArray(), first));
        assertFalse(Passwords.matches(high.toCharArray(), first.replace("65536", "9999999")));
    }

    @Test public void fiveUnsuccessfulTriesBlockCorrectPasswordUntilExpiry() throws Exception {
        try (var service = start("OPEN")) {
            assertTrue(attempt(service, player, true, SECRET, ""));
            for (int i=0; i<5; i++) assertFalse(attempt(service, player, false, SECRET + "wrong", ""));
            assertFalse(attempt(service, player, false, SECRET, ""));
        }
        AttemptLimits limits = new AttemptLimits();
        for (int i=0; i<5; i++) assertNotNull(limits.reserve("offline/user", "local", 0));
        assertNull(limits.reserve("offline/user", "other", 1));
        assertNotNull(limits.reserve("offline/user", "other", AttemptLimits.WINDOW));
    }

    @Test public void knownOldHashUpgradesOnlyAfterValidPassword() throws Exception {
        try (var service = start("OPEN")) {
            assertTrue(attempt(service, player, true, SECRET, ""));
            byte[] salt = new byte[16];
            new java.security.SecureRandom().nextBytes(salt);
            var legacy = new org.bouncycastle.crypto.generators.Argon2BytesGenerator();
            legacy.init(new org.bouncycastle.crypto.params.Argon2Parameters.Builder(
                    org.bouncycastle.crypto.params.Argon2Parameters.ARGON2_id)
                    .withMemoryAsKB(32768).withIterations(2).withParallelism(1).withSalt(salt).build());
            byte[] digest = new byte[32];
            legacy.generateBytes(SECRET.toCharArray(), digest);
            var encoder = Base64.getEncoder().withoutPadding();
            String old = "$argon2id$v=19$m=32768,t=2,p=1$" + encoder.encodeToString(salt) + "$" + encoder.encodeToString(digest);
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + config().resolve("securelogin.db"));
                 var replace = db.prepareStatement("UPDATE accounts SET password_hash=?");
                 var inspect = db.createStatement()) {
                replace.setString(1, old); replace.executeUpdate();
                assertFalse(attempt(service, player, false, SECRET + "X", ""));
                try (var row = inspect.executeQuery("SELECT password_hash FROM accounts")) {
                    row.next(); assertEquals(old, row.getString(1));
                }
                assertTrue(attempt(service, player, false, SECRET, ""));
                try (var row = inspect.executeQuery("SELECT password_hash FROM accounts")) {
                    row.next(); assertTrue(row.getString(1).startsWith(Passwords.CURRENT));
                }
            }
        }
    }

    @Test public void expiredOrReplacedInvitesCannotEnroll() throws Exception {
        try (var service = start("INVITE_ONLY")) {
            String old = Files.readString(waitFor(service.issueInviteFile(player.name(), false))).strip();
            String active = Files.readString(waitFor(service.issueInviteFile(player.name(), false))).strip();
            assertNotEquals(old, active);
            assertFalse(attempt(service, player, true, SECRET, old));
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + config().resolve("securelogin.db"));
                 var edit = db.createStatement()) { edit.executeUpdate("UPDATE registration_invites SET expires_at=0"); }
            assertFalse(attempt(service, player, true, SECRET, active));
            assertEquals(AccountService.Prompt.INVITE, lookup(service, player));
        }
    }
    private static byte[] anotherKey(int seed) {
        byte[] result = new byte[44];
        result[43] = (byte) seed;
        return result;
    }

    private void sql(String update) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + config().resolve("securelogin.db"));
             var q = db.createStatement()) { q.executeUpdate(update); }
    }

    private int count(String from) throws Exception {
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + config().resolve("securelogin.db"));
             var q = db.createStatement(); var row = q.executeQuery("SELECT COUNT(*) FROM " + from)) {
            assertTrue(row.next());
            return row.getInt(1);
        }
    }

    @Test public void accountDeviceAndCodesAreCreatedOnlyAfterExplicitConfirmation() throws Exception {
        try (var service = start("OPEN")) {
            var context = waitFor(service.lookupContext(player));
            var bad = SECRET.toCharArray();
            assertNull(waitFor(service.prepare(player, "local", context, firstKey, bad, "", () -> false, () -> true)));
            assertArrayEquals(new char[bad.length], bad);
            var ticket = prepare(service, firstKey, "");
            assertEquals(AccountService.Decision.NEW, ticket.decision());
            var codes = ticket.recoveryCodes();
            assertEquals(10L, codes.stream().distinct().count());
            assertTrue(codes.stream().allMatch(c -> c.matches("[A-Za-z0-9_-]{22}")));
            assertEquals(0, count("accounts"));
            assertEquals(0, count("trusted_devices"));
            assertEquals(0, count("recovery_codes"));
            assertFalse(waitFor(service.eligible(ticket, () -> true)));
            assertTrue(waitFor(service.finish(ticket, "", () -> true)));
            assertTrue(ticket.recoveryCodes().isEmpty());
            assertFalse(waitFor(service.finish(ticket, "", () -> true)));
            assertFalse(service.locallyEligible(ticket));
            assertTrue(waitFor(service.eligible(ticket, () -> true)));
            assertTrue(service.locallyEligible(ticket));
            assertEquals(10, count("recovery_codes WHERE typeof(code_hash)='blob' AND length(code_hash)=32"));
            assertEquals(1, count("audit_logs WHERE action='INITIAL_ENROLLMENT'"));
            assertEquals(AccountService.Decision.TRUSTED, prepare(service, firstKey, "").decision());
            service.release(ticket);
            assertFalse(service.locallyEligible(ticket));
        }
    }

    private void grant(AccountService service, AccountService.Ticket ticket, String code) throws Exception {
        assertTrue(waitFor(service.finish(ticket, code, () -> true)));
        assertTrue(waitFor(service.eligible(ticket, () -> true)));
    }

    @Test public void sameDeviceResumeRequiresFreshProofAndAnOnlineIncumbentButNotTheSameAddress() throws Exception {
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            grant(service, owner, "");
            var context = waitFor(service.lookupContext(player));
            assertNull(waitFor(service.prepare(player, "elsewhere", context, firstKey, SECRET.toCharArray(), "",
                    () -> false, () -> true)));
            var retry = waitFor(service.prepare(player, "elsewhere", context, firstKey, SECRET.toCharArray(), "",
                    () -> true, () -> true));
            assertTrue(waitFor(service.finish(retry, "", () -> true)));
            service.joined(owner);
            assertFalse(service.canResumeSession(retry, owner));
            assertTrue(waitFor(service.eligible(retry, () -> true)));
            assertTrue(service.canResumeSession(retry, owner));
            assertFalse(service.canResumeSession(retry, retry));
            assertFalse(service.canResumeSession(retry, null));
            assertFalse(service.canResumeSession(null, owner));
            service.release(owner);
            assertFalse(service.canResumeSession(retry, owner));
            assertTrue(service.locallyEligible(retry));
        }
    }

    @Test public void anotherTrustedDeviceCannotResumeTheFirstEvenFromTheSameAddress() throws Exception {
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            var code = owner.recoveryCodes().get(0);
            grant(service, owner, "");
            service.joined(owner);
            var secondKey = anotherKey(7);
            var second = prepare(service, secondKey, "");
            grant(service, second, code);
            assertFalse(service.canResumeSession(second, owner));
            var retry = prepare(service, secondKey, "");
            grant(service, retry, "");
            assertFalse(service.canResumeSession(retry, owner));
            assertFalse(service.canResumeSession(retry, second));
            service.release(owner);
            service.joined(second);
            assertTrue(service.canResumeSession(retry, second));
            assertTrue(waitFor(service.revoke(player.name(), false, second.deviceId())));
            assertFalse(service.canResumeSession(retry, second));
        }
    }

    @Test public void passwordlessResumeHonorsOptOutAndDeviceRevision() throws Exception {
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            grant(service, owner, "");
            service.joined(owner);
            center(service, owner, Action.ALLOW_PASSWORDLESS, owner.deviceId(), SECRET, "", null);
            var retry = quick(service, firstKey, true);
            grant(service, retry, "");
            assertTrue(service.canResumeSession(retry, owner));
            center(service, owner, Action.REQUIRE_PASSWORD, owner.deviceId(), SECRET, "", null);
            assertFalse(service.canResumeSession(retry, owner));
            assertTrue(service.locallyEligible(owner));

            // Simulate a changed grant independent of in-memory ticket invalidation.
            sql("UPDATE trusted_devices SET revision=revision+1");
            var newer = prepare(service, firstKey, "");
            grant(service, newer, "");
            assertEquals(owner.deviceId(), newer.deviceId());
            assertFalse(service.canResumeSession(newer, owner));
        }
    }

    @Test public void twoUnknownDevicesCannotConsumeTheSameCode() throws Exception {
        try (var service = start("OPEN")) {
            var initial = prepare(service, firstKey, "");
            String code = initial.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(initial, "", () -> true)));
            var a = prepare(service, anotherKey(1), "");
            var b = prepare(service, anotherKey(2), "");
            assertEquals(AccountService.Decision.RECOVERY, a.decision());
            assertEquals(AccountService.Decision.RECOVERY, b.decision());
            var left = service.finish(a, code, () -> true);
            var right = service.finish(b, code, () -> true);
            assertNotEquals(waitFor(left), waitFor(right));
            assertEquals(1, count("recovery_codes WHERE used_at IS NOT NULL"));
            assertEquals(2, count("trusted_devices WHERE device_status='TRUSTED'"));
            assertEquals(1, count("audit_logs WHERE action='RECOVERY_CODE'"));
        }
    }

    @Test public void revokeAndLockInvalidateOutstandingWork() throws Exception {
        try (var service = start("OPEN\nallowRevokedDeviceReauthorization=false")) {
            var first = prepare(service, firstKey, "");
            String recovery = first.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(first, "", () -> true)));
            assertTrue(waitFor(service.eligible(first, () -> true)));
            var pending = prepare(service, firstKey, "");
            assertFalse(waitFor(service.revoke("Other", false, first.deviceId())));
            assertTrue(waitFor(service.revoke(player.name(), false, first.deviceId())));
            assertFalse(service.locallyEligible(first));
            assertFalse(waitFor(service.finish(pending, "", () -> true)));
            assertNull(prepare(service, firstKey, ""));
            var lost = prepare(service, anotherKey(3), "");
            assertTrue(waitFor(service.finish(lost, recovery, () -> true)));
            assertEquals(2, waitFor(service.devices(player.name(), false)).size());
            sql("UPDATE trusted_devices SET device_status='BLOCKED' WHERE device_status='TRUSTED'");
            assertFalse(waitFor(service.eligible(lost, () -> true)));
            assertNull(prepare(service, anotherKey(3), ""));
            var newKey = prepare(service, anotherKey(9), "");
            sql("UPDATE accounts SET account_status='LOCKED'");
            assertFalse(waitFor(service.finish(newKey, recovery, () -> true)));
            assertEquals(AccountService.Prompt.DENIED, lookup(service, player));
        }
    }

    @Test public void oldPendingAccountRequiresPurposeBoundFreshEnrollmentCodeAndOriginalPassword() throws Exception {
        try (var service = start("OPEN")) {
            var hashed = Passwords.hash(SECRET.toCharArray());
            try (var db = DriverManager.getConnection("jdbc:sqlite:" + config().resolve("securelogin.db"))) {
                // Wait for the initialized current schema before seeding an original Phase 2 row.
                assertEquals(AccountService.Prompt.REGISTER, lookup(service, player));
                try (var add = db.prepareStatement("INSERT INTO accounts VALUES(?,'offline','TestPlayer','testplayer',?,?,'PENDING_DEVICE_ENROLLMENT',1,1)")) {
                    add.setString(1, UUID.randomUUID().toString()); add.setString(2, player.uuid().toString());
                    add.setString(3, hashed); add.executeUpdate();
                }
            }
            assertEquals(AccountService.Prompt.MIGRATE, lookup(service, player));
            String ordinary = Files.readString(waitFor(service.issueInviteFile(player.name(), false))).strip();
            assertNull(prepare(service, firstKey, ordinary));
            assertNull(prepare(service, firstKey, ""));
            String enroll = Files.readString(waitFor(service.issueEnrollmentFile(player.name(), false))).strip();
            var ctx = waitFor(service.lookupContext(player));
            assertNull(waitFor(service.prepare(player, "local", ctx, firstKey, (SECRET + "wrong").toCharArray(), enroll, () -> true, () -> true)));
            var ticket = prepare(service, firstKey, enroll);
            assertNotNull(ticket);
            assertEquals(AccountService.Decision.NEW, ticket.decision());
            assertTrue(waitFor(service.finish(ticket, "", () -> true)));
            assertEquals(1, count("trusted_devices WHERE approval_method='ADMIN_ENROLLMENT'"));
            assertEquals(10, count("recovery_codes"));
            assertEquals(0, count("registration_invites"));
            assertEquals(AccountService.Prompt.LOGIN, lookup(service, player));
        }
    }

    @Test public void failedRecoveryIsRateLimitedIndependentlyFromPasswordVerification() throws Exception {
        try (var service = start("OPEN")) {
            var initial = prepare(service, firstKey, "");
            String code = initial.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(initial, "", () -> true)));
            for (int i = 0; i < 5; i++) {
                var ticket = prepare(service, anotherKey(1), "");
                assertNotNull(ticket);
                assertFalse(waitFor(service.finish(ticket, "A".repeat(22), () -> true)));
            }
            assertFalse(waitFor(service.finish(prepare(service, anotherKey(1), ""), code, () -> true)));
            assertTrue(waitFor(service.finish(prepare(service, firstKey, ""), "", () -> true)));
            assertEquals(0, count("recovery_codes WHERE used_at IS NOT NULL"));
        }
    }
    @Test public void expiryAfterCommitDoesNotPublishAdmission() throws Exception {
        try (var service = start("OPEN")) {
            var ticket = prepare(service, firstKey, "");
            // While the SQLite transaction is open, the other connection sees no account.
            // Simulate expiry precisely when the commit becomes visible to another reader.
            assertFalse(waitFor(service.finish(ticket, "", () -> {
                try { return count("accounts") == 0; }
                catch (Exception e) { throw new AssertionError(e); }
            })));
            assertEquals(1, count("accounts"));
            assertEquals(10, count("recovery_codes"));
            assertFalse(service.locallyEligible(ticket));
            assertFalse(waitFor(service.eligible(ticket, () -> true)));
        }
    }

    @Test public void revokeThenReauthorizeCannotReviveOldTicket() throws Exception {
        try (var service = start("OPEN")) {
            var first = prepare(service, firstKey, "");
            String code = first.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(first, "", () -> true)));
            assertTrue(waitFor(service.eligible(first, () -> true)));
            var stale = prepare(service, firstKey, "");
            assertTrue(waitFor(service.revoke(player.name(), false, first.deviceId())));
            var next = prepare(service, firstKey, "");
            assertEquals(AccountService.Decision.RECOVERY, next.decision());
            assertTrue(waitFor(service.finish(next, code, () -> true)));
            assertTrue(waitFor(service.eligible(next, () -> true)));
            assertEquals(first.deviceId(), next.deviceId());
            assertFalse(waitFor(service.finish(stale, "", () -> true)));
            assertFalse(waitFor(service.eligible(first, () -> true)));
            assertFalse(service.locallyEligible(first));
            assertTrue(service.locallyEligible(next));
        }
    }

    private CenterStore.Result center(AccountService service, AccountService.Ticket ticket,
            com.securelogin.network.Center.Action action, UUID target, String password, String value,
            CenterStore.Pending pending) throws Exception {
        var request = new com.securelogin.network.Center.Request(UUID.randomUUID(), action, 0, target, password, value);
        return waitFor(service.manage(ticket,request,pending,() -> true));
    }

    @Test public void authenticatorEnrollmentConsumesItsStepAndOneLaterStepAuthorizesOnlyOneDevice() throws Exception {
        var begin = com.securelogin.network.Center.Action.BEGIN_TOTP;
        var confirm = com.securelogin.network.Center.Action.CONFIRM_TOTP;
        try (var service = start("OPEN")) {
            var owner = prepare(service,firstKey,"");
            assertTrue(waitFor(service.finish(owner,"",() -> true)));
            assertTrue(waitFor(service.eligible(owner,() -> true)));
            assertThrows(ExecutionException.class,() -> center(service,owner,begin,owner.deviceId(),SECRET+"wrong","",null));
            var exchange = center(service,owner,begin,owner.deviceId(),SECRET,"",null);
            assertEquals(0,count("account_totp"));
            byte[] seed = exchange.pending().seed();
            long step = System.currentTimeMillis()/30000;
            String used = Totp.code(seed,step);
            assertThrows(ExecutionException.class,() -> center(service,owner,confirm,owner.deviceId(),"","bad",exchange.pending()));
            center(service,owner,confirm,owner.deviceId(),"",used,exchange.pending());
            assertEquals(1,count("account_totp WHERE length(secret)=48"));
            assertFalse(waitFor(service.finish(prepare(service,anotherKey(1),""),used,() -> true)));
            var a = prepare(service,anotherKey(2),"");
            var b = prepare(service,anotherKey(3),"");
            String fresh = Totp.code(seed,step+1);
            var first = service.finish(a,fresh,() -> true);
            var second = service.finish(b,fresh,() -> true);
            assertNotEquals(waitFor(first),waitFor(second));
            assertEquals(1,count("trusted_devices WHERE approval_method='TOTP'"));
            assertEquals(2,count("login_history WHERE event='SECOND_FACTOR_DENIED'"));
            assertEquals(0,count("recovery_codes WHERE used_at IS NOT NULL"));
            center(service,owner,com.securelogin.network.Center.Action.DISABLE_TOTP,owner.deviceId(),SECRET,"",null);
            assertEquals(0,count("account_totp"));
        }
    }

    private AccountService.Ticket quick(AccountService service, byte[] key, boolean signed) throws Exception {
        return waitFor(service.preparePasswordless(player, "local", waitFor(service.lookupContext(player)),
                key, () -> signed, () -> true));
    }

    @Test public void passwordlessRequiresExplicitOptInCurrentPasswordAndMatchingLiveDevice() throws Exception {
        var enable = com.securelogin.network.Center.Action.ALLOW_PASSWORDLESS;
        var disable = com.securelogin.network.Center.Action.REQUIRE_PASSWORD;
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            String recovery = owner.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(owner, "", () -> true)));
            assertTrue(waitFor(service.eligible(owner, () -> true)));
            assertFalse(waitFor(service.lookupContext(player)).offersPasswordless());
            assertNull(quick(service, firstKey, true));
            assertThrows(ExecutionException.class, () -> center(service,owner,enable,owner.deviceId(),SECRET+"wrong","",null));
            center(service,owner,enable,owner.deviceId(),SECRET,"",null);
            assertNull(quick(service, anotherKey(15), true));
            assertNull(quick(service, firstKey, false));
            var quick = quick(service, firstKey, true);
            assertTrue(waitFor(service.finish(quick, "", () -> true)));
            assertTrue(waitFor(service.eligible(quick, () -> true)));
            service.joined(quick);
            var stale = quick(service, firstKey, true);
            center(service,quick,disable,owner.deviceId(),SECRET,"",null);
            assertTrue(service.locallyEligible(quick));
            assertFalse(waitFor(service.finish(stale, "", () -> true)));
            assertNull(quick(service, firstKey, true));

            center(service,owner,enable,owner.deviceId(),SECRET,"",null);
            assertTrue(waitFor(service.restrictDevice(player.name(),false,owner.deviceId(),true)));
            assertNull(quick(service, firstKey, true));
            assertEquals(0,count("trusted_devices WHERE passwordless=1"));
            var other = prepare(service, anotherKey(15), "");
            assertTrue(waitFor(service.finish(other, recovery, () -> true)));
            assertFalse(waitFor(service.lookupContext(player)).offersPasswordless());
        }
    }

    @Test public void blockedKeyIsScopedToItsAccountAndOnlyOwnerCanReleaseItForReauthorization() throws Exception {
        var unblock = com.securelogin.network.Center.Action.UNBLOCK;
        try (var service = start("OPEN\nallowRevokedDeviceReauthorization=false")) {
            var owner = prepare(service, firstKey, "");
            String code = owner.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(owner, "", () -> true)));
            assertTrue(waitFor(service.eligible(owner, () -> true)));

            byte[] candidateKey = anotherKey(5);
            var candidate = prepare(service, candidateKey, "");
            UUID target = candidate.deviceId();
            assertFalse(waitFor(service.decideOnline(candidate, owner, true, () -> true)));
            assertNull(prepare(service, candidateKey, ""));

            var other = new AccountService.Identity("OtherPlayer", UUID.randomUUID(), false);
            var foreign = waitFor(service.prepare(other, "local", waitFor(service.lookupContext(other)), candidateKey,
                    SECRET.toCharArray(), "", () -> true, () -> true));
            assertEquals(AccountService.Decision.NEW, foreign.decision());
            assertTrue(waitFor(service.finish(foreign, "", () -> true)));
            assertTrue(waitFor(service.eligible(foreign, () -> true)));
            assertThrows(ExecutionException.class, () -> center(service, foreign, unblock, target, SECRET, "", null));
            assertThrows(ExecutionException.class, () -> center(service, owner, unblock, target, SECRET+"wrong", "", null));
            assertNull(prepare(service, candidateKey, ""));

            center(service, owner, unblock, target, SECRET, "", null);
            assertEquals(1, count("audit_logs WHERE action='PLAYER_UNBLOCK' AND device_id='"+target
                    +"' AND actor_id='"+owner.deviceId()+"'"));
            assertThrows(ExecutionException.class, () -> center(service, owner, unblock, target, SECRET, "", null));
            var pending = prepare(service, candidateKey, "");
            assertEquals(AccountService.Decision.RECOVERY, pending.decision());
            assertFalse(waitFor(service.finish(pending, "", () -> true)));
            var recovered = prepare(service, candidateKey, "");
            assertTrue(waitFor(service.finish(recovered, code, () -> true)));
            assertTrue(waitFor(service.eligible(recovered, () -> true)));
        }
    }

    @Test public void operatorCommandsAuditThePlayerAndRejectReleasedTickets() throws Exception {
        try (var service = start("OPEN")) {
            var operator = prepare(service, firstKey, "");
            assertTrue(waitFor(service.finish(operator, "", () -> true)));
            assertTrue(waitFor(service.eligible(operator, () -> true)));
            String actor = "OP/" + player.uuid();
            waitFor(service.issueInviteFile("NewPlayer", false, operator));
            assertTrue(waitFor(service.report("NewPlayer", false, true)).contains(actor + " INVITE_ISSUED"));
            waitFor(service.reload(() -> {}, operator));
            assertEquals(1, count("admin_events WHERE action='CONFIG_RELOADED' AND actor='" + actor + "'"));

            var target = new AccountService.Identity("OtherPlayer", UUID.randomUUID(), false);
            assertTrue(attempt(service, target, true, SECRET, ""));
            var device = UUID.fromString(waitFor(service.devices(target.name(), false)).get(0).split(" ")[0]);
            waitFor(service.issueRecovery(target.name(), false, operator));
            assertTrue(waitFor(service.lock(target.name(), false, true, operator)));
            assertTrue(waitFor(service.lock(target.name(), false, false, operator)));
            assertTrue(waitFor(service.restrictDevice(target.name(), false, device, true, operator)));
            String audit = waitFor(service.report(target.name(), false, true));
            for (String action : java.util.List.of("RECOVERY_ISSUED", "ACCOUNT_LOCKED", "ACCOUNT_UNLOCKED", "ADMIN_BLOCKED")) {
                assertTrue(audit.contains(actor + " " + action));
            }
            var report = waitFor(service.audit(operator, target.name()));
            assertEquals(target.name(), report.name());
            assertTrue(report.entries().stream().anyMatch(entry -> entry.action().equals("ADMIN_BLOCKED")
                    && entry.actor().equals(actor) && entry.target().equals(device.toString())));

            service.release(operator);
            assertThrows(ExecutionException.class, () -> waitFor(service.audit(operator, target.name())));
            assertThrows(ExecutionException.class, () -> waitFor(service.lock(target.name(), false, true, operator)));
            assertTrue(waitFor(service.lock(target.name(), false, true)));
            assertTrue(waitFor(service.report(target.name(), false, true)).contains("CONSOLE ACCOUNT_LOCKED"));
        }
    }

    @Test public void adminDirectoryFiltersByDomainAndNameAndRollsBackAnAbandonedChange() throws Exception {
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            assertTrue(waitFor(service.finish(owner,"",() -> true)));
            assertTrue(waitFor(service.eligible(owner,() -> true)));
            for (int i=0; i<7; i++) {
                String domain=i==6 ? "online" : "offline";
                String name=i==5 ? "MemberX" : "Member_"+i;
                sql("INSERT INTO accounts SELECT '"+UUID.randomUUID()+"','"+domain+"','"+name+"',lower('"+name+"'),'"+
                        UUID.randomUUID()+"',password_hash,account_status,created_at,updated_at FROM accounts WHERE username='TestPlayer'");
            }
            var query=new AdminPanel.Query("mEMBER_",0,"",0);
            var first=waitFor(service.adminPanel(owner,query,AdminPanel.Action.SEARCH,null,() -> true)).page();
            assertEquals(4,first.rows().size());
            assertTrue(first.more());
            var second=waitFor(service.adminPanel(owner,new AdminPanel.Query(query.filter(),1,"",0),
                    AdminPanel.Action.NEXT,null,() -> true)).page();
            assertFalse(second.more());
            assertEquals(1,second.rows().size());
            assertEquals("Member_4",second.rows().get(0).name());

            var detail=new AdminPanel.Query("",0,player.name(),0);
            var checks=new java.util.concurrent.atomic.AtomicInteger();
            assertThrows(ExecutionException.class,() -> waitFor(service.adminPanel(owner,detail,AdminPanel.Action.LOCK,
                    null,() -> checks.incrementAndGet()==1)));
            assertTrue(service.locallyEligible(owner));
            assertEquals(0,count("admin_events WHERE action='ACCOUNT_LOCKED'"));
            var profile = waitFor(service.adminPanel(owner,detail,AdminPanel.Action.SELECT,null,() -> true)).page().profile();
            assertEquals("ACTIVE", profile.status());
            assertEquals(owner.accountId(), profile.accountId());
            assertEquals(player.uuid(), profile.minecraftId());
            assertFalse(profile.onlineMode());
        }
    }

    @Test public void deviceDeletionRevokesAccessAndOnlyReauthorizationRestoresTheRow() throws Exception {
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            var codes = owner.recoveryCodes();
            assertTrue(waitFor(service.finish(owner, "", () -> true)));
            assertTrue(waitFor(service.eligible(owner, () -> true)));
            var key = anotherKey(7);
            var other = prepare(service, key, "");
            assertTrue(waitFor(service.finish(other, codes.get(0), () -> true)));
            assertTrue(waitFor(service.eligible(other, () -> true)));
            var id = other.deviceId();
            center(service, owner, Action.ALLOW_PASSWORDLESS, id, SECRET, "", null);
            var stale = quick(service, key, true);
            assertNotNull(stale);
            assertThrows(ExecutionException.class, () -> center(service, owner, Action.DELETE_DEVICE, id, SECRET+"wrong", "", null));

            var result = center(service, owner, Action.DELETE_DEVICE, id, SECRET, "", null).view();
            assertEquals(Action.DEVICES, result.action());
            assertEquals(1, result.rows().size());
            assertTrue(result.rows().get(0).startsWith(owner.deviceId()+"|"));
            assertFalse(service.locallyEligible(other));
            assertFalse(waitFor(service.finish(stale, "", () -> true)));
            assertNull(quick(service, key, true));
            assertThrows(ExecutionException.class, () -> center(service, owner, Action.DELETE_DEVICE, id, SECRET, "", null));
            assertEquals(1, count("audit_logs WHERE action='PLAYER_DELETE_DEVICE' AND device_id='"+id+"' AND actor_id='"+owner.deviceId()+"'"));
            var retry = prepare(service, key, "");
            assertEquals(AccountService.Decision.RECOVERY, retry.decision());
            assertNotEquals(id, retry.deviceId());
            assertTrue(waitFor(service.finish(retry, codes.get(1), () -> true)));
            var listing = center(service, owner, Action.DEVICES, id, "", "", null).view();
            assertTrue(listing.rows().stream().anyMatch(row -> row.startsWith(retry.deviceId()+"|") && row.endsWith("|TRUSTED|0")));
            center(service, owner, Action.DELETE_DEVICE, owner.deviceId(), SECRET, "", null);
            assertFalse(service.locallyEligible(owner));
        }
    }

    @Test public void deletingBlockedRecordLiftsBlockAcrossRestartAndClampsLastPage() throws Exception {
        var key = anotherKey(8);
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            assertTrue(waitFor(service.finish(owner, "", () -> true)));
            assertTrue(waitFor(service.eligible(owner, () -> true)));
            UUID target = null;
            for (int i=4; i<=8; i++) {
                var candidate = prepare(service, anotherKey(i), "");
                target = candidate.deviceId();
                assertFalse(waitFor(service.decideOnline(candidate, owner, true, () -> true)));
            }
            var foreignIdentity = new AccountService.Identity("OtherPlayer", UUID.randomUUID(), false);
            var foreign = waitFor(service.prepare(foreignIdentity, "local", waitFor(service.lookupContext(foreignIdentity)), key,
                    SECRET.toCharArray(), "", () -> true, () -> true));
            assertTrue(waitFor(service.finish(foreign, "", () -> true)));
            assertTrue(waitFor(service.eligible(foreign, () -> true)));
            var deletion = new Request(UUID.randomUUID(), Action.DELETE_DEVICE, 1, target, SECRET, "");
            assertThrows(ExecutionException.class, () -> waitFor(service.manage(foreign, deletion, null, () -> true)));
            assertNull(prepare(service, key, ""));
            var page = waitFor(service.manage(owner, deletion, null, () -> true)).view();
            assertEquals(0, page.page());
            assertFalse(page.more());
            assertEquals(5, page.rows().size());
            assertEquals(0, count("trusted_devices WHERE device_id='"+target+"'"));
            assertEquals(1, count("audit_logs WHERE action='ONLINE_BLOCKED' AND device_id='"+target+"'"));
            assertEquals(0, count("pragma_foreign_key_check"));
        }
        try (var restarted = start("OPEN")) {
            var candidate = prepare(restarted, key, "");
            assertEquals(AccountService.Decision.RECOVERY, candidate.decision());
            assertFalse(waitFor(restarted.finish(candidate, "", () -> true)));
            var owner = prepare(restarted, firstKey, "");
            assertTrue(waitFor(restarted.finish(owner, "", () -> true)));
            assertTrue(waitFor(restarted.eligible(owner, () -> true)));
            assertFalse(center(restarted, owner, Action.DEVICES, owner.deviceId(), "", "", null).view().more());
        }
    }

    @Test public void versionSixUpgradePreservesAuditAndDeletingARevokedKeyAllowsFreshVerification() throws Exception {
        var key = anotherKey(11);
        try (var service = start("OPEN")) {
            var owner = prepare(service, firstKey, "");
            String code = owner.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(owner, "", () -> true)));
            assertTrue(waitFor(service.finish(prepare(service, key, ""), code, () -> true)));
        }
        // Recreate the v6 audit foreign key against populated device and audit tables.
        sql("""
                CREATE TABLE legacy_audit(audit_id INTEGER PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts,
                    device_id TEXT NOT NULL REFERENCES trusted_devices, action TEXT NOT NULL, created_at INTEGER NOT NULL,
                    actor_type TEXT NOT NULL DEFAULT 'UNKNOWN', actor_id TEXT)
                """);
        sql("INSERT INTO legacy_audit SELECT * FROM audit_logs");
        sql("DROP TABLE audit_logs");
        sql("ALTER TABLE legacy_audit RENAME TO audit_logs");
        sql("CREATE INDEX audit_time ON audit_logs(created_at)");
        sql("CREATE INDEX audit_account ON audit_logs(account_id,created_at)");
        sql("ALTER TABLE admin_events DROP COLUMN actor");
        sql("PRAGMA user_version=6");
        try (var service = start("OPEN\nallowRevokedDeviceReauthorization=false")) {
            var owner = prepare(service, firstKey, "");
            assertTrue(waitFor(service.finish(owner, "", () -> true)));
            assertTrue(waitFor(service.eligible(owner, () -> true)));
            var devices = center(service, owner, Action.DEVICES, owner.deviceId(), "", "", null).view();
            assertEquals(2, devices.rows().size());
            var target = prepare(service, key, "").deviceId();
            center(service, owner, Action.REVOKE, target, SECRET, "", null);
            assertNull(prepare(service, key, ""));
            center(service, owner, Action.DELETE_DEVICE, target, SECRET, "", null);
            assertEquals(AccountService.Decision.RECOVERY, prepare(service, key, "").decision());
            assertEquals(1, count("audit_logs WHERE device_id='"+target+"' AND action='RECOVERY_CODE'"));
            assertEquals(0, count("pragma_foreign_key_check"));
        }
    }

    @Test public void confirmedRecoveryRotationDeviceOwnershipAndPasswordInvalidation() throws Exception {
        try (var service=start("OPEN")) {
            var owner=prepare(service,firstKey,"");
            String original=owner.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(owner,"",() -> true)));
            assertTrue(waitFor(service.eligible(owner,() -> true)));
            var device=owner.deviceId();
            var codes=center(service,owner,com.securelogin.network.Center.Action.BEGIN_CODES,device,SECRET,"",null);
            assertEquals(10,count("recovery_codes"));
            assertThrows(ExecutionException.class,() -> center(service,owner,com.securelogin.network.Center.Action.CONFIRM_CODES,device,"","",null));
            center(service,owner,com.securelogin.network.Center.Action.CONFIRM_CODES,device,"","",codes.pending());
            assertFalse(waitFor(service.finish(prepare(service,anotherKey(2),""),original,() -> true)));
            var other=prepare(service,anotherKey(3),"");
            assertTrue(waitFor(service.finish(other,codes.view().rows().get(0),() -> true)));
            assertTrue(waitFor(service.eligible(other,() -> true)));
            var rename=com.securelogin.network.Center.Action.RENAME;
            assertThrows(ExecutionException.class,() -> center(service,owner,rename,UUID.randomUUID(),SECRET,"Desktop",null));
            center(service,owner,rename,other.deviceId(),SECRET,"Desktop",null);
            assertEquals(1,count("trusted_devices WHERE device_name='Desktop'"));
            center(service,owner,com.securelogin.network.Center.Action.REVOKE,other.deviceId(),SECRET,"",null);
            assertFalse(service.locallyEligible(other));
            center(service,owner,com.securelogin.network.Center.Action.PASSWORD,device,SECRET,SECRET+"new",null);
            assertFalse(service.locallyEligible(owner));
            assertFalse(attempt(service,player,false,SECRET,""));
            assertTrue(attempt(service,player,false,SECRET+"new",""));
        }
    }

    @Test public void administrativeRecoveryIsScopedExpiresAndCanBeConsumedOnlyOnce() throws Exception {
        try (var service=start("OPEN")) {
            assertTrue(attempt(service,player,true,SECRET,""));
            assertThrows(ExecutionException.class,() -> waitFor(service.issueRecovery(player.name(),true)));
            String replaced=Files.readString(waitFor(service.issueRecovery(player.name(),false))).strip();
            String expired=Files.readString(waitFor(service.issueRecovery(player.name(),false))).strip();
            assertFalse(waitFor(service.finish(prepare(service,anotherKey(1),""),replaced,() -> true)));
            sql("UPDATE admin_recovery SET expires_at=1");
            assertFalse(waitFor(service.finish(prepare(service,anotherKey(2),""),expired,() -> true)));
            String live=Files.readString(waitFor(service.issueRecovery(player.name(),false))).strip();
            var other=new AccountService.Identity("OtherPlayer",UUID.randomUUID(),false);
            assertTrue(attempt(service,other,true,SECRET,""));
            var foreign=waitFor(service.prepare(other,"local",waitFor(service.lookupContext(other)),anotherKey(8),
                    SECRET.toCharArray(),"",() -> true,() -> true));
            assertFalse(waitFor(service.finish(foreign,live,() -> true)));
            var a=prepare(service,anotherKey(3),"");
            var b=prepare(service,anotherKey(4),"");
            var one=service.finish(a,live,() -> true);
            var two=service.finish(b,live,() -> true);
            assertNotEquals(waitFor(one),waitFor(two));
            assertEquals(0,count("admin_recovery"));
            assertEquals(1,count("trusted_devices WHERE approval_method='ADMIN_RECOVERY'"));
            assertEquals(20,count("recovery_codes WHERE used_at IS NULL"));
            String audit=waitFor(service.report(player.name(),false,true));
            assertTrue(audit.contains("RECOVERY_ISSUED"));
            assertTrue(audit.contains("ADMIN_RECOVERY"));
            assertFalse(audit.contains(live));
        }
    }

    @Test public void lockUnlockInvalidatesPriorTicketsCancelsRecoveryAndBlockSurvivesUnlock() throws Exception {
        try (var service=start("OPEN")) {
            var owner=prepare(service,firstKey,"");
            assertTrue(waitFor(service.finish(owner,"",() -> true)));
            assertTrue(waitFor(service.eligible(owner,() -> true)));
            var stale=prepare(service,firstKey,"");
            var oldContext=waitFor(service.lookupContext(player));
            waitFor(service.issueRecovery(player.name(),false));
            assertTrue(waitFor(service.lock(player.name(),false,true)));
            assertEquals(AccountService.Prompt.DENIED,lookup(service,player));
            assertFalse(service.locallyEligible(owner));
            assertEquals(0,count("admin_recovery"));
            assertThrows(ExecutionException.class,() -> waitFor(service.issueRecovery(player.name(),false)));
            assertTrue(waitFor(service.lock(player.name(),false,false)));
            assertNull(waitFor(service.prepare(player,"local",oldContext,firstKey,SECRET.toCharArray(),"",() -> true,() -> true)));
            assertFalse(waitFor(service.finish(stale,"",() -> true)));
            assertTrue(waitFor(service.restrictDevice(player.name(),false,owner.deviceId(),true)));
            assertNull(prepare(service,firstKey,""));
            assertEquals(1,count("audit_logs WHERE action='ADMIN_BLOCKED' AND actor_type='CONSOLE'"));
        }
    }

    @Test public void reloadKeepsCurrentChallengeAndRejectsInvalidPolicyAtomically() throws Exception {
        try(var service=start("OPEN")) {
            var old=waitFor(service.lookupContext(player));
            Files.writeString(config().resolve("accounts.properties"),"registrationMode=DISABLED");
            Files.writeString(config().resolve("management.properties"),"maximumTrustedDevices=0");
            assertThrows(ExecutionException.class,() -> waitFor(service.reload(() -> fail("invalid policy published"))));
            assertEquals(AccountService.Prompt.REGISTER,lookup(service,player));
            Files.writeString(config().resolve("management.properties"),"maximumTrustedDevices=1\nhistoryDays=1");
            waitFor(service.reload(() -> {}));
            assertEquals(AccountService.Prompt.DENIED,lookup(service,player));
            var owner=waitFor(service.prepare(player,"local",old,firstKey,SECRET.toCharArray(),"",() -> true,() -> true));
            assertNotNull(owner);
            String backup=owner.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(owner,"",() -> true)));
            assertFalse(waitFor(service.finish(prepare(service,anotherKey(1),""),backup,() -> true)));
            assertEquals(10,count("recovery_codes WHERE used_at IS NULL"));
            sql("INSERT INTO login_history(account_id,event,at) SELECT account_id,'JOINED',1 FROM accounts");
            waitFor(service.cleanExpired());
            assertEquals(0,count("login_history WHERE at=1"));
        }
    }

    @Test public void databaseMaintenanceLockLeavesExistingOnlineEligibilityAndRecoveryUnchanged() throws Exception {
        try(var service=start("OPEN")) {
            var owner=prepare(service,firstKey,"");
            String code=owner.recoveryCodes().get(0);
            assertTrue(waitFor(service.finish(owner,"",() -> true)));
            assertTrue(waitFor(service.eligible(owner,() -> true)));
            var candidate=prepare(service,anotherKey(1),"");
            try(var writer=DriverManager.getConnection("jdbc:sqlite:"+config().resolve("securelogin.db"));
                var stmt=writer.createStatement()) {
                writer.setAutoCommit(false);
                stmt.executeUpdate("UPDATE accounts SET updated_at=updated_at");
                assertThrows(ExecutionException.class,() -> waitFor(service.finish(candidate,code,() -> true)));
                assertTrue(service.locallyEligible(owner));
                writer.rollback();
            }
            assertEquals(0,count("recovery_codes WHERE used_at IS NOT NULL"));
            assertTrue(waitFor(service.finish(prepare(service,anotherKey(1),""),code,() -> true)));
        }
    }

    @Test public void upgradeFromFiveRequiresPasswordAndOptInSurvivesRestart() throws Exception {
        try (var service = start("OPEN")) {
            assertTrue(attempt(service, player, true, SECRET, ""));
        }
        sql("ALTER TABLE trusted_devices DROP COLUMN passwordless");
        sql("ALTER TABLE admin_events DROP COLUMN actor");
        sql("PRAGMA user_version=5");
        try (var service = start("OPEN")) {
            assertNull(quick(service, firstKey, true));
            var owner = prepare(service, firstKey, "");
            assertEquals(AccountService.Decision.TRUSTED, owner.decision());
            assertTrue(waitFor(service.finish(owner, "", () -> true)));
            assertTrue(waitFor(service.eligible(owner, () -> true)));
            center(service,owner,com.securelogin.network.Center.Action.ALLOW_PASSWORDLESS,owner.deviceId(),SECRET,"",null);
        }
        try (var restarted = start("OPEN")) {
            var ticket = quick(restarted, firstKey, true);
            assertTrue(waitFor(restarted.finish(ticket, "", () -> true)));
            assertTrue(waitFor(restarted.eligible(ticket, () -> true)));
        }
    }

    @Test public void versionFourRetiresPortableKeyOnceAndCanRebindWithAnExistingRecoveryCode() throws Exception {
        String code;
        UUID account;
        try (var service = start("OPEN")) {
            var first = prepare(service, firstKey, "");
            code = first.recoveryCodes().get(0);
            account = first.accountId();
            assertTrue(waitFor(service.finish(first, "", () -> true)));
        }
        sql("ALTER TABLE trusted_devices DROP COLUMN passwordless");
        sql("ALTER TABLE admin_events DROP COLUMN actor");
        sql("PRAGMA user_version=4");
        try (var service = start("OPEN")) {
            assertNull(prepare(service, firstKey, ""));
            var fresh = prepare(service, anotherKey(7), "");
            assertEquals(account, fresh.accountId());
            assertEquals(AccountService.Decision.RECOVERY, fresh.decision());
            assertTrue(waitFor(service.finish(fresh, code, () -> true)));
        }
        try (var service = start("OPEN")) {
            assertEquals(AccountService.Decision.TRUSTED, prepare(service, anotherKey(7), "").decision());
            assertEquals(1,count("trusted_devices WHERE device_status='BLOCKED'"));
            assertEquals(9,count("recovery_codes WHERE used_at IS NULL"));
        }
    }

    @Test public void versionTwoUpgradeRetiresPortableKeysAndPreservesRecoveryAndAccount() throws Exception {
        UUID account;
        UUID device;
        try (var service=start("OPEN")) {
            var first=prepare(service,firstKey,"");
            account=first.accountId();
            device=first.deviceId();
            assertTrue(waitFor(service.finish(first,"",() -> true)));
        }
        // Reconstruct the previous release's schema in the disposable JUnit directory.
        sql("DROP TABLE admin_events");
        sql("DROP TABLE admin_recovery");
        sql("DROP TABLE account_controls");
        sql("DROP INDEX audit_time");
        sql("DROP INDEX audit_account");
        sql("ALTER TABLE audit_logs DROP COLUMN actor_id");
        sql("ALTER TABLE audit_logs DROP COLUMN actor_type");
        sql("DROP TABLE account_totp");
        sql("DROP TABLE login_history");
        sql("ALTER TABLE trusted_devices DROP COLUMN passwordless");
        sql("PRAGMA user_version=2");
        Files.delete(config().resolve("totp-master.key"));
        try (var upgraded=start("INVITE_ONLY")) {
            assertNull(prepare(upgraded,firstKey,""));
            var replacement=prepare(upgraded,anotherKey(2),"");
            assertEquals(account,replacement.accountId());
            assertNotEquals(device,replacement.deviceId());
            assertEquals(AccountService.Decision.RECOVERY,replacement.decision());
            assertEquals(1,count("pragma_user_version WHERE user_version=9"));
            assertEquals(10,count("recovery_codes WHERE used_at IS NULL"));
            assertEquals(0,count("account_totp"));
        }
    }

    @Test public void realVersionOneSchemaMigratesWithoutSilentlyAuthorizingLegacyAccount() throws Exception {
        Files.createDirectories(config());
        UUID account = UUID.randomUUID();
        sql("CREATE TABLE accounts(account_id TEXT PRIMARY KEY NOT NULL,domain TEXT NOT NULL,username TEXT NOT NULL,normalized_username TEXT NOT NULL,minecraft_uuid TEXT UNIQUE NOT NULL,password_hash TEXT NOT NULL,account_status TEXT NOT NULL CHECK(account_status IN ('PENDING_DEVICE_ENROLLMENT','LOCKED')),created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,UNIQUE(domain,normalized_username))");
        sql("CREATE TABLE registration_invites(token_hash BLOB PRIMARY KEY NOT NULL,domain TEXT NOT NULL,bound_username TEXT COLLATE NOCASE NOT NULL,expires_at INTEGER NOT NULL,UNIQUE(domain,bound_username))");
        sql("CREATE TABLE reserved_names(name TEXT PRIMARY KEY NOT NULL)");
        sql("CREATE TABLE migration_flags(flag TEXT PRIMARY KEY NOT NULL)");
        sql("INSERT INTO migration_flags VALUES('legacy_world')");
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + config().resolve("securelogin.db"));
             var add = db.prepareStatement("INSERT INTO accounts VALUES(?,'offline','TestPlayer','testplayer',?,?,'PENDING_DEVICE_ENROLLMENT',1,1)")) {
            add.setString(1, account.toString()); add.setString(2, player.uuid().toString());
            add.setString(3, Passwords.hash(SECRET.toCharArray())); add.executeUpdate();
        }
        sql("PRAGMA user_version=1");
        try (var service = start("OPEN")) {
            var context = waitFor(service.lookupContext(player));
            assertEquals(AccountService.Prompt.MIGRATE, context.prompt());
            assertEquals(account, context.accountId());
            assertEquals(0, count("trusted_devices"));
            assertEquals(0, count("recovery_codes"));
            assertEquals(1, count("migration_flags"));
            assertNull(prepare(service, firstKey, ""));
            assertEquals(1, count("pragma_user_version WHERE user_version=9"));
        }
    }
}
