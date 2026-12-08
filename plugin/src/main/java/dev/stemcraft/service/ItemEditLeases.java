package dev.stemcraft.service;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Exclusive, short-lived edit leases. A browser never receives another tab's token. */
final class ItemEditLeases {
    static final Duration TTL = Duration.ofSeconds(90);
    private record Lease(String session, String token, long expiresAt) {}
    private final Map<String, Lease> active = new HashMap<>();
    private final LongSupplier now;

    ItemEditLeases() { this(System::nanoTime); }
    ItemEditLeases(LongSupplier now) { this.now = now; }

    synchronized String status(String item, String session, String token) {
        Lease lease = current(item);
        return lease == null ? "available" : owns(lease, session, token) ? "owned" : "held";
    }

    synchronized String acquire(String item, String session, String token) {
        Lease lease = current(item);
        if (lease != null && !owns(lease, session, token)) return null;
        String key = lease == null ? UUID.randomUUID().toString() : lease.token();
        active.put(item, new Lease(session, key, now.getAsLong() + TTL.toNanos()));
        return key;
    }

    synchronized boolean renew(String item, String session, String token) {
        Lease lease = current(item);
        if (!owns(lease, session, token)) return false;
        active.put(item, new Lease(session, lease.token(), now.getAsLong() + TTL.toNanos()));
        return true;
    }

    synchronized void release(String item, String session, String token) {
        if (owns(current(item), session, token)) active.remove(item);
    }

    synchronized void expire() {
        long time = now.getAsLong();
        active.values().removeIf(lease -> time - lease.expiresAt() >= 0);
    }

    synchronized void clear() { active.clear(); }

    private Lease current(String item) {
        Lease lease = active.get(item);
        if (lease != null && now.getAsLong() - lease.expiresAt() >= 0) {
            active.remove(item);
            return null;
        }
        return lease;
    }

    private static boolean owns(Lease lease, String session, String token) {
        return lease != null && lease.session().equals(session) && lease.token().equals(token);
    }
}
