package com.dewitt.cassidyspeed;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * On-device history of every speed-test run — full, download-only, and
 * upload-only alike. Stored as JSON in the app's own SharedPreferences:
 * local only, no cloud, no account, nothing leaves the phone. Capped at
 * MAX_ENTRIES so it can never grow without bound.
 */
public final class TestHistory {

    private static final String PREFS = "history";
    private static final String KEY_ENTRIES = "entries";
    private static final int MAX_ENTRIES = 100;

    public static final class Entry {
        public final long timeMs;
        public final String type;        // "Full test" / "Download only" / "Upload only"
        public final double downBps;     // -1 when not run
        public final double upBps;       // -1 when not run
        public final long pingMs;        // -1 when not run
        public final String network;     // "Wi-Fi · <ssid>" / "Mobile data" / ...
        public final String location;    // "lat, lon · Locality" / "Location off" / ...
        public final String source;      // download source ("Cloudflare" / "CacheFly fallback"); "" pre-v1.6

        public Entry(long timeMs, String type, double downBps, double upBps, long pingMs,
                     String network, String location, String source) {
            this.timeMs = timeMs;
            this.type = type;
            this.downBps = downBps;
            this.upBps = upBps;
            this.pingMs = pingMs;
            this.network = network;
            this.location = location;
            this.source = source;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("t", timeMs);
            o.put("type", type);
            o.put("down", downBps);
            o.put("up", upBps);
            o.put("ping", pingMs);
            o.put("net", network);
            o.put("loc", location);
            o.put("src", source);
            return o;
        }

        static Entry fromJson(JSONObject o) {
            return new Entry(
                    o.optLong("t", 0),
                    o.optString("type", "Test"),
                    o.optDouble("down", -1),
                    o.optDouble("up", -1),
                    o.optLong("ping", -1),
                    o.optString("net", ""),
                    o.optString("loc", ""),
                    o.optString("src", ""));
        }

        /**
         * Multi-line display text for a history entry, in the user's
         * selected unit. Stored values stay raw bytes-per-second —
         * conversion happens here, at render time, through
         * RateFormat like every other speed in the app (v1.8;
         * before, this hardcoded a dual-unit string that ignored
         * the preference).
         */
        public String toDisplay(boolean bits) {
            String when = new SimpleDateFormat("MMM d, yyyy · h:mm a", Locale.US)
                    .format(new Date(timeMs));
            String unit = RateFormat.unitLabel(bits);
            StringBuilder sb = new StringBuilder();
            sb.append(when).append("  —  ").append(type).append('\n');
            List<String> parts = new ArrayList<>();
            if (downBps >= 0) {
                parts.add("\u2193 " + RateFormat.value(downBps, bits) + " " + unit);
            }
            if (upBps >= 0) {
                parts.add("\u2191 " + RateFormat.value(upBps, bits) + " " + unit);
            }
            if (pingMs >= 0) parts.add("Ping " + pingMs + " ms");
            sb.append(String.join("  ·  ", parts));
            if (source != null && !source.isEmpty()) {
                sb.append('\n').append("Download via ").append(source);
            }
            if (!network.isEmpty()) sb.append('\n').append(network);
            if (!location.isEmpty()) sb.append('\n').append(location);
            return sb.toString();
        }
    }

    private TestHistory() {}

    public static void add(Context ctx, Entry entry) {
        try {
            List<Entry> entries = load(ctx);
            entries.add(0, entry); // newest first
            while (entries.size() > MAX_ENTRIES) entries.remove(entries.size() - 1);
            JSONArray arr = new JSONArray();
            for (Entry e : entries) arr.put(e.toJson());
            prefs(ctx).edit().putString(KEY_ENTRIES, arr.toString()).apply();
        } catch (Exception ignored) {
            // History is a convenience; a storage hiccup must never
            // fail the test the user actually ran.
        }
    }

    public static List<Entry> load(Context ctx) {
        List<Entry> out = new ArrayList<>();
        try {
            String raw = prefs(ctx).getString(KEY_ENTRIES, null);
            if (raw == null || raw.isEmpty()) return out;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                out.add(Entry.fromJson(arr.getJSONObject(i)));
            }
        } catch (Exception ignored) {
            // Corrupt history reads as empty rather than crashing.
        }
        return out;
    }

    public static void clear(Context ctx) {
        prefs(ctx).edit().remove(KEY_ENTRIES).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
