package com.securelogin.server.account;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Reserve a try before any expensive work, including other requests still in flight. */
final class AttemptLimits {
    static final long WINDOW = TimeUnit.MINUTES.toNanos(5);
    record Ticket(String account, String address, long at) {}
    private final Map<String, ArrayDeque<Ticket>> entries = new HashMap<>();
    private long nextSweep;

    synchronized Ticket reserve(String name, String ip, long now) {
        // Sweep at most once per second even when the table is full.
        if (nextSweep == 0 || now - nextSweep >= 0) {
            entries.values().removeIf(q -> { prune(q, now); return q.isEmpty(); });
            nextSweep = now + TimeUnit.SECONDS.toNanos(1);
        }
        String account = "account/" + name;
        String address = "ip/" + ip;
        var byName = entries.get(account);
        var byIp = entries.get(address);
        if (byName != null) prune(byName, now);
        if (byIp != null) prune(byIp, now);
        if ((byName != null && byName.size() >= 5) || (byIp != null && byIp.size() >= 25)) return null;
        int extra = (byName == null ? 1 : 0) + (byIp == null ? 1 : 0);
        if (entries.size() + extra > 4096) return null;
        Ticket ticket = new Ticket(account, address, now);
        entries.computeIfAbsent(account, ignored -> new ArrayDeque<>()).addLast(ticket);
        entries.computeIfAbsent(address, ignored -> new ArrayDeque<>()).addLast(ticket);
        return ticket;
    }

    synchronized void success(Ticket ticket) {
        remove(ticket.account(), ticket);
        remove(ticket.address(), ticket);
    }

    private void remove(String key, Ticket ticket) {
        var bucket = entries.get(key);
        if (bucket != null) {
            bucket.removeFirstOccurrence(ticket);
            if (bucket.isEmpty()) entries.remove(key);
        }
    }

    private static void prune(ArrayDeque<Ticket> bucket, long now) {
        while (!bucket.isEmpty() && now - bucket.getFirst().at() >= WINDOW) bucket.removeFirst();
    }
}
