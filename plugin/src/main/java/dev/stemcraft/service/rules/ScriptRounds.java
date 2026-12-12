package dev.stemcraft.service.rules;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Main-thread-only workshop rounds. Scores, participants and reset authority never cross a round key. */
final class ScriptRounds<P> {
    static final int ROUND_LIMIT = 24;
    private static final int MEMBER_LIMIT = 64;
    private static final int SCORE_LIMIT = 9999;
    private static final long TTL = TimeUnit.HOURS.toNanos(4);
    private final LongSupplier uptime;
    private final Map<Id,Round<P>> rounds = new HashMap<>();

    record Id(UUID world,String name) { }
    record Results(Set<UUID> members, Map<UUID,Integer> playerScores, Map<String,Integer> teamScores) { }

    private record Round<P>(UUID owner,P start,long created,Map<UUID,String> members,Map<UUID,Integer> scores) { }

    ScriptRounds() { this(System::nanoTime); }
    ScriptRounds(LongSupplier uptime) { this.uptime = Objects.requireNonNull(uptime); }

    void open(Id round,UUID owner,P start) {
        var existing = get(round);
        if (existing != null) return;
        if (rounds.size() >= ROUND_LIMIT) throw new IllegalArgumentException("No more than 24 workshop rounds can be open.");
        rounds.put(round,new Round<>(owner,start,uptime.getAsLong(),new LinkedHashMap<>(),new LinkedHashMap<>()));
    }

    void join(Id id,UUID player,String team) {
        if (!team.matches("[a-z][a-z0-9_-]{0,15}")) throw new IllegalArgumentException("Use a team name like red or blue.");
        var round = get(id);
        if (round == null || round.members().containsKey(player)) return;
        if (round.members().size() >= MEMBER_LIMIT) throw new IllegalArgumentException("That workshop round is full.");
        round.members().put(player,team);
    }

    void leave(Id id,UUID player) {
        var round = get(id);
        if (round == null) return;
        round.members().remove(player);
        round.scores().remove(player);
    }

    void score(Id id,UUID player,int points) {
        if (points < 1 || points > RuleRoundScore.MAX_POINTS) return;
        var round = get(id);
        if (round != null && round.members().containsKey(player))
            round.scores().merge(player, points, (score, award) -> Math.min(SCORE_LIMIT, score + award));
    }

    void score(Id id,UUID player) {
        score(id,player,1);
    }

    Results results(Id id,UUID host) {
        var round = owned(id,host);
        if (round == null) return null;
        Map<String,Integer> teams = new LinkedHashMap<>();
        round.members().forEach((player,team) -> teams.merge(team,round.scores().getOrDefault(player,0),Integer::sum));
        return new Results(Set.copyOf(round.members().keySet()),Map.copyOf(round.scores()),Map.copyOf(teams));
    }

    P start(Id id,UUID host) {
        var round = owned(id,host);
        return round == null ? null : round.start();
    }

    Set<UUID> reset(Id id,UUID host) {
        var round = owned(id,host);
        if (round == null) return Set.of();
        round.scores().clear();
        return Set.copyOf(round.members().keySet());
    }

    String team(Id id,UUID participant) {
        var round = get(id);
        return round == null ? "" : round.members().getOrDefault(participant,"");
    }

    void clear() { rounds.clear(); }

    void close(Id id,UUID host) {
        if (owned(id,host) != null) rounds.remove(id);
    }

    private Round<P> owned(Id id,UUID host) {
        var round = get(id);
        return round != null && round.owner().equals(host) ? round : null;
    }

    private Round<P> get(Id id) {
        long now = uptime.getAsLong();
        rounds.values().removeIf(round -> now - round.created() >= TTL);
        return rounds.get(id);
    }
}
