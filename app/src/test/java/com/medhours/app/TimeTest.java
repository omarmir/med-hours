package com.medhours.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collections;
import java.util.List;
import java.util.TimeZone;

public final class TimeTest {
    private TimeZone oldZone;

    @Before
    public void useTorontoTime() {
        oldZone = TimeZone.getDefault();
        TimeZone.setDefault(TimeZone.getTimeZone("America/Toronto"));
    }

    @After
    public void restoreTimeZone() {
        TimeZone.setDefault(oldZone);
    }

    @Test
    public void appliesDailyRoundingAndFloorsIndirectCap() {
        assertEquals(0, Time.units(7));
        assertEquals(1, Time.units(8));
        assertEquals(1, Time.units(22));
        assertEquals(2, Time.units(23));
        assertEquals(2, Time.units(30));
        assertEquals(39.996, Time.cap(120), 0.0001);
        assertEquals(2, Time.indirectUnits(120));
        assertEquals(2, Time.indirectUnits(135));
        assertEquals(3, Time.indirectUnits(180));
    }

    @Test
    public void groupsByLocalDateBeforeRoundingMonthlyTotals() {
        List<Time.Block> blocks = List.of(
                manual("2026-05-13", "09:00", "09:07", "direct"),
                manual("2026-05-13", "10:00", "10:08", "direct"),
                manual("2026-05-14", "10:00", "10:08", "direct"),
                manual("2026-05-14", "11:00", "11:30", "indirect"),
                manual("2026-06-14", "10:00", "10:08", "direct"));
        Time.Month month = Time.month(blocks, "2026-05");
        assertEquals(List.of("2026-05-13", "2026-05-14"), List.copyOf(month.days.keySet()));
        assertEquals(15, month.days.get("2026-05-13").directMinutes);
        assertEquals(8, month.days.get("2026-05-14").directMinutes);
        assertEquals(30, month.days.get("2026-05-14").indirectMinutes);
        assertEquals(23, month.directMinutes);
        assertEquals(2, month.directUnits);
        assertEquals(2, month.indirectUnits);
    }

    @Test
    public void validatesManualDateTimeAndPreservesSelectedType() {
        assertEquals("End time must be after start time.",
                assertThrows(IllegalArgumentException.class, () ->
                        manual("2026-05-13", "14:00", "13:30", "direct")).getMessage());
        assertEquals(45, manual("2026-05-13", "13:00", "13:45", "direct").durationMinutes);
        Time.Block indirect = manual("2026-05-13", "13:00", "13:45", "indirect");
        assertEquals("indirect", indirect.blockType);
        assertEquals("manual", indirect.source);
        assertEquals("2026-05-13T17:00:00.000Z", indirect.startAt);
        assertEquals("2026-05-13T17:45:00.000Z", indirect.endAt);
    }

    @Test
    public void splitsAtLocalMidnightAndUsesSelectedType() {
        List<Time.Block> blocks = Time.split(at("2026-05-13T23:45"), at("2026-05-14T00:30"),
                Collections.emptyList(), "indirect");
        assertEquals(2, blocks.size());
        assertEquals("2026-05-13", blocks.get(0).workDate);
        assertEquals(15, blocks.get(0).durationMinutes);
        assertEquals("2026-05-14", blocks.get(1).workDate);
        assertEquals(30, blocks.get(1).durationMinutes);
        assertTrue(blocks.stream().allMatch(block ->
                block.blockType.equals("indirect") && block.source.equals("timer")));
    }

    @Test
    public void excludesClosedAndOpenPausesFromElapsedAndSavedWork() {
        String paused = Time.iso(at("2026-05-13T09:50"));
        List<Time.Pause> pauses = List.of(
                new Time.Pause(paused, null),
                new Time.Pause(Time.iso(at("2026-05-13T09:20")), Time.iso(at("2026-05-13T09:40"))));
        Instant start = at("2026-05-13T09:00");
        Instant stop = at("2026-05-13T10:00");
        List<Time.Block> blocks = Time.split(start, stop, pauses, "direct");
        assertEquals(2, blocks.size());
        assertEquals(20, blocks.get(0).durationMinutes);
        assertEquals(10, blocks.get(1).durationMinutes);
        assertEquals(30, Time.elapsed(new Time.Timer(Time.iso(start), paused, pauses), stop));
        assertEquals(0, Time.elapsed(new Time.Timer(Time.iso(stop), null, Collections.emptyList()), start));
    }

    @Test
    public void measuresActualMinutesAcrossDaylightSavingGap() {
        Time.Block block = manual("2026-03-08", "01:45", "03:15", "direct");
        assertEquals(30, block.durationMinutes);
        assertEquals("2026-03-08T06:45:00.000Z", block.startAt);
        assertEquals("2026-03-08T07:15:00.000Z", block.endAt);
    }

    @Test
    public void formatsDurationsAndUsesOriginalMinuteRoundingForElapsed() {
        assertEquals("0m", Time.duration(0));
        assertEquals("1h", Time.duration(60));
        assertEquals("1h 8m", Time.duration(68));
        Instant start = at("2026-05-13T09:00");
        Time.Timer timer = new Time.Timer(Time.iso(start), null, Collections.emptyList());
        assertEquals(0, Time.elapsed(timer, start.plusSeconds(29)));
        assertEquals(1, Time.elapsed(timer, start.plusSeconds(30)));
    }

    private static Time.Block manual(String date, String start, String end, String type) {
        return Time.manual(date, LocalTime.parse(start), LocalTime.parse(end), type);
    }

    private static Instant at(String dateTime) {
        return LocalDateTime.parse(dateTime).atZone(ZoneId.systemDefault()).toInstant();
    }
}
