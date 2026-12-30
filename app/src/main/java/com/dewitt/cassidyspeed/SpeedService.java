package com.dewitt.cassidyspeed;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

/**
 * The live monitor: a foreground service whose persistent notification
 * shows the device's current download/upload rate, Ookla-style, updated
 * about once a second from TrafficStats total Rx/Tx byte deltas.
 *
 * Device-wide totals, no root, no VPN trickery — TrafficStats counts
 * every interface (mobile + Wi-Fi), which is exactly what Chris wants
 * to watch.
 *
 * The loop, and how it died before v1.7: the sampler was a Handler
 * Runnable on the main looper whose run() called updateNotification()
 * FIRST and re-posted itself only AFTER that call returned, with no
 * try/catch anywhere. updateNotification() touches TrafficStats,
 * SharedPreferences (RateFormat.useBits), PendingIntent and
 * NotificationManager.notify() — and the first time ANY of those threw
 * (one transient failure is all it takes), the exception escaped
 * run(), the re-post line never executed, and the loop was dead
 * forever while {@link #runningNow} stayed true: the notification
 * froze on its last values and the header kept saying "Running".
 * Chris saw exactly that on v1.1 and again on v1.6: live values for a
 * few seconds, then frozen for good.
 *
 * The v1.7 loop cannot die that way:
 *  - Every tick re-arms itself FIRST, before doing any work, and the
 *    work is wrapped in try/catch(Throwable) — no single bad tick can
 *    break the chain. (MainActivity's readout loop got this hardening
 *    in v1.3; the service's loop, the one that actually matters, had
 *    not.)
 *  - A watchdog Runnable re-arms itself the same way every ~15 s and
 *    checks the loop's heartbeat: if no tick has run for over
 *    {@link #STALL_MS}, it resets the byte baselines and restarts the
 *    sampler chain cleanly.
 *  - The loop records two timestamps the UI can read —
 *    {@link #lastTickAtMs()} (the chain is alive) and
 *    {@link #lastUpdateAtMs()} (a notification update actually
 *    landed) — so the header can say "Stalled" when the monitor is
 *    running but its numbers have stopped moving, instead of lying
 *    "Running" over a frozen notification.
 *
 * Staying alive (v1.2): the service is START_STICKY, and onTaskRemoved
 * restarts it (directly, plus an AlarmManager nudge in case the
 * process is already gone) whenever the user still wants the monitor
 * on — so swiping the app away or hitting "Close all" does not kill
 * the notification Chris asked to have at all times. Samsung's battery
 * management can still stop the process outright; the app asks for
 * the battery-optimization exemption and the UI reports the service's
 * real state via {@link #isRunning()} / {@link #isStalled()} so a
 * silent death is visible, not hidden.
 */
public class SpeedService extends Service {

    public static final String ACTION_START = "com.dewitt.cassidyspeed.action.START";
    public static final String ACTION_STOP = "com.dewitt.cassidyspeed.action.STOP";

    private static final String CHANNEL_ID = "speed_monitor";
    private static final int NOTIFICATION_ID = 1001;
    private static final long TICK_MS = 1000;
    private static final long WATCHDOG_MS = 15_000;
    /** No successful notification update for this long = stalled. */
    private static final long STALL_MS = 5_000;
    private static final int RESTART_REQUEST_CODE = 2002;

    /**
     * The service's own running flag, read by MainActivity so the UI
     * can show Running / Stopped truthfully. Set when the monitor loop
     * actually starts, cleared on stop and on destroy — if Samsung's
     * battery management kills the process, the flag dies with it and
     * the next launch sees "Stopped", not a stale "ON".
     */
    private static volatile boolean runningNow;

    /**
     * Loop heartbeat (elapsedRealtime): when the sampler tick last
     * RAN, and when a notification update last SUCCEEDED. Read by the
     * watchdog (heartbeat) and by MainActivity's header (update time),
     * so a frozen notification is reported as stalled, never hidden
     * behind a stale "Running". Zero = not started yet.
     */
    private static volatile long lastTickAtMs;
    private static volatile long lastUpdateAtMs;

    public static boolean isRunning() {
        return runningNow;
    }

    public static long lastTickAtMs() {
        return lastTickAtMs;
    }

    public static long lastUpdateAtMs() {
        return lastUpdateAtMs;
    }

    /**
     * True when the service believes it is running but no
     * notification update has landed for over {@link #STALL_MS} —
     * the frozen-numbers state Chris reported. The header must say
     * this out loud instead of "Running".
     */
    public static boolean isStalled() {
        if (!runningNow) return false;
        long last = lastUpdateAtMs;
        if (last <= 0) return false; // still inside the start-up grace
        return SystemClock.elapsedRealtime() - last > STALL_MS;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private NotificationManager nm;
    private boolean running;
    private long lastRx = -1;
    private long lastTx = -1;
    private long lastAtMs;

    // v1.8 display smoothing: the notification paints the mean of
    // the last ~3 s of per-second samples (RateSmoother), not the
    // raw 1 s delta — a single burst second could spike the shade
    // to ~800 Mbps on a link whose sustained speed is ~500–600,
    // which read as the app over-reporting next to Ookla. Same
    // smoothing as the main screen, so shade and app agree. The
    // underlying 1 s sampling is unchanged, and the smoothers reset
    // wherever the byte baselines reset, so a restart never paints
    // a stale spike.
    private final RateSmoother downSmooth = new RateSmoother(3);
    private final RateSmoother upSmooth = new RateSmoother(3);

    /**
     * The sampler. Self-perpetuating (v1.7): the next tick is posted
     * BEFORE any work happens, and the work itself is guarded, so an
     * exception in one tick can never end the chain — the exact
     * failure that froze the notification in v1.6 and earlier.
     */
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            // Re-arm first: whatever happens below, the chain lives.
            handler.postDelayed(this, TICK_MS);
            lastTickAtMs = SystemClock.elapsedRealtime();
            try {
                updateNotification();
                lastUpdateAtMs = SystemClock.elapsedRealtime();
            } catch (Throwable ignored) {
                // A failed update costs one tick's numbers, never the
                // loop. lastUpdateAtMs stays where it was, so if the
                // failures persist the header reports "Stalled" and
                // the watchdog keeps the chain honest.
            }
        }
    };

    /**
     * The watchdog (v1.7): wakes every ~15 s, re-arms itself first
     * (same rule as the sampler), and verifies the sampler's
     * heartbeat. If no tick has run for over {@link #STALL_MS}, the
     * chain is presumed broken: drop any queued copy, reset the byte
     * baselines so the restarted sampler doesn't paint a bogus spike,
     * and post a fresh tick.
     */
    private final Runnable watchdog = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            handler.postDelayed(this, WATCHDOG_MS);
            try {
                long now = SystemClock.elapsedRealtime();
                if (now - lastTickAtMs > STALL_MS) {
                    handler.removeCallbacks(tick);
                    resetBaseline();
                    lastTickAtMs = now;
                    handler.post(tick);
                }
            } catch (Throwable ignored) {
                // The watchdog never dies by its own hand either.
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Live speed monitor", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Persistent notification showing the current download and upload rate.");
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopMonitor();
            return START_NOT_STICKY;
        }
        if (!running) {
            running = true;
            runningNow = true;
            resetBaseline();
            long now = SystemClock.elapsedRealtime();
            // Start-up grace: the stall check measures from here, so
            // the first seconds of a fresh start never read "Stalled".
            lastTickAtMs = now;
            lastUpdateAtMs = now;
            startForeground(NOTIFICATION_ID, buildNotification(0, 0),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            // Arm both chains from a clean slate: remove first so a
            // START_STICKY redelivery (or an alarm restart landing on a
            // live process) can never stack a duplicate loop.
            handler.removeCallbacks(tick);
            handler.removeCallbacks(watchdog);
            handler.postDelayed(tick, TICK_MS);
            handler.postDelayed(watchdog, WATCHDOG_MS);
        }
        return START_STICKY;
    }

    private void resetBaseline() {
        lastRx = TrafficStats.getTotalRxBytes();
        lastTx = TrafficStats.getTotalTxBytes();
        lastAtMs = SystemClock.elapsedRealtime();
        downSmooth.reset();
        upSmooth.reset();
    }

    private void stopMonitor() {
        running = false;
        runningNow = false;
        lastUpdateAtMs = 0;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(watchdog);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    /**
     * The task was swiped away (recents / "Close all"). The monitor is
     * a user-requested always-on display, so if the user still wants
     * it on, bring it straight back: an immediate restart attempt
     * while this process is still alive, plus an AlarmManager restart
     * a couple of seconds out in case the process is reaped first.
     * If the user turned the switch off, stay dead — their word rules.
     */
    @Override
    public void onTaskRemoved(Intent rootIntent) {
        if (RateFormat.serviceWanted(this)) {
            Intent restart = new Intent(this, SpeedService.class)
                    .setAction(ACTION_START);
            try {
                startForegroundService(restart);
            } catch (Exception ignored) {
                // Background-start limits can refuse this on some
                // builds; the alarm below is the second chance.
            }
            try {
                PendingIntent pi = PendingIntent.getForegroundService(
                        this, RESTART_REQUEST_CODE, restart,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                AlarmManager am = getSystemService(AlarmManager.class);
                if (am != null) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                            SystemClock.elapsedRealtime() + 2000, pi);
                }
            } catch (Exception ignored) {
                // Best effort only; START_STICKY is the third net.
            }
        }
        super.onTaskRemoved(rootIntent);
    }

    private void updateNotification() {
        long rx = TrafficStats.getTotalRxBytes();
        long tx = TrafficStats.getTotalTxBytes();
        long now = SystemClock.elapsedRealtime();
        double down = 0, up = 0;
        if (rx != TrafficStats.UNSUPPORTED && tx != TrafficStats.UNSUPPORTED
                && lastRx >= 0 && rx >= lastRx && tx >= lastTx && now > lastAtMs) {
            double secs = (now - lastAtMs) / 1000.0;
            down = (rx - lastRx) / secs;
            up = (tx - lastTx) / secs;
        }
        if (rx != TrafficStats.UNSUPPORTED) {
            lastRx = rx;
            lastTx = tx;
            lastAtMs = now;
        }
        nm.notify(NOTIFICATION_ID,
                buildNotification(downSmooth.add(down), upSmooth.add(up)));
    }

    private Notification buildNotification(double downBps, double upBps) {
        boolean bits = RateFormat.useBits(this);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class)
                        .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_speed)
                .setContentTitle(RateFormat.line(downBps, upBps, bits))
                .setContentText("Cassidy Speed Check \u00b7 live traffic")
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build();
    }

    @Override
    public void onDestroy() {
        running = false;
        runningNow = false;
        lastUpdateAtMs = 0;
        handler.removeCallbacks(tick);
        handler.removeCallbacks(watchdog);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
