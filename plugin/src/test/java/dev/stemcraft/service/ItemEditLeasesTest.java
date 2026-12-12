package dev.stemcraft.service;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ItemEditLeasesTest {
    @Test
    void protectsTheItemEvenWhenTabsShareAnEditorSession() {
        ItemEditLeases leases = new ItemEditLeases(() -> 0);
        String token = leases.acquire("apple-pie", "local", null);
        assertNotNull(token);
        assertEquals("held", leases.status("apple-pie", "local", null));
        assertNull(leases.acquire("apple-pie", "local", null));
        assertEquals("held", leases.status("apple-pie", "other", token));
        assertFalse(leases.renew("apple-pie", "other", token));
        leases.release("apple-pie", "other", token);
        assertEquals("owned", leases.status("apple-pie", "local", token));
        assertNotNull(leases.acquire("potion", "local", null));
        leases.release("apple-pie", "local", token);
        assertEquals("available", leases.status("apple-pie", "local", null));
    }

    @Test
    void aMissingHeartbeatFreesTheItemAndAnOldReleaseCannotFreeItsNewLease() {
        AtomicLong clock = new AtomicLong();
        ItemEditLeases leases = new ItemEditLeases(clock::get);
        String original = leases.acquire("potion", "browser", null);
        clock.addAndGet(Duration.ofSeconds(50).toNanos());
        assertTrue(leases.renew("potion", "browser", original));
        clock.addAndGet(Duration.ofSeconds(89).toNanos());
        assertEquals("owned", leases.status("potion", "browser", original));
        clock.addAndGet(Duration.ofSeconds(1).toNanos());
        assertEquals("available", leases.status("potion", "browser", original));
        assertFalse(leases.renew("potion", "browser", original));
        String replacement = leases.acquire("potion", "browser", null);
        assertNotEquals(original, replacement);
        leases.release("potion", "browser", original);
        assertEquals("owned", leases.status("potion", "browser", replacement));
    }

    @Test
    void clearingDoesNotRetainAnObsoleteLease() {
        ItemEditLeases leases = new ItemEditLeases(() -> 100);
        String token = leases.acquire("potion", "player", null);
        assertEquals(token, leases.acquire("potion", "player", token));
        leases.clear();
        assertEquals("available", leases.status("potion", "player", token));
    }
}
