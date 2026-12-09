package dev.stemcraft.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerScriptEditorTest {
    @Test
    void formatsUptimeWithoutMisleadingRounding() {
        assertEquals("0s",ServerScriptEditor.uptime(0));
        assertEquals("59s",ServerScriptEditor.uptime(59_999));
        assertEquals("1m",ServerScriptEditor.uptime(60_000));
        assertEquals("1h 1m",ServerScriptEditor.uptime(3_660_000));
        assertEquals("1d 2h 0m",ServerScriptEditor.uptime(93_600_000));
    }

    @Test
    void displaysTheOneMinuteRateUpToTheServerTarget() {
        assertEquals("18.2 / 20",ServerScriptEditor.rate(18.234));
        assertEquals("20.0 / 20",ServerScriptEditor.rate(20.02));
        assertEquals("Unavailable",ServerScriptEditor.rate(Double.NaN));
    }
}
