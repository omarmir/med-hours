package com.medhours.app;

import static org.junit.Assert.*;

import org.json.JSONObject;
import org.junit.Test;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;

public class SnapshotTest {
    private static final Instant EXPORTED = Instant.parse("2026-05-15T10:11:12Z");
    private static final Time.Block FIRST = new Time.Block(42, "2026-05-13",
            "2026-05-13T13:00:00.000Z", "2026-05-13T13:30:00.000Z", 30, "direct", "manual",
            "2026-05-13T13:31:00.000Z", "2026-05-13T13:31:00.000Z");
    private static final Time.Block SECOND = new Time.Block(7, "2026-05-14",
            "2026-05-14T15:00:00.000Z", "2026-05-14T15:15:00.000Z", 15, "indirect", "timer",
            null, null);

    @Test
    public void preservesExpoFileNameAndFingerprint() throws Exception {
        Snapshot snapshot = Snapshot.create(Arrays.asList(SECOND, FIRST), EXPORTED);
        assertEquals("med-hours-backup-20260515T101112Z.json", snapshot.fileName());
        assertEquals("4d6ff42b367ba2b8", snapshot.fingerprint());
        assertEquals(snapshot.fingerprint(), Snapshot.create(Arrays.asList(FIRST, SECOND), Instant.now()).fingerprint());
        String payload = snapshot.encode("1.1.0", 6);
        JSONObject json = new JSONObject(payload);
        assertEquals("med-hours.backup", json.getString("format"));
        assertEquals(1, json.getInt("version"));
        assertEquals("2026-05-15T10:11:12.000Z", json.getString("exportedAt"));
        assertEquals(6, json.getJSONObject("database").getInt("userVersion"));
        assertFalse(json.getJSONArray("blocks").getJSONObject(0).has("id"));
        assertFalse(json.has("activeTimer"));
        assertEquals(snapshot.fingerprint(), Snapshot.parse(payload).fingerprint());
        assertNull(Snapshot.parse(payload).blocks.get(1).createdAt);
    }

    @Test
    public void rejectsMalformedVersionDurationAndOverlap() throws Exception {
        assertError("{", "not valid JSON");
        String payload = Snapshot.create(Collections.singletonList(FIRST), EXPORTED).encode(null, 5);
        assertError(payload.replace("\"version\":1", "\"version\":2"), "version is not supported");
        assertError(payload.replace("\"durationMinutes\":30", "\"durationMinutes\":31"), "duration does not match");
        assertError(payload.replace("\"workDate\":\"2026-05-13\"", "\"workDate\":\"2026-05-32\""), "work date is invalid");
        assertError(payload.replace("2026-05-13T13:30:00.000Z", "2026-05-13T13:00:00.000Z"), "end must be after start");
        Snapshot overlapping = Snapshot.create(Arrays.asList(FIRST, FIRST), EXPORTED);
        assertError(overlapping.encode(null, 5), "overlapping time blocks");
    }

    private static void assertError(String payload, String expected) {
        try {
            Snapshot.parse(payload);
            fail("Malformed snapshot was accepted");
        } catch (IllegalArgumentException failure) {
            assertTrue(failure.getMessage(), failure.getMessage().contains(expected));
        }
    }
}
