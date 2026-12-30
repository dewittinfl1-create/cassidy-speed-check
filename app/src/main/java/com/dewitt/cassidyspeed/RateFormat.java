package com.dewitt.cassidyspeed;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Shared unit preference + Ookla-style rate formatting.
 *
 * Chris's explicit requirement: megabytes per second, not kilobytes.
 * MB/s here is decimal (bytes / 1,000,000), matching how Speedtest by
 * Ookla converts when it shows MB/s: Mbps / 8 with decimal units.
 */
public final class RateFormat {

    public static final String PREFS = "settings";
    public static final String KEY_UNIT = "unit";            // "MBps" | "Mbps"
    public static final String KEY_SERVICE_ON = "service_on";
    public static final String UNIT_MBPS_BYTES = "MBps";
    public static final String UNIT_MBPS_BITS = "Mbps";

    private RateFormat() {}

    public static boolean useBits(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return UNIT_MBPS_BITS.equals(p.getString(KEY_UNIT, UNIT_MBPS_BYTES));
    }

    public static void setUseBits(Context ctx, boolean bits) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_UNIT, bits ? UNIT_MBPS_BITS : UNIT_MBPS_BYTES)
                .apply();
    }

    public static boolean serviceWanted(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_SERVICE_ON, true);
    }

    public static void setServiceWanted(Context ctx, boolean on) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_SERVICE_ON, on).apply();
    }

    /** One value, one decimal, in the user's chosen unit. */
    public static String value(double bytesPerSec, boolean bits) {
        if (bits) {
            return String.format(Locale.US, "%.1f", bytesPerSec * 8.0 / 1_000_000.0);
        }
        return String.format(Locale.US, "%.1f", bytesPerSec / 1_000_000.0);
    }

    public static String unitLabel(boolean bits) {
        return bits ? "Mbps" : "MB/s";
    }

    /** "↓ 4.2 MB/s  ↑ 0.8 MB/s" — the persistent-notification line. */
    public static String line(double downBps, double upBps, boolean bits) {
        String u = unitLabel(bits);
        return "\u2193 " + value(downBps, bits) + " " + u
                + "   \u2191 " + value(upBps, bits) + " " + u;
    }
}
