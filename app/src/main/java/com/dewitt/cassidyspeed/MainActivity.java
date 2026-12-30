package com.dewitt.cassidyspeed;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.TrafficStats;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Cassidy Speed Check: one big live readout, one honest speed test,
 * and the switch for the persistent speed notification.
 *
 * The live readout samples the same TrafficStats totals the service
 * uses, once a second while the screen is open, so what Chris sees in
 * the app and in the shade always agree.
 */
public class MainActivity extends Activity {

    private static final int REQ_NOTIFICATIONS = 51;
    private static final int REQ_LOCATION = 52;
    private static final long TICK_MS = 1000;

    private TextView downView;
    private TextView upView;
    private TextView unitView;
    private TextView statusView;
    private TextView resultView;
    private TextView detailsView;
    private Button testButton;
    private Button downOnlyButton;
    private Button upOnlyButton;
    private Button stopButton;
    private Button historyButton;
    private Button batteryButton;
    private TextView batteryHint;
    private Switch serviceSwitch;
    private RadioGroup unitGroup;
    private boolean syncingUi;
    private boolean locationAskedThisSession;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService testExecutor = Executors.newSingleThreadExecutor();
    private boolean testRunning;
    /** Cancellation handle + sequence number of the current run (v1.3). */
    private SpeedTest.Cancel activeCancel;
    private int runSeq;
    /** Last time the test needle painted the big numbers (v1.3 watchdog). */
    private long lastNeedleMs;

    private long lastRx = -1;
    private long lastTx = -1;
    private long lastAtMs;

    // v1.8 display smoothing: the live numbers paint a rolling mean
    // of the last ~3 s of 1 s samples, not the raw per-second delta —
    // a single burst second could spike the needle to ~800 Mbps on a
    // link whose sustained speed (Ookla's number) is ~500–600, which
    // read as inaccuracy. The stored "shown" values are also what
    // the unit toggle re-renders from: a toggle re-converts the
    // numbers already on screen instead of re-measuring.
    private final RateSmoother liveDownSmooth = new RateSmoother(3);
    private final RateSmoother liveUpSmooth = new RateSmoother(3);
    private double lastDownShown;
    private double lastUpShown;
    /** The last completed result, kept so the unit toggle can re-render its text in the new unit. */
    private SpeedTest.Result lastResult;
    /** Test-needle smoothing: mean of the last ~3 s of 250 ms phase samples (display only). */
    private final RateSmoother needleSmooth = new RateSmoother(12);
    private String needlePhase;
    private double needleShown;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                sample();
            } catch (Exception ignored) {
                // One bad tick must never kill the live readout loop:
                // the repost below is unconditional.
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        downView = findViewById(R.id.down_value);
        upView = findViewById(R.id.up_value);
        unitView = findViewById(R.id.unit_label);
        statusView = findViewById(R.id.status_line);
        resultView = findViewById(R.id.test_result);
        detailsView = findViewById(R.id.test_details);
        testButton = findViewById(R.id.test_button);
        downOnlyButton = findViewById(R.id.down_only_button);
        upOnlyButton = findViewById(R.id.up_only_button);
        stopButton = findViewById(R.id.stop_button);
        historyButton = findViewById(R.id.history_button);
        batteryButton = findViewById(R.id.battery_button);
        batteryHint = findViewById(R.id.battery_hint);
        serviceSwitch = findViewById(R.id.service_switch);
        unitGroup = findViewById(R.id.unit_group);

        boolean bits = RateFormat.useBits(this);
        unitGroup.check(bits ? R.id.unit_mbps : R.id.unit_mbs);
        unitGroup.setOnCheckedChangeListener((group, checkedId) -> {
            RateFormat.setUseBits(this, checkedId == R.id.unit_mbps);
            paintUnits();
        });

        serviceSwitch.setChecked(RateFormat.serviceWanted(this));
        serviceSwitch.setOnCheckedChangeListener((button, isChecked) -> {
            if (syncingUi) return;
            RateFormat.setServiceWanted(this, isChecked);
            if (isChecked) {
                ensureNotificationsThenStart();
            } else {
                stopService(new Intent(this, SpeedService.class)
                        .setAction(SpeedService.ACTION_STOP));
            }
            paintStatus();
        });

        testButton.setOnClickListener(v -> runTest(SpeedTest.Kind.FULL));
        downOnlyButton.setOnClickListener(v -> runTest(SpeedTest.Kind.DOWNLOAD_ONLY));
        upOnlyButton.setOnClickListener(v -> runTest(SpeedTest.Kind.UPLOAD_ONLY));
        stopButton.setOnClickListener(v -> {
            SpeedTest.Cancel c = activeCancel;
            if (c == null) return;
            // Disable first so a double-tap can't queue a second stop;
            // cancel() itself is idempotent — it sets a flag and
            // disconnects the run's live streams.
            stopButton.setEnabled(false);
            stopButton.setText("Stopping\u2026");
            resultView.setText("Stopping\u2026");
            c.cancel();
        });
        historyButton.setOnClickListener(v ->
                startActivity(new Intent(this, HistoryActivity.class)));

        // Battery exemption (v1.2): Samsung's battery management
        // sleeps background apps hard, and a slept monitor is a dead
        // notification. The button fires the system's own exemption
        // dialog for this package; nothing is changed without the
        // user's tap on that system screen.
        batteryButton.setOnClickListener(v -> {
            try {
                startActivity(new Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                // A few builds hide that screen; fall back to the
                // app's system page, where Battery lives one tap in.
                startActivity(new Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            }
        });

        paintUnits();
        paintStatus();
        paintBattery();

        // First launch: ask for the notification permission, then start
        // the monitor — the notification IS the product.
        if (RateFormat.serviceWanted(this)) {
            ensureNotificationsThenStart();
        }

        // Location is used only to stamp history entries with where a
        // test ran. Ask once here when no other permission dialog is in
        // flight; runTest() also offers it. Denied is fine — history
        // entries then just say "Location off".
        if (!CaptureInfo.hasLocationPermission(this)
                && (Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED)) {
            askLocationOnce();
        }
    }

    private void askLocationOnce() {
        if (locationAskedThisSession) return;
        locationAskedThisSession = true;
        requestPermissions(new String[]{
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOCATION);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // The in-app live sampler is the activity's own: it starts
        // here, stops in onPause, and owes nothing to the notification
        // service or to any test. removeCallbacks first so a resume
        // can never stack a second loop on top of the first.
        lastRx = TrafficStats.getTotalRxBytes();
        lastTx = TrafficStats.getTotalTxBytes();
        lastAtMs = SystemClock.elapsedRealtime();
        // Fresh smoothing window on resume, matching the fresh
        // baselines: no stale average from before the pause.
        liveDownSmooth.reset();
        liveUpSmooth.reset();
        handler.removeCallbacks(tick);
        handler.post(tick);
        paintStatus();
        paintBattery();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (activeCancel != null) activeCancel.cancel();
        testExecutor.shutdownNow();
        super.onDestroy();
    }

    // ---- live readout -------------------------------------------------

    private void sample() {
        long rx = TrafficStats.getTotalRxBytes();
        long tx = TrafficStats.getTotalTxBytes();
        long now = SystemClock.elapsedRealtime();
        if (rx == TrafficStats.UNSUPPORTED || tx == TrafficStats.UNSUPPORTED) {
            statusView.setText("This device doesn't report traffic totals, so the live rate can't be read.");
            return;
        }
        double down = 0, up = 0;
        if (lastRx >= 0 && rx >= lastRx && tx >= lastTx && now > lastAtMs) {
            double secs = (now - lastAtMs) / 1000.0;
            down = (rx - lastRx) / secs;
            up = (tx - lastTx) / secs;
        }
        lastRx = rx;
        lastTx = tx;
        lastAtMs = now;
        // v1.7: keep the service-state header as fresh as the
        // numbers — it repaints once a second from here, so a stall
        // in the notification loop shows up as "Stalled" within
        // seconds instead of waiting for the next resume.
        paintStatus();
        // Feed the smoothing window even while a test's needle owns
        // the display, so the average is warm when the run ends.
        lastDownShown = liveDownSmooth.add(down);
        lastUpShown = liveUpSmooth.add(up);
        // While a test runs, its own 250 ms needle owns the big
        // numbers. This sampler is the fallback: if the needle has
        // been quiet for a beat, paint the device delta instead (it
        // includes the test's own traffic, plus every other app's),
        // so the readout can never sit frozen during a run either.
        if (testRunning && now - lastNeedleMs < 700) {
            return;
        }
        boolean bits = RateFormat.useBits(this);
        downView.setText(RateFormat.value(lastDownShown, bits));
        upView.setText(RateFormat.value(lastUpShown, bits));
    }

    private void paintUnits() {
        boolean bits = RateFormat.useBits(this);
        unitView.setText(RateFormat.unitLabel(bits));
        if (testRunning) {
            // The needle and the progress line repaint themselves
            // 4x a second and read the preference fresh each time —
            // they pick the new unit up within a beat on their own.
            return;
        }
        // Re-render, don't re-measure (v1.8): the live numbers are
        // re-converted from the rates already on screen, and the
        // last result's text is re-rendered from its stored raw
        // values, so flipping the toggle visibly converts everything
        // — before, the result text was a fixed dual-unit string the
        // toggle never touched.
        downView.setText(RateFormat.value(lastDownShown, bits));
        upView.setText(RateFormat.value(lastUpShown, bits));
        if (lastResult != null) {
            resultView.setText(lastResult.describe(bits));
        }
    }

    /**
     * The header tells the truth about the service itself (v1.2):
     * Running / Stopped comes from the service's own running flag,
     * not from the switch position. If Samsung's battery management
     * killed the monitor silently, the next open says "Stopped"
     * plainly — and flipping the switch off and on restarts it.
     *
     * v1.7 adds the third state the old header hid: Stalled. Before,
     * the service's loop could die on a single bad tick while its
     * running flag stayed true, so this line said "Running" over a
     * notification whose numbers had frozen minutes ago. Now the
     * service timestamps its last successful update, and if that is
     * more than a few seconds old this line says so. paintStatus()
     * is re-run every second by the sampler below while the app is
     * open, so the state on screen is never more than a tick stale.
     */
    private void paintStatus() {
        if (!RateFormat.serviceWanted(this)) {
            statusView.setText("Live notification: Stopped \u00b7 turn the switch on "
                    + "to keep your speed in the shade at all times.");
            return;
        }
        if (SpeedService.isRunning()) {
            if (SpeedService.isStalled()) {
                statusView.setText("Live notification: Stalled \u2014 it stopped updating "
                        + "a few seconds ago. Flip the switch off and back on to restart it.");
            } else if (isConnected()) {
                statusView.setText("Live notification: Running \u00b7 pull down the shade to see your speed at all times.");
            } else {
                statusView.setText("Live notification: Running \u00b7 no connection right now.");
            }
        } else {
            statusView.setText("Live notification: Stopped \u2014 the system put it "
                    + "to sleep. Flip the switch off and back on to restart it.");
        }
    }

    /**
     * Battery exemption state (v1.2). When the app is not exempt from
     * battery optimization, show the button that opens the system's
     * exemption dialog; either way, keep the manual Unrestricted hint
     * on screen, since Samsung's own battery menu can still sleep the
     * app even with the system exemption granted.
     */
    private void paintBattery() {
        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null
                && pm.isIgnoringBatteryOptimizations(getPackageName());
        batteryButton.setVisibility(exempt ? View.GONE : View.VISIBLE);
        batteryHint.setText(exempt
                ? "Background running is allowed, so Android leaves the monitor alone. "
                + "If the notification still stops, also set Battery \u2192 Unrestricted "
                + "for Cassidy Speed Check in Settings \u2192 Apps."
                : "If the notification still stops, set Battery \u2192 Unrestricted "
                + "for Cassidy Speed Check in Settings \u2192 Apps.");
    }

    @SuppressWarnings("deprecation")
    private boolean isConnected() {
        ConnectivityManager cm = getSystemService(ConnectivityManager.class);
        if (cm == null) return true;
        NetworkInfo ni = cm.getActiveNetworkInfo();
        return ni != null && ni.isConnected();
    }

    // ---- notification permission + service start ----------------------

    private void ensureNotificationsThenStart() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQ_NOTIFICATIONS);
            // onRequestPermissionsResult starts the service either way:
            // granted -> it can post; denied -> it still runs, the user
            // can re-grant from system Settings, and the switch stays
            // truthful about what they asked for.
            return;
        }
        startServiceNow();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS && RateFormat.serviceWanted(this)) {
            startServiceNow();
        }
    }

    private void startServiceNow() {
        Intent i = new Intent(this, SpeedService.class).setAction(SpeedService.ACTION_START);
        startForegroundService(i);
    }

    // ---- speed test ---------------------------------------------------

    private void runTest(SpeedTest.Kind kind) {
        if (testRunning) return;
        if (!isConnected()) {
            resultView.setText("No connection right now \u2014 check the radio and try again.");
            return;
        }
        // Offer location once per session at test time too; the test
        // runs either way, and a denial just stamps "Location off".
        if (!CaptureInfo.hasLocationPermission(this)) {
            askLocationOnce();
        }
        testRunning = true;
        final int seq = ++runSeq;
        final SpeedTest.Cancel cancel = new SpeedTest.Cancel();
        activeCancel = cancel;
        lastNeedleMs = 0;
        // A new run retires the previous result (its text is about
        // to be replaced by live progress) and starts the needle's
        // smoothing window fresh.
        lastResult = null;
        needleSmooth.reset();
        needlePhase = null;
        needleShown = 0;
        setTestButtonsEnabled(false);
        stopButton.setText("Stop Test");
        stopButton.setEnabled(true);
        stopButton.setVisibility(View.VISIBLE);
        resultView.setText("Testing\u2026");
        detailsView.setText("");
        testExecutor.execute(() -> {
            try {
                SpeedTest.Result r = SpeedTest.run(kind, new SpeedTest.Progress() {
                    @Override
                    public void onPhase(String phase) {
                        runOnUiThread(() -> {
                            if (seq == runSeq) resultView.setText(phase);
                        });
                    }

                    @Override
                    public void onLive(String phase, double bps) {
                        // The needle moves: feed the live phase rate
                        // into the big readout as samples arrive —
                        // smoothed (v1.8) over the last ~3 s of
                        // samples, so the number Chris watches is the
                        // phase's sustained rate, not the latest
                        // 250 ms burst. Display only: the result math
                        // never sees these values.
                        runOnUiThread(() -> {
                            if (seq != runSeq) return;
                            lastNeedleMs = SystemClock.elapsedRealtime();
                            if (!phase.equals(needlePhase)) {
                                needlePhase = phase;
                                needleSmooth.reset();
                            }
                            needleShown = needleSmooth.add(bps);
                            boolean bits = RateFormat.useBits(MainActivity.this);
                            if (phase.startsWith("Download")) {
                                downView.setText(RateFormat.value(needleShown, bits));
                            } else if (phase.startsWith("Upload")) {
                                upView.setText(RateFormat.value(needleShown, bits));
                            }
                        });
                    }

                    @Override
                    public void onTick(String phase, long elapsedMs, long windowMs, double bps) {
                        // Live progress in the result line — phase,
                        // elapsed seconds, current rate — so every
                        // test type visibly breathes while it runs,
                        // not just the full test.
                        runOnUiThread(() -> {
                            if (seq != runSeq) return;
                            boolean bits = RateFormat.useBits(MainActivity.this);
                            String arrow = phase.startsWith("Upload") ? "\u2191" : "\u2193";
                            // Same smoothed needle value onLive just
                            // painted (onTick fires right after onLive
                            // with the same sample) — the progress line
                            // and the big number always agree.
                            double shown = phase.equals(needlePhase) ? needleShown : bps;
                            resultView.setText(String.format(Locale.US,
                                    "%s %.1fs \u00b7 %s %s %s",
                                    phase, elapsedMs / 1000.0, arrow,
                                    RateFormat.value(shown, bits),
                                    RateFormat.unitLabel(bits)));
                        });
                    }
                }, cancel);
                // A stop that lands any time before the result is
                // recorded discards the run entirely: no final result
                // painted, no history entry. Completion only "wins"
                // once the entry below is written.
                if (cancel.isCancelled()) throw new SpeedTest.CancelledException();
                // Captured AFTER the test, on this worker thread. The
                // geocoder can block for seconds; in v1.1/v1.2 this ran
                // BEFORE the test, which is why Download Only / Upload
                // Only sat at "Testing…" looking dead before anything
                // moved. The stamp still describes this run — it is
                // taken the moment the run ends.
                String network = CaptureInfo.networkLabel(this);
                String location = CaptureInfo.locationLabel(this);
                if (cancel.isCancelled()) throw new SpeedTest.CancelledException();
                TestHistory.add(this, new TestHistory.Entry(
                        System.currentTimeMillis(), kind.label,
                        r.downBps, r.upBps, r.pingMs, network, location,
                        r.downSource != null ? r.downSource : ""));
                runOnUiThread(() -> {
                    if (seq != runSeq) return;
                    lastResult = r;
                    resultView.setText(r.describe(RateFormat.useBits(MainActivity.this)));
                    detailsView.setText(downloadDetails(r));
                    finishTest();
                });
            } catch (SpeedTest.CancelledException e) {
                runOnUiThread(() -> {
                    if (seq != runSeq) return;
                    resultView.setText("Test stopped.");
                    detailsView.setText("");
                    finishTest();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (seq != runSeq) return;
                    // v1.5 diagnostics: SpeedTest.Failure carries the
                    // first real error the run saw (HTTP code or
                    // exception). Show it in the failure message AND
                    // keep it on screen in the Details line — never
                    // let a failure be silent about its cause again.
                    String detail = null;
                    String phase = null;
                    if (e instanceof SpeedTest.Failure) {
                        detail = ((SpeedTest.Failure) e).detail;
                        phase = ((SpeedTest.Failure) e).phase;
                    }
                    if (detail != null && !detail.isEmpty()) {
                        resultView.setText("The test couldn't finish \u2014 "
                                + detail + ". Try again in a moment.");
                        detailsView.setText("Details: "
                                + (phase != null ? phase + " phase \u00b7 " : "")
                                + detail);
                    } else {
                        resultView.setText("The test couldn't finish \u2014 the connection "
                                + "dropped or the test server didn't answer. Try again in a moment.");
                        detailsView.setText("Details: " + e.getClass().getSimpleName()
                                + (e.getMessage() != null ? ": " + e.getMessage() : ""));
                    }
                    finishTest();
                });
            }
        });
    }

    /**
     * The Details line after a successful run (v1.6): which source
     * served the download, and — when Cloudflare throttled us on the
     * way — how many 429s it took to get there. Empty when the run
     * had no download phase.
     */
    private static String downloadDetails(SpeedTest.Result r) {
        if (r.downSource == null) return "";
        if (SpeedTest.SOURCE_FALLBACK.equals(r.downSource)) {
            return "Details: Cloudflare 429 \u00d7" + r.down429 + " \u2192 fallback used";
        }
        if (r.down429 > 0) {
            return "Details: Download via Cloudflare \u00b7 429 \u00d7" + r.down429 + " (recovered)";
        }
        return "Details: Download via Cloudflare";
    }

    private void setTestButtonsEnabled(boolean enabled) {
        testButton.setEnabled(enabled);
        downOnlyButton.setEnabled(enabled);
        upOnlyButton.setEnabled(enabled);
    }

    private void finishTest() {
        testRunning = false;
        activeCancel = null;
        stopButton.setVisibility(View.GONE);
        stopButton.setText("Stop Test");
        stopButton.setEnabled(true);
        setTestButtonsEnabled(true);
    }
}
