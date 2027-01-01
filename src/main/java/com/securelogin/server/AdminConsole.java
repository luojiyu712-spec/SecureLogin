package com.securelogin.server;

import com.securelogin.network.AdminPanel;
import com.securelogin.network.AdminPanel.*;
import com.securelogin.network.CenterProtocol;
import com.securelogin.server.account.AccountService;
import io.netty.util.AttributeKey;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

public final class AdminConsole {
    private static final Query HOME = new Query("", 0, "", 0);
    private static final AttributeKey<Exchange> ACTIVE = AttributeKey.valueOf("securelogin.admin-panel");
    private static final class Exchange {
        final View view;
        final AtomicBoolean claimed = new AtomicBoolean();
        final long expires = System.nanoTime() + TimeUnit.MINUTES.toNanos(2);
        Exchange(View view) { this.view = view; }
        boolean live() { return System.nanoTime() - expires < 0; }
    }

    static AccountService.Ticket operatorTicket(ServerPlayer p) {
        if (!p.hasPermissions(4) || p.getServer() == null
                || p.getServer().getPlayerList().getPlayer(p.getUUID()) != p) return null;
        return LoginService.onlineTicket(p.connection.connection);
    }

    public static int open(ServerPlayer p) {
        var connection = p.connection.connection;
        if (operatorTicket(p) == null || !SecurityCenter.claimOpen(connection)) {
            p.sendSystemMessage(Component.translatable("securelogin.admin.unavailable"));
            return 0;
        }
        var opening = new Exchange(null);
        connection.channel().attr(ACTIVE).set(opening);
        load(p, opening, HOME, Action.SEARCH, null, false);
        return 1;
    }

    public static boolean claim(Connection c, UUID nonce) {
        var x = c.channel().attr(ACTIVE).get();
        return x != null && x.view != null && x.live() && x.view.nonce().equals(nonce) && x.claimed.compareAndSet(false,true);
    }

    public static void answer(ServerPlayer p, Request r) {
        var attr = p.connection.connection.channel().attr(ACTIVE);
        var x = attr.get();
        if (x == null || x.view == null || !x.claimed.get() || !r.nonce().equals(x.view.nonce())) return;
        var ticket = operatorTicket(p);
        if (ticket == null || !x.live()) { fail(p,x); return; }
        var q = x.view.query();
        var page = x.view.page();
        Row row = r.index() >= 0 && r.index() < page.rows().size() ? page.rows().get(r.index()) : null;
        switch (r.action()) {
            case AUDIT, SESSIONS, INVITE, ENROLL, RECOVERY, RELOAD -> {
                runTool(p, ticket, x, r);
                return;
            }
            case SEARCH -> {
                if (!q.directory() || !r.filter().matches("[a-zA-Z0-9_]{0,16}")) { fail(p,x); return; }
                q = new Query(r.filter(), 0, "", 0);
            }
            case SELECT -> {
                if (!q.directory() || row == null) { fail(p,x); return; }
                q = new Query(q.filter(), q.accountsPage(), row.name(), 0);
            }
            case BACK -> q = new Query(q.filter(), q.accountsPage(), "", 0);
            case PREV, NEXT -> {
                boolean forward = r.action() == Action.NEXT;
                if (forward ? !page.more() : q.page() == 0) { fail(p,x); return; }
                int next = q.page() + (forward ? 1 : -1);
                q = q.directory() ? new Query(q.filter(),next,"",0) : new Query(q.filter(),q.accountsPage(),q.account(),next);
            }
            case LOCK, UNLOCK -> {
                if (q.directory() || (r.action() == Action.UNLOCK) != page.profile().status().equals("LOCKED")) { fail(p,x); return; }
            }
            case REVOKE, BLOCK -> {
                if (q.directory() || row == null || row.status().equals("BLOCKED")
                        || (!r.filter().isEmpty() && !r.kickAfterBlock())
                        || (r.action() == Action.REVOKE && row.status().equals("REVOKED"))) { fail(p,x); return; }
            }
        }
        load(p,x,q,r.action(),row == null ? null : row.id(),r.kickAfterBlock());
    }

    private static void runTool(ServerPlayer player, AccountService.Ticket ticket, Exchange exchange, Request request) {
        var server = player.getServer();
        var accounts = LoginService.accounts(server);
        var view = exchange.view;
        var query = view.query();
        var profile = view.page().profile();
        var action = request.action();
        // Only invitations and exact-name audit lookups can target an unregistered name.
        String name = query.directory() ? request.filter() : query.account();
        boolean valid = switch (action) {
            case INVITE -> query.directory() && name.matches("[A-Za-z0-9_]{1,16}");
            case AUDIT -> name.matches("[A-Za-z0-9_]{1,16}");
            case SESSIONS -> query.directory() && request.index() >= 0;
            case RELOAD -> query.directory();
            case ENROLL -> profile != null && profile.status().equals("PENDING_DEVICE_ENROLLMENT");
            case RECOVERY -> profile != null && profile.status().equals("ACTIVE");
            default -> false;
        };
        if (!valid || accounts == null) { fail(player,exchange); return; }

        CompletionStage<? extends Report> work;
        boolean online = server.usesAuthentication();
        try {
            work = switch (action) {
                case SESSIONS -> CompletableFuture.completedFuture(LoginService.sessions(server,request.index()));
                case AUDIT -> accounts.audit(ticket,name);
                case INVITE -> accounts.issueInviteFile(name,online,ticket).thenApply(file -> handoff(name,file));
                case ENROLL -> accounts.issueEnrollmentFile(name,online,ticket).thenApply(file -> handoff(name,file));
                case RECOVERY -> accounts.issueRecovery(name,online,ticket).thenApply(file -> handoff(name,file));
                case RELOAD -> LoginService.reload(server,ticket).thenApply(ignored -> null);
                default -> throw new IllegalArgumentException("Unknown admin action");
            };
        } catch (RuntimeException invalidSettings) {
            work = CompletableFuture.failedFuture(invalidSettings);
        }
        var connection = player.connection.connection;
        work.whenComplete((report,error) -> server.execute(() -> {
            if (!connection.isConnected() || connection.channel().attr(ACTIVE).get() != exchange) return;
            if (!exchange.live() || operatorTicket(player) != ticket) { fail(player,exchange); return; }
            String notice = error != null ? "failed" : action == Action.RELOAD ? "reloaded" : "";
            reply(player,exchange,query,view.page(),notice,report);
        }));
    }

    private static Handoff handoff(String name, Path file) {
        // Return only the relative location. The credential stays on the server.
        return new Handoff(name,"config/securelogin/" + file.getParent().getFileName() + "/" + file.getFileName());
    }

    private static void reply(ServerPlayer player, Exchange exchange, Query query, Page page, String notice, Report report) {
        UUID replyTo = exchange.view == null ? AdminPanel.OPEN : exchange.view.nonce();
        var view = new View(UUID.randomUUID(),replyTo,query,page,notice,report);
        player.connection.connection.channel().attr(ACTIVE).set(new Exchange(view));
        CenterProtocol.adminView(player,view);
    }

    private static void load(ServerPlayer p, Exchange x, Query query, Action action, UUID device, boolean kick) {
        var server = p.getServer();
        var c = p.connection.connection;
        var attr = c.channel().attr(ACTIVE);
        var accounts = LoginService.accounts(server);
        var ticket = LoginService.onlineTicket(c);
        if (accounts == null || ticket == null) { fail(p,x); return; }
        accounts.adminPanel(ticket,query,action,device,() -> c.isConnected() && attr.get()==x && x.live())
                .whenComplete((result,error) -> server.execute(() -> {
                    // A committed block is independent of the operator keeping the panel open.
                    boolean saved = error == null && result.notice().equals("saved");
                    String notice = error == null ? result.notice() : "";
                    if (saved && kick && action == Action.BLOCK) {
                        notice = LoginService.kickBlockedDevice(server,query.account(),device)
                                ? "blocked_kicked" : "blocked_offline";
                    }
                    if (attr.get()!=x || !c.isConnected()) return;
                    if (saved && !accounts.locallyEligible(ticket)) {
                        attr.set(null);
                        CenterProtocol.adminView(p,new View(UUID.randomUUID(),x.view.nonce(),HOME,
                                Page.EMPTY,"session_ended",null));
                        return;
                    }
                    if (error!=null || operatorTicket(p) != ticket || !x.live()) { fail(p,x); return; }
                    reply(p,x,query,result.page(),notice,null);
                }));
    }

    private static void fail(ServerPlayer p, Exchange x) {
        if (!p.connection.connection.channel().attr(ACTIVE).compareAndSet(x,null)) return;
        if (x.view == null) p.sendSystemMessage(Component.translatable("securelogin.admin.unavailable"));
        else CenterProtocol.adminView(p,new View(UUID.randomUUID(),x.view.nonce(),HOME,
                Page.EMPTY,"unavailable",null));
    }
    private AdminConsole() {}
}
