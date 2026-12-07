package com.securelogin.server;

import com.securelogin.network.AdminPanel;
import com.securelogin.network.AdminPanel.*;
import com.securelogin.network.CenterProtocol;
import io.netty.util.AttributeKey;
import java.util.List;
import java.util.UUID;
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

    private static boolean permitted(ServerPlayer p) {
        return p.hasPermissions(4) && p.getServer() != null
                && p.getServer().getPlayerList().getPlayer(p.getUUID()) == p
                && LoginService.onlineTicket(p.connection.connection) != null;
    }

    public static int open(ServerPlayer p) {
        var connection = p.connection.connection;
        if (!permitted(p) || !SecurityCenter.claimOpen(connection)) {
            p.sendSystemMessage(Component.translatable("securelogin.admin.unavailable"));
            return 0;
        }
        var opening = new Exchange(null);
        connection.channel().attr(ACTIVE).set(opening);
        load(p, opening, HOME, Action.SEARCH, null);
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
        if (!permitted(p) || !x.live()) { fail(p,x); return; }
        var q = x.view.query();
        var page = x.view.page();
        Row row = r.index() >= 0 && r.index() < page.rows().size() ? page.rows().get(r.index()) : null;
        switch (r.action()) {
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
                if (q.directory() || (r.action() == Action.UNLOCK) != page.status().equals("LOCKED")) { fail(p,x); return; }
            }
            case REVOKE, BLOCK -> {
                if (q.directory() || row == null || row.status().equals("BLOCKED")
                        || (r.action() == Action.REVOKE && row.status().equals("REVOKED"))) { fail(p,x); return; }
            }
        }
        load(p,x,q,r.action(),row == null ? null : row.id());
    }

    private static void load(ServerPlayer p, Exchange x, Query query, Action action, UUID device) {
        var server = p.getServer();
        var c = p.connection.connection;
        var attr = c.channel().attr(ACTIVE);
        var accounts = LoginService.accounts(server);
        var ticket = LoginService.onlineTicket(c);
        if (accounts == null || ticket == null) { fail(p,x); return; }
        accounts.adminPanel(ticket,query,action,device,() -> c.isConnected() && attr.get()==x && x.live())
                .whenComplete((result,error) -> server.execute(() -> {
                    if (attr.get()!=x || !c.isConnected()) return;
                    if (error==null && result.notice().equals("saved") && !accounts.locallyEligible(ticket)) {
                        attr.set(null);
                        CenterProtocol.adminView(p,new View(UUID.randomUUID(),x.view.nonce(),HOME,
                                new Page("",0,false,List.of(),false),"session_ended"));
                        return;
                    }
                    if (error!=null || !permitted(p) || !x.live()) { fail(p,x); return; }
                    var view = new View(UUID.randomUUID(),x.view==null ? AdminPanel.OPEN : x.view.nonce(),
                            query,result.page(),result.notice());
                    attr.set(new Exchange(view));
                    CenterProtocol.adminView(p,view);
                }));
    }

    private static void fail(ServerPlayer p, Exchange x) {
        if (!p.connection.connection.channel().attr(ACTIVE).compareAndSet(x,null)) return;
        if (x.view == null) p.sendSystemMessage(Component.translatable("securelogin.admin.unavailable"));
        else CenterProtocol.adminView(p,new View(UUID.randomUUID(),x.view.nonce(),HOME,
                new Page("",0,false,List.of(),false),"unavailable"));
    }
    private AdminConsole() {}
}
