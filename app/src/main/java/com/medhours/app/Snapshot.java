package com.medhours.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

final class Snapshot {
    static final String PREFIX = "med-hours-backup-";
    private static final String FORMAT = "med-hours.backup";
    private static final int VERSION = 1;
    private static final DateTimeFormatter ISO = new DateTimeFormatterBuilder().appendInstant(3).toFormatter();
    private static final Comparator<Time.Block> ORDER = Comparator
            .comparing((Time.Block block) -> block.workDate)
            .thenComparing(block -> block.startAt)
            .thenComparing(block -> block.endAt)
            .thenComparing(block -> block.blockType)
            .thenComparing(block -> block.source);

    final String exportedAt;
    final List<Time.Block> blocks;

    private Snapshot(String exportedAt, List<Time.Block> blocks) {
        this.exportedAt = exportedAt;
        this.blocks = java.util.Collections.unmodifiableList(blocks);
    }

    static Snapshot create(List<Time.Block> blocks, Instant now) {
        List<Time.Block> sorted = new ArrayList<>(blocks);
        sorted.sort(ORDER);
        return new Snapshot(timestamp(now), sorted);
    }

    static String timestamp(Instant instant) {
        return ISO.format(instant);
    }

    String fileName() {
        return PREFIX + exportedAt.replace("-", "").replace(":", "").replaceFirst("\\.\\d{3}", "") + ".json";
    }

    String encode(String appVersion, int databaseVersion) throws JSONException {
        JSONArray entries = new JSONArray();
        for (Time.Block block : blocks) {
            entries.put(new JSONObject()
                    .put("workDate", block.workDate).put("startAt", block.startAt)
                    .put("endAt", block.endAt).put("durationMinutes", block.durationMinutes)
                    .put("blockType", block.blockType).put("source", block.source)
                    .put("createdAt", block.createdAt).put("updatedAt", block.updatedAt));
        }
        return new JSONObject().put("format", FORMAT).put("version", VERSION)
                .put("exportedAt", exportedAt)
                .put("app", new JSONObject().put("name", "Med Hours").put("version", appVersion))
                .put("database", new JSONObject().put("userVersion", databaseVersion))
                .put("blocks", entries).toString();
    }

    static Snapshot parse(String json) {
        Object value;
        try {
            JSONTokener tokens = new JSONTokener(json);
            value = tokens.nextValue();
            if (tokens.nextClean() != 0) throw new JSONException("Trailing data");
        } catch (JSONException error) {
            throw new IllegalArgumentException("Backup file is not valid JSON.", error);
        }
        if (!(value instanceof JSONObject)) throw invalid("Backup must be an object.");
        JSONObject root = (JSONObject) value;
        if (!FORMAT.equals(root.opt("format"))) throw invalid("Backup format is not supported.");
        Object version = root.opt("version");
        if (!(version instanceof Number) || ((Number) version).doubleValue() != VERSION) {
            throw invalid("Backup version is not supported.");
        }
        String exportedAt = string(root, "exportedAt", "Exported timestamp");
        instant(exportedAt, "Exported timestamp");
        JSONObject app = root.optJSONObject("app");
        if (app == null) throw invalid("App metadata must be an object.");
        string(app, "name", "App name");
        JSONObject database = root.optJSONObject("database");
        if (database == null) throw invalid("Database metadata must be an object.");
        integer(database.opt("userVersion"), "Database user version");
        JSONArray entries = root.optJSONArray("blocks");
        if (entries == null) throw invalid("Backup blocks must be an array.");
        List<Time.Block> blocks = new ArrayList<>(entries.length());
        for (int index = 0; index < entries.length(); index++) {
            String label = "Backup block " + (index + 1);
            JSONObject entry = entries.optJSONObject(index);
            if (entry == null) throw invalid(label + " must be an object.");
            String date = string(entry, "workDate", label + " work date");
            if (!date.matches("\\d{4}-\\d{2}-\\d{2}")) throw invalid(label + " work date is invalid.");
            try {
                LocalDate.parse(date);
            } catch (DateTimeParseException error) {
                throw invalid(label + " work date is invalid.");
            }
            String startAt = string(entry, "startAt", label + " start");
            String endAt = string(entry, "endAt", label + " end");
            Instant start = instant(startAt, label + " start");
            Instant end = instant(endAt, label + " end");
            String type = entry.optString("blockType");
            String source = entry.optString("source");
            if (!"direct".equals(type) && !"indirect".equals(type)) throw invalid("Block type must be direct or indirect.");
            if (!"manual".equals(source) && !"timer".equals(source)) throw invalid("Block source must be manual or timer.");
            int minutes = integer(entry.opt("durationMinutes"), label + " duration");
            if (!end.isAfter(start)) throw invalid(label + " end must be after start.");
            if (Math.round((end.toEpochMilli() - start.toEpochMilli()) / 60_000.0) != minutes) {
                throw invalid(label + " duration does not match start and end.");
            }
            String createdAt = optionalTimestamp(entry, "createdAt", label + " created timestamp");
            String updatedAt = optionalTimestamp(entry, "updatedAt", label + " updated timestamp");
            blocks.add(new Time.Block(0, date, startAt, endAt, minutes, type, source, createdAt, updatedAt));
        }
        List<Time.Block> sorted = new ArrayList<>(blocks);
        sorted.sort(ORDER);
        for (int index = 1; index < sorted.size(); index++) {
            Time.Block previous = sorted.get(index - 1);
            Time.Block current = sorted.get(index);
            if (previous.workDate.equals(current.workDate) && previous.endAt.compareTo(current.startAt) > 0) {
                throw invalid("Backup contains overlapping time blocks.");
            }
        }
        return new Snapshot(exportedAt, blocks);
    }

    String fingerprint() {
        List<Time.Block> sorted = new ArrayList<>(blocks);
        sorted.sort(ORDER);
        StringBuilder canonical = new StringBuilder("[");
        for (Time.Block block : sorted) {
            if (canonical.length() > 1) canonical.append(',');
            // The field order and integer overflow reproduce the Expo fingerprint.
            canonical.append("{\"blockType\":").append(quote(block.blockType))
                    .append(",\"durationMinutes\":").append(block.durationMinutes)
                    .append(",\"endAt\":").append(quote(block.endAt))
                    .append(",\"source\":").append(quote(block.source))
                    .append(",\"startAt\":").append(quote(block.startAt))
                    .append(",\"workDate\":").append(quote(block.workDate)).append('}');
        }
        canonical.append(']');
        int first = 0xdeadbeef;
        int second = 0x41c6ce57;
        for (int index = 0; index < canonical.length(); index++) {
            char character = canonical.charAt(index);
            first = (first ^ character) * (int) 2654435761L;
            second = (second ^ character) * 1597334677;
        }
        first = (first ^ first >>> 16) * (int) 2246822507L ^ (second ^ second >>> 13) * (int) 3266489909L;
        second = (second ^ second >>> 16) * (int) 2246822507L ^ (first ^ first >>> 13) * (int) 3266489909L;
        return String.format(Locale.ROOT, "%08x%08x", second, first);
    }

    private static String quote(String value) {
        return JSONObject.quote(value).replace("\\/", "/");
    }

    private static int integer(Object value, String label) {
        if (value instanceof Number) {
            double number = ((Number) value).doubleValue();
            if (number >= 0 && number <= Integer.MAX_VALUE && number == Math.rint(number)) return (int) number;
        }
        throw invalid(label + " must be a non-negative integer.");
    }

    private static String optionalTimestamp(JSONObject parent, String key, String label) {
        if (!parent.has(key)) return null;
        String text = string(parent, key, label);
        instant(text, label);
        return text;
    }

    private static Instant instant(String value, String label) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException error) {
            throw invalid(label + " must be a valid ISO date.");
        }
    }

    private static String string(JSONObject parent, String key, String label) {
        Object value = parent.opt(key);
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw invalid(label + " must be a non-empty string.");
        }
        return (String) value;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
