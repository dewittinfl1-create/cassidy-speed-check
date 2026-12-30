# Cassidy Speed Check

**Your live internet speed, always in the notification shade — plus an
honest speed test.** Android's built-in meter hides in settings and speaks
kilobytes; Cassidy Speed Check shows your real download and upload rate
about once a second, in MB/s or Mbps, your choice.

Built by [DeWitt Digital & Creative Services](https://github.com/dewittinfl1-create).

## What it does

- **Live notification** — a quiet, persistent notification with your
  current download/upload rate, measured from the device-wide traffic
  counters. No root, no VPN tricks. Turn it off any time; it's the only
  part of the app that uses any battery while the app is closed.
- **Speed test** — full test, download-only, or upload-only against
  Cloudflare's public speed-test endpoints, Ookla-style: parallel streams
  over a fixed window, ramp-up excluded, so the number reflects sustained
  throughput rather than a burst.
- **History** — every run recorded on-device only (newest first, capped at
  100): date/time, test type, download, upload, ping, and network type.
  One tap clears it.

## Honest numbers

The live meter shows what your phone is actually moving right now — during
video playback that means load bursts and near-zero while buffered, which
is the truth, not a bug. The speed test reports sustained rates, and ping
is measured against the test endpoint, so treat it as a rough guide rather
than a gaming-grade latency figure.

## Privacy

- Test traffic goes to Cloudflare's public endpoints; nothing else leaves
  the phone.
- History never leaves the device. No account, no ads, no tracking, no
  analytics.

## Requirements

- Android 12 (API 31) or newer.

## Building

Framework-only Java — no Gradle, no AndroidX, no third-party dependencies.
`manual-build/build.sh` builds and signs with your own keystore supplied
through environment variables (`ANDROID_SDK`, `KS_FILE`, `KS_PASS`,
`KS_ALIAS`).

## License

Apache License 2.0 — see [LICENSE](LICENSE).
