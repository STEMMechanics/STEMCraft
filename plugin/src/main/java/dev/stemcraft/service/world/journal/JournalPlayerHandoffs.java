package dev.stemcraft.service.world.journal;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** One-use in-process custody evidence. Only this synchronized book is touched by asynchronous login. */
final class JournalPlayerHandoffs<T> {
    private final int limit;
    private final Map<UUID,Permit<T>> entries=new HashMap<>();
    private record Permit<T>(UUID nonce,T proof,long expires,boolean admitted) {}

    JournalPlayerHandoffs(int limit) {
        if (limit<1) throw new IllegalArgumentException("Expected a positive handoff limit.");
        this.limit=limit;
    }

    synchronized UUID offer(UUID account,T proof,long now,long expires) {
        entries.values().removeIf(permit -> permit.expires()<now);
        if (expires<=now || entries.containsKey(account) || entries.size()>=limit) return null;
        UUID nonce=UUID.randomUUID();
        entries.put(account,new Permit<>(nonce,proof,expires,false));
        return nonce;
    }

    synchronized void preLogin(UUID account,boolean allowed,long now) {
        var permit=entries.get(account);
        if (permit==null) return;
        if (!allowed || permit.admitted() || permit.expires()<now) {
            entries.remove(account);
            return;
        }
        entries.put(account,new Permit<>(permit.nonce(),permit.proof(),permit.expires(),true));
    }

    synchronized T join(UUID account,String savedNonce,long now) {
        var permit=entries.remove(account);
        return permit==null || !permit.admitted() || permit.expires()<now || !permit.nonce().toString().equals(savedNonce)
            ? null : permit.proof();
    }

    synchronized void revoke(UUID account) { entries.remove(account); }
    synchronized void revokeIf(Predicate<T> condition) { entries.values().removeIf(permit -> condition.test(permit.proof())); }
    synchronized void clear() { entries.clear(); }
}
