package com.securelogin.server;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Netty closes and server ticks may overlap. Never perform I/O inside this monitor. */
public final class AdmissionGate<K> {
    public static final long LIFETIME = Duration.ofSeconds(180).toNanos();
    private static final long POLL_INTERVAL = Duration.ofSeconds(2).toNanos();
    private static final int FIRST_INDEX = -0x534C0000;

    public enum State { WAITING, VERIFYING, VERIFIED }
    public enum Response { WAIT, VERIFY, REJECT }
    public record Identity(String name, UUID uuid) {
        String normalized() { return name.toLowerCase(Locale.ROOT); }
    }
    public record Query(int index, UUID challenge) {}
    private record Lease(Identity identity, boolean online) {}

    private static final class Attempt {
        final Identity identity;
        final String ip;
        final long deadline;
        final CompletableFuture<Void> barrier = new CompletableFuture<>();
        State state = State.WAITING;
        int nextIndex = FIRST_INDEX;
        long nextPoll;
        Query outstanding;

        Attempt(Identity identity, String ip, long started) {
            this.identity = identity;
            this.ip = ip;
            this.deadline = started + LIFETIME;
            this.nextPoll = started;
        }
    }

    private final Map<K, Attempt> pending = new HashMap<>();
    private final Map<K, Lease> leases = new HashMap<>();

    public synchronized CompletableFuture<Void> open(K connection, Identity identity, String ip, long started, long now) {
        if (now - started >= LIFETIME || pending.size() >= 100 || pending.containsKey(connection)
                || leases.containsKey(connection)) return null;
        int byAccount = 0;
        int byIp = 0;
        for (Attempt a : pending.values()) {
            if (a.identity.normalized().equals(identity.normalized())) byAccount++;
            if (a.ip.equals(ip)) byIp++;
        }
        if (byAccount >= 3 || byIp >= 5) return null;
        Attempt attempt = new Attempt(identity, ip, started);
        pending.put(connection, attempt);
        return attempt.barrier;
    }

    public synchronized Query poll(K connection, long now) {
        Attempt a = pending.get(connection);
        if (a == null || a.state != State.WAITING || a.outstanding != null
                || now - a.deadline >= 0 || now - a.nextPoll < 0) return null;
        a.outstanding = new Query(a.nextIndex--, UUID.randomUUID());
        a.nextPoll = now + POLL_INTERVAL;
        return a.outstanding;
    }

    public synchronized Response reply(K connection, Query response, boolean submitted, long now) {
        Attempt a = pending.get(connection);
        if (a == null || now - a.deadline >= 0 || a.state != State.WAITING
                || !response.equals(a.outstanding)) return Response.REJECT;
        a.outstanding = null;
        if (!submitted) return Response.WAIT;
        a.state = State.VERIFYING;
        return Response.VERIFY;
    }

    /** Opens the next interactive step without extending the original deadline or releasing the barrier. */
    public synchronized boolean nextStep(K connection, long now) {
        Attempt a = pending.get(connection);
        if (a == null || a.state != State.VERIFYING || now - a.deadline >= 0) return false;
        a.state = State.WAITING;
        a.nextPoll = now;
        return true;
    }

    public synchronized boolean verified(K connection, long now) {
        Attempt a = pending.get(connection);
        if (a == null || now - a.deadline >= 0 || a.state != State.VERIFYING) return false;
        a.state = State.VERIFIED;
        a.barrier.complete(null);
        return true;
    }

    public synchronized boolean waiting(K connection) {
        Attempt a = pending.get(connection);
        return a != null && a.state == State.WAITING;
    }

    public synchronized boolean active(K connection, State state, long now) {
        Attempt attempt = pending.get(connection);
        return attempt != null && attempt.state == state && now - attempt.deadline < 0;
    }

    public synchronized boolean expire(K connection, long now) {
        Attempt a = pending.get(connection);
        if (a == null || now - a.deadline < 0) return false;
        close(connection);
        return true;
    }

    /** Called only on the server thread alongside its authoritative online-player check. */
    public synchronized boolean admit(K connection, Identity actual, boolean alreadyOnline, long now) {
        return admit(connection, actual, alreadyOnline, now, null);
    }

    public synchronized boolean admit(K connection, Identity actual, boolean alreadyOnline, long now, K replacement) {
        Attempt a = pending.get(connection);
        if (a == null || a.state != State.VERIFIED || now - a.deadline >= 0
                || !a.identity.equals(actual) || alreadyOnline) return false;
        // The old channel may have closed between the player-list check and this reservation.
        if (replacement != null) {
            Lease old = leases.get(replacement);
            if (old == null || !old.online() || !old.identity().equals(actual)) return false;
        }
        for (var entry : leases.entrySet()) {
            if (entry.getKey() == replacement) continue;
            Identity holder = entry.getValue().identity();
            if (holder.normalized().equals(actual.normalized()) || holder.uuid().equals(actual.uuid())) return false;
        }
        leases.put(connection, new Lease(actual, false));
        pending.remove(connection);
        return true;
    }

    public synchronized boolean reservedFor(K connection, Identity actual) {
        Lease lease = leases.get(connection);
        return lease != null && !lease.online() && lease.identity().equals(actual);
    }

    public synchronized void placed(K connection) {
        leases.computeIfPresent(connection, (key, lease) -> new Lease(lease.identity(), true));
    }

    /** Snapshot only. Connection checks and disconnects must run outside the gate monitor. */
    synchronized java.util.List<K> otherConnections(Identity identity, K current) {
        var matches = new java.util.ArrayList<K>();
        pending.forEach((c, a) -> {
            if (c != current && identity.equals(a.identity)) matches.add(c);
        });
        leases.forEach((c, l) -> {
            if (c != current && identity.equals(l.identity)) matches.add(c);
        });
        return matches;
    }

    public synchronized void close(K connection) {
        Attempt removed = pending.remove(connection);
        if (removed != null) removed.barrier.complete(null);
        leases.remove(connection);
    }

    public record Counts(int pending, int reservedOrOnline) {}

    public synchronized Counts counts() {
        return new Counts(pending.size(), leases.size());
    }

    public String sessions() {
        var counts = counts();
        return "Pending authentication="+counts.pending()+" | reserved or online="+counts.reservedOrOnline();
    }

    public synchronized void clear() {
        pending.values().forEach(a -> a.barrier.complete(null));
        pending.clear();
        leases.clear();
    }
}
