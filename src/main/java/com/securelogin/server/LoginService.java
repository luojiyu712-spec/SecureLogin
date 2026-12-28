package com.securelogin.server;

import com.mojang.authlib.GameProfile;
import com.securelogin.network.DeviceChallenge;
import com.securelogin.network.AdminPanel;
import com.securelogin.network.ApprovalProtocol;
import com.securelogin.network.ApprovalProtocol.Choice;
import com.securelogin.network.LoginProtocol;
import com.securelogin.server.account.AccountService;
import com.securelogin.transport.SecureTransport;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.ScheduledFuture;
import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.Arrays;
import java.util.List;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraftforge.event.entity.player.PlayerNegotiationEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraft.world.level.storage.LevelResource;

public final class LoginService {
    private static final AdmissionGate<Connection> GATE = new AdmissionGate<>();
    private static final AttributeKey<Session> SESSION = AttributeKey.valueOf("securelogin.account-session");
    private static volatile Runtime runtime;
    private record Runtime(MinecraftServer server, AccountService accounts, java.util.concurrent.atomic.AtomicReference<ApprovalConfig> config, OnlineRequests<Connection> requests) {}
    private static final class Session {
        final Runtime owner;
        final ApprovalConfig config;
        final AccountService.Identity identity;
        final String address;
        AccountService.Context context;
        volatile DeviceChallenge challenge;
        volatile LoginProtocol.Stage stage = LoginProtocol.Stage.CREDENTIALS;
        volatile AccountService.Ticket ticket;
        volatile AccountService.ResetPermit resetPermit;
        boolean codesSent;
        volatile boolean online;
        volatile OnlineRequests.Request<Connection> request, transfer;
        volatile Connection replacement;
        boolean sameDeviceTakeover;
        private boolean closed;

        Session(Runtime owner, AccountService.Identity identity, String address) {
            this.owner = owner;
            this.config = owner.config.get();
            this.identity = identity;
            this.address = address;
        }

        synchronized boolean attach(AccountService.Ticket value) {
            if (closed || ticket != null) return false;
            ticket = value;
            return true;
        }

        synchronized void close() {
            closed = true;
            if (ticket != null) owner.accounts.release(ticket);
            ticket = null;
        }
    }
    private static final AttributeKey<Long> START = AttributeKey.valueOf("securelogin.start");
    private static final AttributeKey<ScheduledFuture<?>> TIMER = AttributeKey.valueOf("securelogin.deadline");

    public static void started(Connection connection) {
        connection.channel().attr(START).set(System.nanoTime());
    }

    public static void start(ServerAboutToStartEvent event) {
        MinecraftServer server = event.getServer();
        if (!server.isDedicatedServer()) return;
        Path config = FMLPaths.CONFIGDIR.get().resolve("securelogin");
        var options=ApprovalConfig.load(config);
        var accounts = new AccountService(config, server.getWorldPath(LevelResource.PLAYER_DATA_DIR));
        runtime = new Runtime(server,accounts,new java.util.concurrent.atomic.AtomicReference<>(options),new OnlineRequests<>());
    }

    private static long nextCleanup;
    static String sessions(MinecraftServer server) {
        return GATE.sessions()+" | players="+String.join(", ",server.getPlayerNames());
    }

    static AdminPanel.Sessions sessions(MinecraftServer server, int requestedPage) {
        var counts = GATE.counts();
        var names = server.getPlayerNames();
        Arrays.sort(names, String.CASE_INSENSITIVE_ORDER);
        int size = AdminPanel.SESSION_PAGE_SIZE;
        int page = Math.min(requestedPage, Math.max(0,names.length - 1) / size);
        int start = page * size;
        var players = List.copyOf(Arrays.asList(names).subList(start, Math.min(start + size, names.length)));
        return new AdminPanel.Sessions(counts.pending(), counts.reservedOrOnline(), names.length, page, players);
    }

    static java.util.concurrent.CompletionStage<Void> reload(MinecraftServer server, AccountService.Ticket operator) {
        var active=runtime;
        if (active==null || active.server!=server) throw new IllegalStateException("Authentication unavailable");
        var next=ApprovalConfig.load(FMLPaths.CONFIGDIR.get().resolve("securelogin"));
        return active.accounts.reload(() -> active.config.set(next),operator);
    }

    static AccountService accounts(MinecraftServer server) {
        Runtime active = runtime;
        return active != null && active.server == server ? active.accounts : null;
    }

    private static AdmissionGate.Identity identity(GameProfile profile) {
        UUID id = profile.getId();
        if (id == null) id = UUIDUtil.createOfflinePlayerUUID(profile.getName());
        return new AdmissionGate.Identity(profile.getName(), id);
    }

    public static void negotiate(PlayerNegotiationEvent event) {
        Connection connection = event.getConnection();
        // Forge negotiates even the integrated owner's in-process connection.
        if (connection.isMemoryConnection()) return;
        Runtime active = runtime;
        if (active == null || !SecureTransport.isProtected(connection)) {
            deny(connection, "securelogin.tls_required");
            return;
        }
        GameProfile profile = event.getProfile();
        Long start = connection.channel().attr(START).get();
        if (start == null || profile == null || profile.getName() == null || !connection.isConnected()) {
            deny(connection, "securelogin.denied");
            return;
        }
        String ip = connection.getRemoteAddress() instanceof InetSocketAddress remote
                ? remote.getAddress().getHostAddress() : "local";
        long now = System.nanoTime();
        var actual = identity(profile);
        AccountService.Identity account;
        try {
            account = new AccountService.Identity(profile.getName(), actual.uuid(), active.server.usesAuthentication());
        } catch (IllegalArgumentException invalidName) {
            deny(connection, "securelogin.denied");
            return;
        }
        var barrier = GATE.open(connection, actual, ip, start, now);
        if (barrier == null) {
            deny(connection, "securelogin.busy");
            return;
        }
        event.enqueueWork(barrier);
        var channel = connection.channel();
        Session session = new Session(active, account, ip);
        channel.attr(SESSION).set(session);
        var timer = channel.eventLoop().schedule(() -> {
            if (GATE.expire(connection, System.nanoTime())) deny(connection, "securelogin.expired");
        }, AdmissionGate.LIFETIME - (now - start), TimeUnit.NANOSECONDS);
        channel.attr(TIMER).set(timer);
        channel.closeFuture().addListener(closed -> {
            releaseSession(connection);
            GATE.close(connection);
            cancelTimer(connection);
        });
        if (!current(connection, session, AdmissionGate.State.WAITING)) return;
        active.accounts.lookupContext(account).whenComplete((context, error) -> active.server.execute(() -> {
            if (!current(connection, session, AdmissionGate.State.WAITING)) return;
            if (error != null || context == null || context.prompt() == AccountService.Prompt.DENIED) {
                deny(connection, error == null ? "securelogin.auth_failed" : "securelogin.unavailable");
                return;
            }
            try {
                var mode = switch (context.prompt()) {
                    case LOGIN -> DeviceChallenge.Mode.LOGIN;
                    case REGISTER -> DeviceChallenge.Mode.REGISTER;
                    case INVITE -> DeviceChallenge.Mode.INVITE;
                    case MIGRATE -> DeviceChallenge.Mode.MIGRATE;
                    case DENIED -> throw new IllegalStateException("Unavailable account");
                };
                long remaining = AdmissionGate.LIFETIME - (System.nanoTime() - start);
                session.context = context;
                if (context.offersPasswordless()) session.stage = LoginProtocol.Stage.CHECK_DEVICE;
                session.challenge = DeviceChallenge.create(SecureTransport.serverFingerprint(connection),
                        context.accountId(), mode, System.currentTimeMillis() + TimeUnit.NANOSECONDS.toMillis(remaining));
            } catch (RuntimeException failedIdentity) {
                deny(connection, "securelogin.unavailable");
            }
        }));
    }

    private static boolean current(Connection connection, Session session, AdmissionGate.State state) {
        return runtime == session.owner && connection.isConnected() && connection.channel().attr(SESSION).get() == session
                && SecureTransport.isProtected(connection) && GATE.active(connection, state, System.nanoTime())
                && (session.challenge == null || System.currentTimeMillis() < session.challenge.expiresAtMillis());
    }

    public static boolean tick(Connection connection) {
        long now = System.nanoTime();
        if (GATE.expire(connection, now)) {
            deny(connection, "securelogin.expired");
            return false;
        }
        Session session = connection.channel().attr(SESSION).get();
        if (session != null && session.challenge != null) {
            if (System.currentTimeMillis() >= session.challenge.expiresAtMillis()) {
                deny(connection, "securelogin.expired");
                return false;
            }
            AdmissionGate.Query query = GATE.poll(connection, now);
            if (query != null) {
                List<String> codes = List.of();
                if (session.stage == LoginProtocol.Stage.SAVE_CODES && !session.codesSent) {
                    var ticket = session.ticket;
                    if (ticket == null) { deny(connection, "securelogin.denied"); return false; }
                    codes = ticket.recoveryCodes();
                    session.codesSent = true;
                }
                LoginProtocol.send(connection, query, session.challenge, session.stage, codes);
            }
        }
        return GATE.waiting(connection);
    }

    public static void reply(Connection connection, AdmissionGate.Query query, LoginProtocol.Reply response) {
        char[] password = response.password();
        boolean handedOff = false;
        try {
            var session = connection.channel().attr(SESSION).get();
            boolean wait = response.action() == LoginProtocol.Action.WAIT;
            if (session == null || session.challenge == null || !current(connection, session, AdmissionGate.State.WAITING)
                    || (!wait && !session.challenge.connectionId().equals(response.connectionId()))) {
                deny(connection, "securelogin.denied");
                return;
            }
            var pending=session.request;
            boolean decided=wait && pending!=null && (pending.choice!=null || !pending.valid(System.nanoTime()));
            var result = GATE.reply(connection, query, !wait || decided, System.nanoTime());
            if (result == AdmissionGate.Response.WAIT) return;
            if (result != AdmissionGate.Response.VERIFY) {
                deny(connection, "securelogin.denied");
                return;
            }
            if (decided) {
                session.owner.server.execute(() -> resolve(connection,session,pending));
            } else if (session.stage == LoginProtocol.Stage.CHECK_DEVICE && response.action() == LoginProtocol.Action.REQUEST) {
                requireCredentials(connection, session);
            } else if (session.stage == LoginProtocol.Stage.CHECK_DEVICE && response.action() == LoginProtocol.Action.DEVICE_PROOF) {
                byte[] key = response.publicKey();
                byte[] signature = response.signature();
                session.owner.accounts.preparePasswordless(session.identity, session.address, session.context, key,
                        () -> session.challenge.verify(key, signature), () -> current(connection, session, AdmissionGate.State.VERIFYING))
                        .whenComplete((ticket, error) -> session.owner.server.execute(() -> {
                            if (ticket == null && error == null) requireCredentials(connection, session);
                            else afterProof(connection, session, ticket, error);
                        }));
            } else if (session.stage == LoginProtocol.Stage.CREDENTIALS && session.context.prompt() == AccountService.Prompt.LOGIN
                    && (response.action() == LoginProtocol.Action.RESET_CODE || response.action() == LoginProtocol.Action.RESET_TOTP)) {
                var verified = session.owner.accounts.verifyResetFactor(session.identity, session.address, session.context,
                        response.code(), () -> current(connection, session, AdmissionGate.State.VERIFYING));
                verified.whenComplete((permit, error) -> session.owner.server.execute(() -> {
                    if (!current(connection, session, AdmissionGate.State.VERIFYING)) return;
                    if (error != null || permit == null) { deny(connection, "securelogin.reset_failed"); return; }
                    session.resetPermit = permit;
                    session.stage = LoginProtocol.Stage.RESET_PASSWORD;
                    if (!GATE.nextStep(connection, System.nanoTime())) deny(connection, "securelogin.expired");
                }));
            } else if (session.stage == LoginProtocol.Stage.RESET_PASSWORD && response.action() == LoginProtocol.Action.SET_PASSWORD) {
                var updated = session.owner.accounts.resetPassword(session.resetPermit, password,
                        () -> current(connection, session, AdmissionGate.State.VERIFYING));
                handedOff = true;
                session.resetPermit = null;
                updated.whenComplete((saved, error) -> session.owner.server.execute(() -> {
                    if (connection.isConnected()) deny(connection, error == null && Boolean.TRUE.equals(saved)
                            ? "securelogin.reset_done" : "securelogin.reset_failed");
                }));
            } else if (session.stage == LoginProtocol.Stage.CREDENTIALS && response.action() == LoginProtocol.Action.SUBMIT) {
                byte[] key = response.publicKey();
                byte[] signature = response.signature();
                var work = session.owner.accounts.prepare(session.identity, session.address, session.context, key,
                        password, response.invite(), () -> session.challenge.verify(key, signature),
                        () -> current(connection, session, AdmissionGate.State.VERIFYING));
                handedOff = true;
                work.whenComplete((ticket, error) -> session.owner.server.execute(() -> afterProof(connection, session, ticket, error)));
            } else if (session.stage == LoginProtocol.Stage.SAVE_CODES && response.action() == LoginProtocol.Action.CONFIRM_SAVED) {
                finish(connection, session, "");
            } else if ((session.stage == LoginProtocol.Stage.RECOVERY || session.stage == LoginProtocol.Stage.RECOVERY_ONLINE)
                    && (response.action() == LoginProtocol.Action.RECOVER || response.action() == LoginProtocol.Action.TOTP)) {
                session.owner.server.execute(() -> {
                    if (!current(connection,session,AdmissionGate.State.VERIFYING)) return;
                    var request = session.request;
                    if (request != null && request.choice != null) { resolve(connection,session,request); return; }
                    if (request != null && session.owner.requests.cancel(request)) closeOffer(request);
                    session.request = null;
                    finish(connection, session, response.code());
                });
            } else {
                deny(connection, "securelogin.denied");
            }
        } catch (RuntimeException failure) {
            deny(connection, "securelogin.unavailable");
        } finally {
            if (!handedOff && password != null) Arrays.fill(password, '\0');
        }
    }

    private static void requireCredentials(Connection connection, Session session) {
        if (!current(connection, session, AdmissionGate.State.VERIFYING)) return;
        session.stage = LoginProtocol.Stage.CREDENTIALS;
        if (!GATE.nextStep(connection, System.nanoTime())) deny(connection, "securelogin.expired");
    }

    private static void afterProof(Connection connection, Session session, AccountService.Ticket ticket, Throwable error) {
        if (!current(connection, session, AdmissionGate.State.VERIFYING)) {
            if (ticket != null) session.owner.accounts.release(ticket);
            return;
        }
        if (error != null || ticket == null) {
            deny(connection, error != null ? "securelogin.unavailable" : "securelogin.auth_failed");
            return;
        }
        if (!session.attach(ticket)) {
            session.owner.accounts.release(ticket);
            deny(connection, "securelogin.denied");
            return;
        }
        if (ticket.decision() == AccountService.Decision.TRUSTED) {
            finish(connection, session, "");
            return;
        }
        session.stage = ticket.decision() == AccountService.Decision.NEW
                ? LoginProtocol.Stage.SAVE_CODES : LoginProtocol.Stage.RECOVERY;
        if (session.stage == LoginProtocol.Stage.RECOVERY && session.config.enabled()
                && openOffer(connection, session, false)) session.stage = LoginProtocol.Stage.RECOVERY_ONLINE;
        if (!GATE.nextStep(connection, System.nanoTime())) deny(connection, "securelogin.expired");
    }

    private static void finish(Connection connection, Session session, String recoveryCode) {
        var ticket = session.ticket;
        if (ticket == null) { deny(connection, "securelogin.denied"); return; }
        java.util.function.BooleanSupplier valid = () -> current(connection, session, AdmissionGate.State.VERIFYING);
        complete(connection,session,session.owner.accounts.finish(ticket,recoveryCode,valid));
    }

    private static void complete(Connection connection,Session session,java.util.concurrent.CompletionStage<Boolean> work) {
        var ticket=session.ticket;
        java.util.function.BooleanSupplier valid=() -> current(connection,session,AdmissionGate.State.VERIFYING);
        work.thenCompose(done -> Boolean.TRUE.equals(done) ? session.owner.accounts.eligible(ticket, valid)
                        : java.util.concurrent.CompletableFuture.completedFuture(false))
                .whenComplete((eligible, error) -> session.owner.server.execute(() -> {
                    if (!valid.getAsBoolean()) return;
                    if (error != null || !Boolean.TRUE.equals(eligible)
                            || !session.owner.accounts.locallyEligible(ticket)) {
                        deny(connection, error != null ? "securelogin.unavailable" : "securelogin.auth_failed");
                    } else afterAuthentication(connection,session);
                }));
    }

    private static void afterAuthentication(Connection c, Session s) {
        var player = s.owner.server.getPlayerList().getPlayer(s.identity.uuid());
        if (player != null) {
            var old = player.connection.connection;
            if (s.config.allowSameDeviceTakeover() && s.owner.accounts.canResumeSession(s.ticket, onlineTicket(old))) {
                // Pin this particular session. No disconnect until vanilla accepts the new login.
                s.replacement = old;
                s.sameDeviceTakeover = true;
            } else if (s.config.policy() == ApprovalConfig.Policy.REQUIRE_ONLINE_APPROVAL) {
                if (!openOffer(c,s,true)) { deny(c,"securelogin.approval_unavailable"); return; }
                s.stage=LoginProtocol.Stage.WAIT_REPLACE;
                if (!GATE.nextStep(c,System.nanoTime())) deny(c,"securelogin.expired");
                return;
            } else if (s.config.policy() == ApprovalConfig.Policy.ALLOW_AUTHENTICATED_REPLACE) {
                s.replacement = old;
            }
        }
        if (!GATE.verified(c,System.nanoTime())) deny(c,"securelogin.expired");
    }

    private static boolean openOffer(Connection c, Session s, boolean replacement) {
        if (!current(c,s,AdmissionGate.State.VERIFYING)) return false;
        var p=s.owner.server.getPlayerList().getPlayer(s.identity.uuid());
        if (p==null || (!replacement && !s.config.enabled())) return false;
        var old=p.connection.connection;
        var owner=old.channel().attr(SESSION).get();
        var t=s.ticket;
        var issuer=owner==null ? null : owner.ticket;
        if (issuer==null || t==null || !issuer.accountId().equals(t.accountId()) || !owner.online || !s.owner.accounts.locallyEligible(issuer)) return false;
        var r=s.owner.requests.open(c,old,t.accountId(),s.address,replacement,System.nanoTime(),
                s.config.timeout(),s.config.cooldown(),() -> runtime==s.owner && c.isConnected() && c.channel().attr(SESSION).get()==s
                && old.isConnected() && old.channel().attr(SESSION).get()==owner && owner.online && s.owner.accounts.locallyEligible(issuer));
        if (r==null) return false;
        s.request=r;
        long now=System.currentTimeMillis();
        ApprovalProtocol.notify(p,new ApprovalProtocol.Notice(r.id,replacement,s.identity.name(),"Device",t.fingerprint(),
                s.challenge.pairing(replacement),now,Math.min(s.challenge.expiresAtMillis(),now+s.config.timeout()*1000L)));
        return true;
    }

    public static boolean pending(net.minecraft.server.level.ServerPlayer p, UUID id) {
        var active = runtime;
        return active != null && active.server.getPlayerList().getPlayer(p.getUUID()) == p
                && active.requests.pending(p.connection.connection, id, System.nanoTime());
    }

    public static boolean decide(net.minecraft.server.level.ServerPlayer p, ApprovalProtocol.Answer answer) {
        var active=runtime;
        return active!=null && active.server.getPlayerList().getPlayer(p.getUUID())==p
                && active.requests.answer(p.connection.connection,answer.id(),answer.choice(),System.nanoTime());
    }

    public static void serverTick(net.minecraftforge.event.TickEvent.ServerTickEvent event) {
        var active=runtime;
        if (active==null || event.phase!=net.minecraftforge.event.TickEvent.Phase.END) return;
        long now=System.nanoTime();
        if (nextCleanup==0 || now-nextCleanup>=0) {
            nextCleanup=now+TimeUnit.HOURS.toNanos(1);
            active.accounts.cleanExpired().whenComplete((unused,error) -> {
                if(error!=null) System.getLogger("securelogin.accounts").log(System.Logger.Level.WARNING,"Scheduled retention cleanup failed");
            });
        }
        active.requests.sweep(now,LoginService::closeOffer);
    }

    private static void closeOffer(OnlineRequests.Request<Connection> r) {
        if (r.owner.isConnected() && r.owner.getPacketListener() instanceof net.minecraft.server.network.ServerGamePacketListenerImpl listener)
            ApprovalProtocol.notify(listener.player,new ApprovalProtocol.Closed(r.id));
    }

    private static void resolve(Connection c,Session s,OnlineRequests.Request<Connection> r) {
        if (!current(c,s,AdmissionGate.State.VERIFYING)) return;
        s.request=null;
        if (!r.replacement && r.choice == null) {
            s.stage = LoginProtocol.Stage.RECOVERY;
            if (!GATE.nextStep(c,System.nanoTime())) deny(c,"securelogin.expired");
            return;
        }
        if (!r.valid(System.nanoTime()) || r.choice==null || r.choice==Choice.DENY) {
            deny(c,"securelogin.approval_denied"); return;
        }
        var issuer=r.owner.channel().attr(SESSION).get();
        if (issuer==null) { deny(c,"securelogin.denied"); return; }
        if (r.replacement) {
            if (!trusted(c) || r.choice!=Choice.ALLOW) { deny(c,"securelogin.denied"); return; }
            s.replacement=r.owner;
            s.transfer=r;
            if (!GATE.verified(c,System.nanoTime())) deny(c,"securelogin.expired");
        } else {
            complete(c,s,s.owner.accounts.decideOnline(s.ticket,issuer.ticket,r.choice==Choice.BLOCK,
                    () -> current(c,s,AdmissionGate.State.VERIFYING) && r.valid(System.nanoTime())));
        }
    }

    static AccountService.Ticket onlineTicket(Connection c) {
        var s = c.channel().attr(SESSION).get();
        return s != null && runtime == s.owner && s.online && c.isConnected() && SecureTransport.isProtected(c)
                && s.owner.accounts.locallyEligible(s.ticket) ? s.ticket : null;
    }

    private static boolean trusted(Connection connection) {
        Session session = connection.channel().attr(SESSION).get();
        Long start = connection.channel().attr(START).get();
        if (session == null || runtime != session.owner || session.challenge == null
                || start == null || System.nanoTime() - start >= AdmissionGate.LIFETIME
                || System.currentTimeMillis() >= session.challenge.expiresAtMillis()) return false;
        var ticket = session.ticket;
        return ticket != null && session.owner.accounts.locallyEligible(ticket);
    }

    /** Like PlayerList.canPlayerLogin, returns null when the connection can proceed. */
    public static Component admissionFailure(MinecraftServer server, Connection connection, GameProfile profile) {
        if (!server.isSameThread() || !connection.isConnected() || !SecureTransport.isProtected(connection) || !trusted(connection)
                || profile == null || profile.getName() == null) return Component.translatable("securelogin.denied");
        var actual = identity(profile);
        var players = server.getPlayerList();
        boolean occupied = players.getPlayer(actual.uuid()) != null || players.getPlayerByName(actual.name()) != null;
        var s=connection.channel().attr(SESSION).get();
        if (s==null) return Component.translatable("securelogin.denied");
        var old=players.getPlayer(actual.uuid());
        if (s.replacement!=null && (old==null || old!=players.getPlayerByName(actual.name())
                || old.connection.connection!=s.replacement || !s.replacement.isConnected()
                || (s.sameDeviceTakeover && !s.owner.accounts.canResumeSession(s.ticket, onlineTicket(s.replacement)))
                || (s.transfer!=null && !s.transfer.valid(System.nanoTime())))) return Component.translatable("securelogin.denied");
        boolean alreadyOnline = occupied && s.replacement == null;
        if (!GATE.admit(connection, actual, alreadyOnline, System.nanoTime(), s.replacement))
            return Component.translatable(alreadyOnline ? "securelogin.already_online" : "securelogin.denied");
        cancelTimer(connection);
        return null;
    }

    /** Called only after vanilla has accepted this profile and sent the old player a disconnect. */
    public static void finishTakeover(Connection connection) {
        var session = connection.channel().attr(SESSION).get();
        if (session != null && session.sameDeviceTakeover && session.replacement != null) {
            SecureTransport.closeReplacedChannel(session.replacement.channel());
        }
    }

    private static void cancelTimer(Connection connection) {
        var timer = connection.channel().attr(TIMER).getAndSet(null);
        if (timer != null) timer.cancel(false);
    }

    public static boolean reservedFor(Connection connection, GameProfile profile) {
        return connection.isConnected() && trusted(connection) && GATE.reservedFor(connection, identity(profile));
    }

    public static void placed(Connection connection) {
        GATE.placed(connection);
        var s=connection.channel().attr(SESSION).get();
        if (s != null) {
            s.online = true;
            s.request = null;
            s.transfer = null;
            s.replacement = null;
            s.sameDeviceTakeover = false;
            s.owner.accounts.joined(s.ticket);
        }
    }

    public static void stop() {
        Runtime old = runtime;
        runtime = null;
        GATE.clear();
        if (old != null) old.accounts.close();
    }

    private static void releaseSession(Connection connection) {
        Session session = connection.channel().attr(SESSION).getAndSet(null);
        if (session != null) session.close();
    }

    private static void deny(Connection connection, String reason) {
        releaseSession(connection);
        GATE.close(connection);
        if (connection.isConnected() && connection.getPacketListener() instanceof ServerLoginPacketListenerImpl login) {
            login.disconnect(Component.translatable(reason));
        }
    }

    private LoginService() {}
}
