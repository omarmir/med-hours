package com.medhours.app;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.FormatStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

public final class Time {
    private static final DateTimeFormatter ISO_MILLIS =
            new DateTimeFormatterBuilder().appendInstant(3).toFormatter();

    private Time() {}

    public static final class Block {
        public final long id;
        public final String workDate;
        public final String startAt;
        public final String endAt;
        public final int durationMinutes;
        public final String blockType;
        public final String source;
        public final String createdAt;
        public final String updatedAt;

        public Block(long id, String workDate, String startAt, String endAt,
                int durationMinutes, String blockType, String source, String createdAt,
                String updatedAt) {
            this.id = id;
            this.workDate = workDate;
            this.startAt = startAt;
            this.endAt = endAt;
            this.durationMinutes = durationMinutes;
            this.blockType = blockType;
            this.source = source;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
        }
    }

    public static final class Pause {
        public final String startAt;
        public final String endAt;

        public Pause(String startAt, String endAt) {
            this.startAt = startAt;
            this.endAt = endAt;
        }
    }

    public static final class Timer {
        public final String startAt;
        public final String pausedAt;
        public final List<Pause> pauses;

        public Timer(String startAt, String pausedAt, List<Pause> pauses) {
            this.startAt = startAt;
            this.pausedAt = pausedAt;
            this.pauses = pauses;
        }
    }

    public static final class Day {
        public final int directMinutes;
        public final int indirectMinutes;

        private Day(int directMinutes, int indirectMinutes) {
            this.directMinutes = directMinutes;
            this.indirectMinutes = indirectMinutes;
        }
    }

    public static final class Month {
        public final int directMinutes;
        public final int directUnits;
        public final int indirectUnits;
        public final Map<String, Day> days;

        private Month(Map<String, Day> days) {
            this.days = Collections.unmodifiableMap(days);
            int minutes = 0;
            int direct = 0;
            int indirect = 0;
            for (Day day : days.values()) {
                minutes += day.directMinutes;
                direct += units(day.directMinutes);
                indirect += units(day.indirectMinutes);
            }
            directMinutes = minutes;
            directUnits = direct;
            indirectUnits = indirect;
        }
    }

    public static Block withId(Block block, long id) {
        return new Block(id, block.workDate, block.startAt, block.endAt, block.durationMinutes,
                block.blockType, block.source, block.createdAt, block.updatedAt);
    }

    public static Block manual(String day, LocalTime start, LocalTime end, String type) {
        LocalDate date = LocalDate.parse(day);
        ZoneId zone = ZoneId.systemDefault();
        Instant startAt = date.atTime(start.truncatedTo(ChronoUnit.MINUTES)).atZone(zone).toInstant();
        Instant endAt = date.atTime(end.truncatedTo(ChronoUnit.MINUTES)).atZone(zone).toInstant();
        if (!endAt.isAfter(startAt)) {
            throw new IllegalArgumentException("End time must be after start time.");
        }
        return new Block(0, day, iso(startAt), iso(endAt), minutesBetween(startAt, endAt),
                type, "manual", null, null);
    }

    public static String iso(Instant instant) {
        return ISO_MILLIS.format(instant);
    }

    static Instant minute(Instant instant) {
        return minute(instant, ZoneId.systemDefault());
    }

    private static Instant minute(Instant instant, ZoneId zone) {
        return LocalDateTime.ofInstant(instant, zone).truncatedTo(ChronoUnit.MINUTES)
                .atZone(zone).toInstant();
    }

    static int minutesBetween(Instant start, Instant end) {
        return Math.toIntExact(Math.max(0, Math.round(Duration.between(start, end).toMillis() / 60_000.0)));
    }

    static List<Block> split(Instant start, Instant end, List<Pause> pauses, String type) {
        if (!end.isAfter(start)) {
            throw new IllegalArgumentException("Timer stop time must be after start time.");
        }

        List<Block> blocks = new ArrayList<>();
        List<Pause> sortedPauses = new ArrayList<>(pauses);
        sortedPauses.sort(Comparator.comparing(pause -> pause.startAt));
        ZoneId zone = ZoneId.systemDefault();
        Instant cursor = start;

        for (Pause pause : sortedPauses) {
            Instant pauseStart = Instant.parse(pause.startAt);
            if (!pauseStart.isBefore(end)) {
                break;
            }
            if (pauseStart.isAfter(cursor)) {
                splitAtMidnight(blocks, cursor, pauseStart, type, zone);
            }
            Instant pauseEnd = pause.endAt == null ? end : Instant.parse(pause.endAt);
            if (pauseEnd.isAfter(cursor)) {
                cursor = pauseEnd.isAfter(end) ? end : pauseEnd;
            }
        }

        splitAtMidnight(blocks, cursor, end, type, zone);
        return blocks;
    }

    private static void splitAtMidnight(List<Block> blocks, Instant start, Instant end, String type,
            ZoneId zone) {
        Instant cursor = start;
        while (cursor.isBefore(end)) {
            LocalDate day = cursor.atZone(zone).toLocalDate();
            Instant nextMidnight = day.plusDays(1).atStartOfDay(zone).toInstant();
            Instant segmentEnd = nextMidnight.isBefore(end) ? nextMidnight : end;
            int minutes = minutesBetween(cursor, segmentEnd);
            if (minutes > 0) {
                blocks.add(new Block(0, day.toString(), iso(minute(cursor, zone)),
                        iso(minute(segmentEnd, zone)), minutes, type, "timer", null, null));
            }
            cursor = segmentEnd;
        }
    }

    public static int elapsed(Timer timer, Instant now) {
        Instant start = Instant.parse(timer.startAt);
        Instant end = timer.pausedAt == null ? now : Instant.parse(timer.pausedAt);
        if (!end.isAfter(start)) {
            return 0;
        }
        return split(start, end, timer.pauses, "direct").stream()
                .mapToInt(block -> block.durationMinutes).sum();
    }

    public static int units(int minutes) {
        return minutes / 15 + (minutes % 15 >= 8 ? 1 : 0);
    }

    public static double cap(int directMinutes) {
        return directMinutes * 0.3333;
    }

    public static int indirectUnits(int directMinutes) {
        return (int) Math.floor(cap(directMinutes) / 15);
    }

    public static Month month(List<Block> blocks, String monthKey) {
        Map<String, Day> days = new TreeMap<>();
        for (Block block : blocks) {
            if (!block.workDate.startsWith(monthKey)) {
                continue;
            }
            Day added = "direct".equals(block.blockType)
                    ? new Day(block.durationMinutes, 0) : new Day(0, block.durationMinutes);
            days.merge(block.workDate, added, (existing, next) -> new Day(
                    existing.directMinutes + next.directMinutes,
                    existing.indirectMinutes + next.indirectMinutes));
        }
        return new Month(days);
    }

    public static String duration(int minutes) {
        int hours = minutes / 60;
        int remainder = minutes % 60;
        if (hours == 0) {
            return remainder + "m";
        }
        if (remainder == 0) {
            return hours + "h";
        }
        return hours + "h " + remainder + "m";
    }

    public static String clock(String timestamp) {
        return DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
                .format(Instant.parse(timestamp).atZone(ZoneId.systemDefault()))
                .replaceFirst("(?i)\\s*a\\.?m\\.?$", "a")
                .replaceFirst("(?i)\\s*p\\.?m\\.?$", "p");
    }
}
