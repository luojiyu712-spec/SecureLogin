package com.securelogin.server;

import com.securelogin.network.ApprovalProtocol.Choice;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.concurrent.TimeUnit;

/** Mutated on the dedicated server thread. Each request retains both original connections. */
final class OnlineRequests<C> {
    static final class Request<C> {
        final UUID id = UUID.randomUUID();
        final C candidate, owner;
        final boolean replacement;
        final long deadline;
        final BooleanSupplier live;
        volatile Choice choice;
        Request(C candidate,C owner,boolean replacement,long deadline,BooleanSupplier live) {
            this.candidate=candidate; this.owner=owner; this.replacement=replacement; this.deadline=deadline; this.live=live;
        }
        boolean valid(long now) { return now-deadline<0 && live.getAsBoolean(); }
    }
    private final Map<UUID,Request<C>> pending = new HashMap<>();
    private final Map<String,Long> cooldown = new HashMap<>();
    Request<C> open(C candidate,C owner,UUID account,String ip,boolean replacement,long now,int seconds,int interval,BooleanSupplier live) {
        cooldown.values().removeIf(end -> now-end >= 0);
        String byAccount=account+"/"+replacement, byIp=ip+"/"+replacement;
        if (owner==candidate || !live.getAsBoolean() || pending.size()>=100 || cooldown.size()>=4096
                || cooldown.containsKey(byAccount) || cooldown.containsKey(byIp)
                || pending.values().stream().anyMatch(p -> p.choice == null && (p.owner == owner || p.candidate == candidate))) return null;
        var r = new Request<>(candidate,owner,replacement,now+TimeUnit.SECONDS.toNanos(seconds),live);
        pending.put(r.id,r);
        long until=now+TimeUnit.SECONDS.toNanos(interval);
        cooldown.put(byAccount,until); cooldown.put(byIp,until);
        return r;
    }
    boolean pending(C owner, UUID id, long now) {
        var r = pending.get(id);
        return r != null && r.owner == owner && r.choice == null && r.valid(now);
    }
    boolean cancel(Request<C> r) { return pending.remove(r.id, r); }

    boolean answer(C owner, UUID id, Choice choice,long now) {
        var r=pending.get(id);
        if (!pending(owner,id,now) || (r.replacement && choice==Choice.BLOCK)) return false;
        r.choice=choice;
        return true;
    }
    void sweep(long now, java.util.function.Consumer<Request<C>> close) {
        pending.values().removeIf(r -> {
            if (r.choice==null && r.valid(now)) return false;
            close.accept(r); return true;
        });
    }
}
