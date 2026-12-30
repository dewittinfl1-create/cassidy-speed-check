package com.dewitt.cassidyspeed;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Address;
import android.location.Geocoder;
import android.location.Location;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import java.util.List;
import java.util.Locale;

/**
 * "Where and how was this test run" capture for the history entry:
 * the network (Wi-Fi + SSID when the system will tell us, or mobile)
 * and the location at test time.
 *
 * Location is strictly opt-in: it is read only when the user has
 * granted coarse or fine location permission. Without the grant the
 * entry simply says "Location off" and everything else still works.
 */
public final class CaptureInfo {

    private CaptureInfo() {}

    public static boolean hasLocationPermission(Context ctx) {
        return ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    /** "Wi-Fi · <ssid>", "Wi-Fi", "Mobile data", "No connection", … */
    public static String networkLabel(Context ctx) {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm == null) return "Unknown network";
            Network net = cm.getActiveNetwork();
            if (net == null) return "No connection";
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            if (caps == null) return "Unknown network";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                String ssid = ssid(ctx);
                return ssid != null ? "Wi-Fi · " + ssid : "Wi-Fi";
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                return "Mobile data";
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                return "Ethernet";
            }
            return "Unknown network";
        } catch (Exception e) {
            return "Unknown network";
        }
    }

    private static String ssid(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return null;
            String ssid = info.getSSID();
            if (ssid == null) return null;
            ssid = ssid.replace("\"", "").trim();
            // Android hides the SSID (returns this placeholder) when
            // location permission is off — treat that as unavailable.
            if (ssid.isEmpty() || "<unknown ssid>".equals(ssid)) return null;
            return ssid;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * "41.63123, -73.92386 · Poughkeepsie", coordinates alone when the
     * geocoder has no answer, "Location unavailable" when permission is
     * granted but no fix is on record, "Location off" when it isn't.
     * Blocking (geocoder) — call from a worker thread.
     */
    public static String locationLabel(Context ctx) {
        if (!hasLocationPermission(ctx)) return "Location off";
        try {
            LocationManager lm = ctx.getSystemService(LocationManager.class);
            if (lm == null) return "Location unavailable";
            Location best = null;
            for (String provider : lm.getProviders(true)) {
                try {
                    Location l = lm.getLastKnownLocation(provider);
                    if (l != null && (best == null || l.getTime() > best.getTime())) {
                        best = l;
                    }
                } catch (SecurityException ignored) {
                    // Provider not permitted; others may still be.
                }
            }
            if (best == null) return "Location unavailable";
            String coords = String.format(Locale.US, "%.5f, %.5f",
                    best.getLatitude(), best.getLongitude());
            try {
                Geocoder geocoder = new Geocoder(ctx, Locale.US);
                List<Address> found = geocoder.getFromLocation(
                        best.getLatitude(), best.getLongitude(), 1);
                if (found != null && !found.isEmpty()) {
                    Address a = found.get(0);
                    String place = a.getLocality();
                    if (place == null) place = a.getSubAdminArea();
                    if (place == null) place = a.getAdminArea();
                    if (place != null && !place.isEmpty()) {
                        return coords + " · " + place;
                    }
                }
            } catch (Exception ignored) {
                // Geocoder is best-effort; coordinates still stand.
            }
            return coords;
        } catch (Exception e) {
            return "Location unavailable";
        }
    }
}
