package com.securelogin.server;

import com.securelogin.network.Center.*;
import com.securelogin.network.CenterProtocol;
import com.securelogin.server.account.CenterStore.Pending;
import io.netty.util.AttributeKey;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

public final class SecurityCenter {
    private static final AttributeKey<Exchange> ACTIVE = AttributeKey.valueOf("securelogin.security-center");
    private static final AttributeKey<Long> OPENED = AttributeKey.valueOf("securelogin.center-opened");

    private static final class Exchange {
        final UUID nonce;
        final Pending pending;
        final AtomicBoolean used = new AtomicBoolean();
        final long expires = System.nanoTime()+TimeUnit.MINUTES.toNanos(2);
        Exchange(UUID nonce, Pending pending) { this.nonce=nonce; this.pending=pending; }
        boolean live() { return System.nanoTime()-expires<0; }
    }
    static void open(ServerPlayer p, Action page) {
        if (claimOpen(p.connection.connection)) openClaimed(p,page);
    }
    public static boolean claimOpen(Connection c) {
        long now=System.nanoTime();
        var attr=c.channel().attr(OPENED);
        Long last=attr.get();
        return (last==null || now-last>=TimeUnit.SECONDS.toNanos(1)) && attr.compareAndSet(last,now);
    }
    public static void openClaimed(ServerPlayer p,Action page) {
        var c=p.connection.connection;
        if (LoginService.onlineTicket(c)==null) return;
        var initial=new Exchange(UUID.randomUUID(),null);
        initial.used.set(true);
        c.channel().attr(ACTIVE).set(initial);
        answer(p,new Request(initial.nonce,page,0,new UUID(0,0),"",""));
    }
    public static boolean claim(Connection c,UUID id) {
        var x=c.channel().attr(ACTIVE).get();
        return x!=null && x.nonce.equals(id) && x.live() && x.used.compareAndSet(false,true);
    }
    public static void answer(ServerPlayer p,Request r) {
        var c=p.connection.connection;
        var attr=c.channel().attr(ACTIVE);
        var x=attr.get();
        var ticket=LoginService.onlineTicket(c);
        var server=p.getServer();
        if (server==null || ticket==null || x==null || !x.used.get() || !x.nonce.equals(r.nonce()) || !x.live()
                || server.getPlayerList().getPlayer(p.getUUID())!=p) return;
        var accounts=LoginService.accounts(server);
        if (accounts==null) return;
        accounts.manage(ticket,r,x.pending,() -> c.isConnected() && attr.get()==x && x.live()).whenComplete((result,error) ->
            server.execute(() -> {
                if (error == null && r.action() == Action.SIGN_OUT_OTHERS)
                    LoginService.signOutOthers(server, accounts, c, ticket, p.getGameProfile());
                // A committed password change must close only the submitting connection, including after a respawn.
                if (error == null && r.action().changesPassword()) {
                    attr.compareAndSet(x, null);
                    if (c.isConnected() && c.getPacketListener() instanceof ServerGamePacketListenerImpl play)
                        play.disconnect(Component.translatable(r.action() == Action.PASSWORD_CLEAR_QUICK
                                ? "securelogin.center.password_cleared" : "securelogin.center.reconnect"));
                    return;
                }
                // The commit invalidated this ticket. Finish on the original connection even if
                // the player closed the screen while the password was being checked.
                if (r.action() == Action.ROTATE_KEY) {
                    attr.compareAndSet(x, null);
                    // Respawning replaces ServerPlayer, not its PLAY connection. Never redirect the
                    // receipt (or delayed disconnect) to a different login for the same player.
                    if (!c.isConnected() || !(c.getPacketListener() instanceof ServerGamePacketListenerImpl play)) return;
                    if (error != null) {
                        if (!accounts.locallyEligible(ticket)) {
                            play.disconnect(Component.translatable("securelogin.center.reconnect"));
                            return;
                        }
                        CenterProtocol.send(play.player, new View(UUID.randomUUID(), Action.ROTATE_KEY,
                                p.getGameProfile().getName(), ticket.deviceId(), false, 0, false,
                                java.util.List.of(r.nonce().toString()), "denied"));
                        return;
                    }
                    // Allow the client time to persist the receipt. A dropped receipt is recovered
                    // at the next login using the already durable candidate.
                    c.channel().eventLoop().schedule(() -> server.execute(() -> {
                        if (c.isConnected() && c.getPacketListener() instanceof ServerGamePacketListenerImpl live)
                            live.disconnect(Component.translatable("securelogin.center.key_rotated"));
                    }), 2, TimeUnit.SECONDS);
                    CenterProtocol.send(play.player, result.view());
                    return;
                }
                if (!c.isConnected() || attr.get()!=x || server.getPlayerList().getPlayer(p.getUUID())!=p) return;
                if (error!=null || !x.live()) {
                    attr.compareAndSet(x,null);
                    p.displayClientMessage(Component.translatable("securelogin.center.denied"),false);
                    CenterProtocol.send(p,new View(UUID.randomUUID(),Action.HOME,p.getGameProfile().getName(),ticket.deviceId(),
                            false,0,false,java.util.List.of(),"denied"));
                    return;
                }
                if (!accounts.locallyEligible(ticket)) {
                    p.connection.disconnect(Component.translatable("securelogin.center.reconnect"));
                    return;
                }
                var next=new Exchange(result.view().nonce(),result.pending());
                attr.set(next);
                // Expiry also drops an abandoned enrollment seed on an idle PLAY connection.
                if (next.pending!=null) c.channel().eventLoop().schedule(() -> attr.compareAndSet(next,null),2,TimeUnit.MINUTES);
                CenterProtocol.send(p,result.view());
            }));
    }
    private SecurityCenter() {}
}
