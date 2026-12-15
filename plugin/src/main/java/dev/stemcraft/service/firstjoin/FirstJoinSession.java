package dev.stemcraft.service.firstjoin;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

public final class FirstJoinSession {
    private static final long CHAT_HINT_COOLDOWN_MILLIS = 5_000L;
    private final UUID playerId;
    private int expectedAnswer;
    private int attemptsRemaining;
    private final long expiresAt;
    private final long duration;
    private final BossBar bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.YELLOW, BossBar.Overlay.PROGRESS);
    private boolean visible;
    private boolean reminded;
    private String prompt;
    private Runnable announcements;
    private long guideRevision;
    private long nextChatHintAt;

    FirstJoinSession(UUID playerId, FirstJoinQuestion question, int attempts, long now, long duration) {
        this.playerId = playerId;
        this.attemptsRemaining = attempts;
        this.duration = duration;
        this.expiresAt = now + duration;
        setQuestion(question);
    }

    void updateBar(Player player, Component label, long remainingMillis) {
        bar.name(label);
        bar.progress(Math.clamp((float) remainingMillis / duration, 0f, 1f));
        bar.color(remainingMillis <= 30_000L ? BossBar.Color.RED : BossBar.Color.YELLOW);
        if (!visible) {
            player.showBossBar(bar);
            visible = true;
        }
    }

    void hideBar(Player player) {
        if (visible) player.hideBossBar(bar);
        visible = false;
    }

    boolean reminderDue(long remainingMillis) {
        if (reminded || remainingMillis > Math.min(30_000L, duration / 2)) return false;
        reminded = true;
        return true;
    }

    boolean chatHintDue(long nowMillis) {
        if (nowMillis < nextChatHintAt) return false;
        nextChatHintAt = nowMillis + CHAT_HINT_COOLDOWN_MILLIS;
        return true;
    }

    long moveGuide() {
        return ++guideRevision;
    }

    boolean matchesGuide(long revision) {
        return guideRevision == revision;
    }

    void deferAnnouncements(Runnable action) {
        announcements = action;
    }

    void releaseAnnouncements() {
        if (announcements != null) announcements.run();
        announcements = null;
    }

    public @NotNull UUID playerId() {
        return playerId;
    }

    public int expectedAnswer() {
        return expectedAnswer;
    }

    public int attemptsRemaining() {
        return attemptsRemaining;
    }

    public long expiresAt() {
        return expiresAt;
    }

    public @NotNull String prompt() {
        return prompt;
    }

    void setQuestion(@NotNull FirstJoinQuestion question) {
        this.expectedAnswer = question.answer();
        this.prompt = question.prompt();
    }

    void decrementAttempts() {
        this.attemptsRemaining = Math.max(0, this.attemptsRemaining - 1);
    }

    boolean isExpired(long nowMillis) {
        return nowMillis >= expiresAt;
    }
}
