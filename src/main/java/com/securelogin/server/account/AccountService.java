package com.securelogin.server.account;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import com.securelogin.network.AdminPanel;
import com.securelogin.network.DeviceRotation;

public final class AccountService implements AutoCloseable {
    public enum Prompt { LOGIN, REGISTER, INVITE, DENIED, MIGRATE }
    public enum Decision { TRUSTED, NEW, RECOVERY }
    public record Alert(Identity identity, UUID accountId, String event) {}
    public record Context(Prompt prompt, UUID accountId, long epoch, AccountStore.Rules rules, boolean offersPasswordless) {}
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{1,16}");
    private static final Pattern INVITE = Pattern.compile("[A-Za-z0-9_-]{32}");
    private static final Pattern RECOVERY = Pattern.compile("[A-Za-z0-9_-]{22}");
    public record Identity(String name, UUID uuid, boolean onlineMode) {
        public Identity {
            Objects.requireNonNull(uuid);
            if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("Invalid account name");
        }
        String key() { return name.toLowerCase(Locale.ROOT); }
        String domain() { return onlineMode ? "online" : "offline"; }
    }

    public final class Ticket {
        final AccountService owner = AccountService.this;
        final Identity identity;
        final AccountStore.Plan plan;
        final boolean passwordlessLogin;
        // Set by finish() on the DB worker. A stale challenge or a cancelled exchange isn't a bad factor.
        String loginMethod;
        boolean invalidFactor;
        private volatile boolean joined;
        // Only the current connection follows a successful "sign out others" epoch change.
        private volatile long epoch;
        final byte[] key;
        final String replacement;
        final byte[] inviteHash;
        final List<byte[]> recoveryHashes;
        private final UUID accountId;
        private final String ip;
        private volatile List<String> codes;
        private final AtomicBoolean consumed = new AtomicBoolean();
        private volatile boolean released;
        private volatile boolean committed;
        private volatile boolean granted;

        private Ticket(Identity identity, UUID accountId, String ip, AccountStore.Plan plan, byte[] key,
                       String replacement, byte[] inviteHash, boolean passwordlessLogin) throws Exception {
            this.passwordlessLogin = passwordlessLogin;
            this.identity = identity;
            this.accountId = accountId;
            this.ip = ip;
            this.plan = plan;
            this.epoch = plan.before().epoch();
            this.key = key;
            this.replacement = replacement;
            this.inviteHash = inviteHash;
            List<String> fresh = new ArrayList<>();
            List<byte[]> hashes = new ArrayList<>();
            if (decision() == Decision.NEW) {
                while (fresh.size() < 10) {
                    String code = token(16);
                    if (!fresh.contains(code)) {
                        fresh.add(code);
                        hashes.add(AccountStore.digest(code));
                    }
                }
            }
            codes = List.copyOf(fresh);
            recoveryHashes = List.copyOf(hashes);
        }

        public String fingerprint() {
            try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(key)); }
            catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        }
        public UUID accountId() { return accountId; }
        public UUID deviceId() { return plan.deviceId(); }
        public long epoch() { return epoch; }
        public Decision decision() { return plan.decision(); }
        public List<String> recoveryCodes() { return codes; }

        // Use the state committed by finish(), including enrollments and reauthorizations.
        long authorizedRevision() {
            var previous = plan.previous();
            return previous == null ? 1 : previous.revision() + (decision() == Decision.RECOVERY ? 1 : 0);
        }

        String verifiedHash() { return replacement != null ? replacement : plan.before().hash(); }
    }

    public static final class ResetPermit {
        private final Identity identity;
        private final Context context;
        private final AccountStore.Snapshot before;
        private final AtomicBoolean used = new AtomicBoolean();

        private ResetPermit(Identity identity, Context context, AccountStore.Snapshot before) {
            this.identity = identity;
            this.context = context;
            this.before = before;
        }
    }

    public CompletionStage<ResetPermit> verifyResetFactor(Identity id, String ip, Context context, String code,
                                                          BooleanSupplier valid) {
        boolean otp = code.matches("[0-9]{6}");
        if (context.prompt() != Prompt.LOGIN || (!otp && !RECOVERY.matcher(code).matches()))
            return CompletableFuture.completedFuture(null);
        var attempt = recoveryLimits.reserve(context.accountId().toString(), ip, System.nanoTime());
        if (attempt == null) return CompletableFuture.completedFuture(null);
        return submit(database, () -> {
            var before = store.verifyResetFactor(id, context, code, otp, valid);
            if (before == null) return null;
            recoveryLimits.success(attempt);
            return new ResetPermit(id, context, before);
        });
    }

    public CompletionStage<Boolean> resetPassword(ResetPermit permit, char[] password, BooleanSupplier valid) {
        if (permit == null || !Passwords.valid(password) || !permit.used.compareAndSet(false, true)) {
            if (password != null) Arrays.fill(password, '\0');
            return CompletableFuture.completedFuture(false);
        }
        return submit(hashing, () -> valid.getAsBoolean() ? Passwords.hash(password) : null)
                .whenComplete((unused, error) -> Arrays.fill(password, '\0'))
                .thenCompose(hash -> submit(database, () -> {
                    if (hash == null || !store.replaceForgottenPassword(permit.identity, permit.before,
                            permit.context.rules(), hash, valid)) return false;
                    invalidate(permit.identity.name(), permit.identity.onlineMode(), null);
                    notifyAlert(permit.identity, permit.before.accountId(), "PASSWORD_RESET");
                    return true;
                }));
    }

    private record Verified(boolean matched, String replacement) {}
    private final ExecutorService database = pool("SecureLogin DB", 1, 100);
    private final ExecutorService hashing = pool("SecureLogin Argon2", 2, 12);
    private final ExecutorService alerts = pool("SecureLogin alerts", 1, 100);
    private final Consumer<Alert> listener;
    private final AttemptLimits limits = new AttemptLimits();
    private final AttemptLimits deviceProofLimits = new AttemptLimits();
    private final AttemptLimits recoveryLimits = new AttemptLimits();
    // Keys live only while the login connection owns its ticket. No account-wide allow list.
    private final WeakHashMap<Ticket, Boolean> tickets = new WeakHashMap<>();
    private final AccountStore store;
    private final Path directory;
    private final SecureRandom random = new SecureRandom();
    private volatile boolean closed;
    private boolean initialized; // Accessed only on the single DB worker.

    public AccountService(Path configDir, Path worldPlayerDataDir) {
        this(configDir, worldPlayerDataDir, ignored -> {});
    }

    public AccountService(Path configDir, Path worldPlayerDataDir, Consumer<Alert> listener) {
        this.listener = Objects.requireNonNull(listener);
        directory = configDir.toAbsolutePath().normalize();
        store = new AccountStore(directory, worldPlayerDataDir);
        database.execute(() -> {
            try { store.initialize(); initialized = true; }
            catch (Exception | LinkageError e) {
                System.getLogger("securelogin.accounts").log(System.Logger.Level.ERROR,
                        "Account storage initialization failed ({0})", e.getClass().getSimpleName());
            }
        });
    }

    // Delivery is best effort. Never let a busy or failing listener hold up authentication.
    private void notifyAlert(Identity id, UUID account, String event) {
        try {
            alerts.execute(() -> {
                if (closed) return;
                try { listener.accept(new Alert(id, account, event)); }
                catch (RuntimeException | LinkageError ignored) { }
            });
        } catch (RejectedExecutionException ignored) { }
    }

    private void recordDenial(Identity id, UUID account, String event) throws java.sql.SQLException {
        store.history(account, event);
        notifyAlert(id, account, event);
    }

    private static ExecutorService pool(String name, int workers, int capacity) {
        return new ThreadPoolExecutor(workers, workers, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity), task -> {
            Thread thread = new Thread(task, name);
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    private <T> CompletableFuture<T> submit(ExecutorService executor, Callable<T> job) {
        try {
            return CompletableFuture.supplyAsync(() -> {
                if (closed || (executor == database && !initialized)) throw new IllegalStateException("Accounts unavailable");
                try { return job.call(); }
                catch (Exception e) { throw new CompletionException(e); }
            }, executor);
        } catch (RejectedExecutionException full) { return CompletableFuture.failedFuture(full); }
    }

    public CompletionStage<Context> lookupContext(Identity identity) {
        return submit(database, () -> {
            var current = store.inspect(identity,store.rules);
            UUID account = current.accountId();
            if (account == null && current.prompt() != Prompt.DENIED) account = UUID.randomUUID();
            boolean offersPasswordless = current.prompt() == Prompt.LOGIN && store.offersPasswordless(account);
            return new Context(current.prompt(), account, current.epoch(), store.rules, offersPasswordless);
        });
    }

    /** Owns and clears the password on every exit. The caller binds valid and deviceProof to the same connection and challenge. */
    public CompletionStage<Ticket> prepare(Identity id, String ip, Context context, byte[] key44, char[] password,
                                           String invite, BooleanSupplier deviceProof, BooleanSupplier valid) {
        if (!Passwords.valid(password) || context == null || context.accountId() == null || context.prompt() == Prompt.DENIED
                || ip == null || ip.length() > 128 || key44 == null || key44.length != 44 || invite == null
                || invite.length() > 32 || deviceProof == null || valid == null) {
            if (password != null) Arrays.fill(password, '\0');
            return CompletableFuture.completedFuture(null);
        }
        byte[] key = key44.clone();
        var attempt = limits.reserve(id.domain() + "/" + id.key(), ip, System.nanoTime());
        if (attempt == null) {
            Arrays.fill(password, '\0');
            return CompletableFuture.completedFuture(null);
        }
        return submit(database, () -> store.inspect(id,context.rules())).thenCompose(before -> {
            boolean needsInvite = before.prompt() == Prompt.INVITE || before.prompt() == Prompt.MIGRATE;
            if (before.prompt() != context.prompt() || before.prompt() == Prompt.DENIED || before.epoch()!=context.epoch()
                    || (before.accountId() != null && !before.accountId().equals(context.accountId()))
                    || !valid.getAsBoolean() || (needsInvite ? !INVITE.matcher(invite).matches() : !invite.isEmpty()))
                return CompletableFuture.<Ticket>completedFuture(null);
            return submit(hashing, () -> {
                if (!valid.getAsBoolean() || !deviceProof.getAsBoolean()) return new Verified(false, null);
                if (before.accountId() == null) return new Verified(true, Passwords.hash(password));
                boolean matches = Passwords.matches(password, before.hash());
                String newer = matches && !before.hash().startsWith(Passwords.CURRENT) ? Passwords.hash(password) : null;
                return new Verified(matches, newer);
            }).thenCompose(proof -> {
                if (!proof.matched()) return submit(database, () -> {
                    if (before.accountId() != null && valid.getAsBoolean())
                        recordDenial(id, before.accountId(), "CREDENTIAL_DENIED");
                    return null;
                });
                return submit(database, () -> {
                    if (!valid.getAsBoolean()) return null;
                    byte[] inviteHash = needsInvite ? AccountStore.digest(invite) : null;
                    var plan = store.plan(id, before, context.accountId(), key, inviteHash,context.rules());
                    if (plan == null || !valid.getAsBoolean()) return null;
                    return track(new Ticket(id, context.accountId(), ip, plan, key, proof.replacement(), inviteHash, false), valid);
                });
            });
        }).whenComplete((ticket, error) -> {
            Arrays.fill(password, '\0');
            if (ticket != null) limits.success(attempt);
        }).minimalCompletionStage();
    }

    private Ticket track(Ticket ticket, BooleanSupplier live) {
        synchronized (tickets) {
            if (closed || !live.getAsBoolean()) return null;
            tickets.put(ticket, Boolean.TRUE);
        }
        return ticket;
    }

    public CompletionStage<Ticket> preparePasswordless(Identity id, String ip, Context context, byte[] publicKey,
            BooleanSupplier deviceProof, BooleanSupplier live) {
        if (context.prompt() != Prompt.LOGIN || !context.offersPasswordless() || publicKey == null
                || publicKey.length != 44 || !live.getAsBoolean()) return CompletableFuture.completedFuture(null);
        byte[] key = publicKey.clone();
        return submit(database, () -> {
            var before = store.inspect(id, context.rules());
            if (before.prompt() != Prompt.LOGIN || !context.accountId().equals(before.accountId())
                    || before.epoch() != context.epoch()) return null;
            var plan = store.plan(id, before, context.accountId(), key, null, context.rules());
            return plan != null && plan.decision() == Decision.TRUSTED && plan.previous().passwordless() ? plan : null;
        }).thenCompose(plan -> {
            if (plan == null) return CompletableFuture.completedFuture(null);
            var attempt = deviceProofLimits.reserve(context.accountId().toString(), ip, System.nanoTime());
            if (attempt == null) return CompletableFuture.completedFuture(null);
            return submit(hashing, () -> {
                if (!live.getAsBoolean() || !deviceProof.getAsBoolean()) return null;
                deviceProofLimits.success(attempt);
                return track(new Ticket(id, context.accountId(), ip, plan, key, null, null, true), live);
            });
        });
    }

    /** Called after user acknowledgement (NEW), recovery input (RECOVERY), or trusted-device proof (TRUSTED). */
    public CompletionStage<Boolean> finish(Ticket ticket, String recoveryCode, BooleanSupplier valid) {
        if (ticket == null || ticket.owner != this || !ticket.consumed.compareAndSet(false, true))
            return CompletableFuture.completedFuture(false);
        ticket.codes = List.of();
        if (ticket.released || valid == null || recoveryCode == null) return CompletableFuture.completedFuture(false);
        boolean recovery = ticket.decision() == Decision.RECOVERY;
        AttemptLimits.Ticket attempt = recovery ? recoveryLimits.reserve(ticket.accountId().toString(), ticket.ip, System.nanoTime()) : null;
        boolean otp = recovery && recoveryCode.matches("[0-9]{6}");
        if (recovery && (attempt == null || (!otp && !RECOVERY.matcher(recoveryCode).matches())) || !recovery && !recoveryCode.isEmpty())
            return CompletableFuture.completedFuture(false);
        return submit(database, () -> {
            BooleanSupplier usable = () -> !closed && !ticket.released && valid.getAsBoolean();
            if (!usable.getAsBoolean()) return false;
            byte[] hash = recovery ? AccountStore.digest(recoveryCode) : null;
            if (!store.finish(ticket,hash,usable,null,false,otp ? recoveryCode : null)) {
                if (recovery && ticket.invalidFactor && usable.getAsBoolean())
                    recordDenial(ticket.identity, ticket.accountId(), "SECOND_FACTOR_DENIED");
                return false;
            }
            if (!usable.getAsBoolean()) { release(ticket); return false; }
            ticket.committed = true;
            if (attempt != null) recoveryLimits.success(attempt);
            return true;
        });
    }

    public CompletionStage<Boolean> decideOnline(Ticket candidate, Ticket issuer, boolean block, BooleanSupplier valid) {
        if (candidate == null || candidate.owner != this || issuer == candidate || !locallyEligible(issuer)
                || !candidate.accountId.equals(issuer.accountId) || candidate.decision() != Decision.RECOVERY
                || !candidate.consumed.compareAndSet(false, true)) return CompletableFuture.completedFuture(false);
        return submit(database, () -> {
            BooleanSupplier live = () -> locallyEligible(issuer) && !candidate.released && valid.getAsBoolean();
            if (!live.getAsBoolean() || !store.finish(candidate, null, live, issuer, block,null)) return false;
            candidate.committed = !block;
            return !block;
        });
    }

    /** Re-read account status and device revision before final admission. */
    public CompletionStage<Boolean> eligible(Ticket ticket, BooleanSupplier valid) {
        if (ticket == null || ticket.owner != this || !ticket.committed) return CompletableFuture.completedFuture(false);
        return submit(database, () -> {
            if (ticket.released || !valid.getAsBoolean() || !store.eligible(ticket)
                    || closed || ticket.released || !valid.getAsBoolean()) return false;
            ticket.granted = true;
            return locallyEligible(ticket);
        }).whenComplete((allowed, error) -> {
            if (!Boolean.TRUE.equals(allowed)) release(ticket);
        });
    }

    public boolean locallyEligible(Ticket ticket) {
        return !closed && ticket != null && ticket.owner == this && ticket.granted && !ticket.released;
    }

    /** Only a fresh login with an already trusted key may resume the same live device grant. */
    public boolean canResumeSession(Ticket candidate, Ticket incumbent) {
        return candidate != incumbent && locallyEligible(candidate) && locallyEligible(incumbent)
                && !candidate.joined && incumbent.joined && candidate.decision() == Decision.TRUSTED
                && candidate.identity.equals(incumbent.identity) && candidate.accountId.equals(incumbent.accountId)
                && candidate.epoch() == incumbent.epoch()
                && candidate.verifiedHash().equals(incumbent.verifiedHash())
                && candidate.deviceId().equals(incumbent.deviceId())
                && candidate.authorizedRevision() == incumbent.authorizedRevision()
                && Arrays.equals(candidate.key, incumbent.key);
    }

    public void release(Ticket ticket) {
        if (ticket == null || ticket.owner != this) return;
        ticket.released = true;
        ticket.codes = List.of();
        synchronized (tickets) { tickets.remove(ticket); }
    }

    public CompletionStage<List<String>> devices(String name, boolean online) {
        return submit(database, () -> store.devices(name, online));
    }

    public CompletionStage<Boolean> revoke(String name, boolean online, UUID device) {
        return restrictDevice(name,online,device,false);
    }

    public CompletionStage<Boolean> restrictDevice(String name, boolean online, UUID device, boolean block) {
        return restrictDevice(name, online, device, block, null);
    }

    // A null ticket denotes the local console. Recheck queued player operations on the DB worker.
    private UUID operatorId(Ticket operator) throws java.sql.SQLException {
        if (operator == null) return null;
        if (!locallyEligible(operator) || !store.eligible(operator)) throw new SecurityException();
        return operator.identity.uuid();
    }

    public CompletionStage<Boolean> restrictDevice(String name, boolean online, UUID device, boolean block, Ticket operator) {
        return submit(database, () -> store.restrictDevice(name,online,device,block,operatorId(operator),
                () -> invalidate(name,online,device)));
    }

    private void invalidate(String name, boolean online, UUID device) {
        synchronized (tickets) {
            tickets.keySet().removeIf(t -> {
                if (!t.identity.name().equals(name) || t.identity.onlineMode()!=online ||
                        (device!=null && !device.equals(t.deviceId()))) return false;
                t.released=true;
                t.codes=List.of();
                return true;
            });
        }
    }

    public CompletionStage<Boolean> lock(String name, boolean online, boolean lock) {
        return lock(name, online, lock, null);
    }

    public CompletionStage<Boolean> lock(String name, boolean online, boolean lock, Ticket operator) {
        return submit(database, () -> {
            String actor = AdminStore.actor(operatorId(operator));
            try(var db=store.connect()) {
                db.setAutoCommit(false);
                boolean changed=AdminStore.lock(db,name,online?"online":"offline",lock,actor);
                if (changed) invalidate(name,online,null);
                db.commit();
                return changed;
            }
        });
    }

    public record PanelResult(AdminPanel.Page page, String notice) {}

    public CompletionStage<PanelResult> adminPanel(Ticket admin, AdminPanel.Query query, AdminPanel.Action action,
                                                   UUID device, BooleanSupplier live) {
        return submit(database, () -> {
            try (var db = store.connect()) {
                db.setAutoCommit(false);
                if (!live.getAsBoolean() || !locallyEligible(admin) || !store.eligible(db, admin)) throw new SecurityException();
                var actor = admin.identity;
                String name = query.account();
                String notice = "";
                boolean changed=false;
                switch (action) {
                    case LOCK, UNLOCK -> {
                        changed = AdminStore.lock(db,name,actor.domain(),action == AdminPanel.Action.LOCK,
                                AdminStore.actor(actor.uuid()));
                        notice = changed ? "saved" : "unchanged";
                    }
                    case REVOKE, BLOCK -> {
                        changed = AccountStore.restrictDevice(db,name,actor.onlineMode(),device,action == AdminPanel.Action.BLOCK,
                                actor.uuid());
                        notice = changed ? "saved" : "unchanged";
                    }
                    default -> { }
                }
                var page = AdminStore.panel(db,actor.domain(),query);
                if (!live.getAsBoolean()) throw new SecurityException();
                if (changed) {
                    UUID affected = action == AdminPanel.Action.BLOCK || action == AdminPanel.Action.REVOKE ? device : null;
                    invalidate(name,actor.onlineMode(),affected);
                }
                db.commit();
                return new PanelResult(page,notice);
            }
        });
    }

    public CompletionStage<Path> issueRecovery(String name,boolean online) {
        return issueRecovery(name, online, null);
    }

    public CompletionStage<Path> issueRecovery(String name, boolean online, Ticket operator) {
        return submit(database, () -> {
            if (name==null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("Invalid account name");
            String actor = AdminStore.actor(operatorId(operator));
            String token=token(16);
            Path file=PrivateHandoff.writeInto(directory.resolve("private-recovery"),token);
            try (var db=store.connect()) {
                db.setAutoCommit(false);
                AdminStore.issue(db,name,online?"online":"offline",token,store.policy,actor);
                db.commit();
            } catch(Exception e) {
                Files.deleteIfExists(file);
                try(var db=store.connect()) { AdminStore.event(db,online?"online":"offline",name,"RECOVERY_ISSUE_FAILED",actor); }
                throw e;
            }
            return file;
        });
    }

    public CompletionStage<String> report(String name,boolean online,boolean audit) {
        return submit(database, () -> {
            try(var db=store.connect()) {
                String domain=online?"online":"offline";
                return audit ? AdminStore.audit(db,name,domain) : AdminStore.info(db,name,domain);
            }
        });
    }

    public CompletionStage<AdminPanel.Audit> audit(Ticket operator, String name) {
        return submit(database, () -> {
            try (var db = store.connect()) {
                if (!locallyEligible(operator) || !store.eligible(db,operator)) throw new SecurityException();
                return new AdminPanel.Audit(name, AdminStore.entries(db,name,operator.identity.domain()));
            }
        });
    }

    public CompletionStage<Void> reload(Runnable publishApprovalSettings) {
        return reload(publishApprovalSettings, null);
    }

    public CompletionStage<Void> reload(Runnable publishApprovalSettings, Ticket operator) {
        return submit(database, () -> {
            String actor = AdminStore.actor(operatorId(operator));
            var next=ManagementPolicy.load(directory);
            var rules=store.readRules(next);
            try(var db=store.connect()) {
                db.setAutoCommit(false);
                if (rules.mode()==AccountStore.Mode.PROTECTED_OPEN && store.rules.mode()!=AccountStore.Mode.PROTECTED_OPEN) store.loadHistoricalNames(db);
                AdminStore.event(db,"server","","CONFIG_RELOADED",actor);
                db.commit();
            }
            store.policy=next;
            store.rules=rules;
            publishApprovalSettings.run();
            return null;
        });
    }

    public CompletionStage<Void> cleanExpired() {
        return submit(database, () -> {
            try(var db=store.connect()) {
                db.setAutoCommit(false);
                AdminStore.purge(db,store.policy);
                db.commit();
            }
            return null;
        });
    }

    public void joined(Ticket ticket) {
        joined(ticket, false);
    }

    /** Called at player placement. Mark the live session immediately, independent of history delivery. */
    public CompletionStage<Integer> joined(Ticket ticket, boolean takeover) {
        synchronized (tickets) {
            if (!locallyEligible(ticket) || ticket.joined) return CompletableFuture.completedFuture(0);
            ticket.joined = true;
        }
        return submit(database, () -> store.joined(ticket, takeover));
    }

    private record VerifiedChange(String newHash, byte[] rotatedKey) {}

    public CompletionStage<CenterStore.Result> manage(Ticket ticket, com.securelogin.network.Center.Request request,
            CenterStore.Pending pending, BooleanSupplier connected) {
        var action = request.action();
        BooleanSupplier live = () -> locallyEligible(ticket) && connected.getAsBoolean();
        if (!live.getAsBoolean()) return CompletableFuture.failedFuture(new SecurityException());
        boolean signOutOthers = action == com.securelogin.network.Center.Action.SIGN_OUT_OTHERS;
        boolean rotate = action == com.securelogin.network.Center.Action.ROTATE_KEY;
        boolean clearQuick = action == com.securelogin.network.Center.Action.PASSWORD_CLEAR_QUICK;
        if ((signOutOthers || rotate || clearQuick) && (!ticket.joined || !ticket.deviceId().equals(request.target())
                || request.page() != 0 || (signOutOthers && !request.value().isEmpty())))
            return CompletableFuture.failedFuture(new SecurityException());
        boolean changePassword = action.changesPassword();
        char[] current = request.password().toCharArray();
        char[] replacement = changePassword ? request.value().toCharArray() : new char[0];
        CompletableFuture<VerifiedChange> verified;
        if (action.needsPassword()) {
            var attempt = limits.reserve(ticket.identity.domain() + "/" + ticket.identity.key(), ticket.ip, System.nanoTime());
            if (attempt == null || !Passwords.valid(current) || (changePassword && !Passwords.valid(replacement))) {
                verified = CompletableFuture.failedFuture(new SecurityException());
            } else {
                String hash = ticket.verifiedHash();
                verified = submit(hashing, () -> {
                    if (!live.getAsBoolean() || !Passwords.matches(current, hash)) throw new SecurityException();
                    byte[] rotatedKey = rotate ? DeviceRotation.verify(request.nonce(), ticket.accountId(),
                            ticket.deviceId(), request.value()) : null;
                    if (rotate && (rotatedKey == null || Arrays.equals(rotatedKey, ticket.key))) throw new SecurityException();
                    limits.success(attempt);
                    return new VerifiedChange(changePassword ? Passwords.hash(replacement) : null, rotatedKey);
                });
            }
        } else verified = CompletableFuture.completedFuture(new VerifiedChange(null, null));

        return verified.whenComplete((value,error) -> {
            Arrays.fill(current, (char)0); Arrays.fill(replacement,(char)0);
        }).thenCompose(change -> submit(database, () -> new CenterStore(store).perform(ticket,request,pending,
                change.newHash(),change.rotatedKey(),live,() -> {
            boolean revoke = action == com.securelogin.network.Center.Action.REVOKE || action == com.securelogin.network.Center.Action.DELETE_DEVICE;
            boolean disable = action == com.securelogin.network.Center.Action.REQUIRE_PASSWORD;
            boolean deviceOnly = revoke || disable || rotate;
            if (signOutOthers || changePassword || deviceOnly) {
                synchronized (tickets) {
                    if (signOutOthers) ticket.epoch++;
                    tickets.keySet().removeIf(t -> {
                        if (signOutOthers && t == ticket) return false;
                        if (!t.accountId.equals(ticket.accountId) || (deviceOnly && !t.deviceId().equals(request.target()))) return false;
                        if (disable && (!t.passwordlessLogin || t.joined)) return false;
                        t.released = true;
                        t.codes = List.of();
                        return true;
                    });
                }
            }
        })));
    }

    private String token(int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        try { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
        finally { Arrays.fill(bytes, (byte) 0); }
    }

    public CompletionStage<Path> issueInviteFile(String name, boolean online) { return issueInviteFile(name, online, null); }
    public CompletionStage<Path> issueEnrollmentFile(String name, boolean online) { return issueEnrollmentFile(name, online, null); }

    public CompletionStage<Path> issueInviteFile(String name, boolean online, Ticket operator) {
        return issue(name, online, false, operator);
    }

    public CompletionStage<Path> issueEnrollmentFile(String name, boolean online, Ticket operator) {
        return issue(name, online, true, operator);
    }

    private CompletionStage<Path> issue(String name, boolean online, boolean enroll, Ticket operator) {
        return submit(database, () -> {
            if (name == null || !NAME.matcher(name).matches()) throw new IllegalArgumentException("Invalid name");
            String actor = AdminStore.actor(operatorId(operator));
            String token = token(24);
            Path file = PrivateHandoff.write(directory, token);
            try { store.invite(name, online, token, enroll, actor); }
            catch (Exception e) { Files.deleteIfExists(file); throw e; }
            return file;
        });
    }

    @Override public void close() {
        closed = true;
        synchronized (tickets) {
            tickets.keySet().forEach(t -> { t.released = true; t.codes = List.of(); });
            tickets.clear();
        }
        // Drain queued futures so their password-clearing completion handlers always run.
        hashing.shutdown();
        database.shutdown();
        alerts.shutdownNow();
    }
}
