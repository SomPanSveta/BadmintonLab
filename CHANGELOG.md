# Changelog

All notable changes to **BadmintonLab** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.0] - 2026-12-20

### Added
- **`:core-dsp` (Pure Kotlin JVM DSP Engine):**
  - `CoordinateNormalizer` with canonical wrist coordinate frame and proper axial-vector (`det(M) = -1`) mirroring for right-handed and left-handed players across both crown orientations.
  - Zero-allocation `ImuRingBuffer` (primitive `LongArray`/`FloatArray`, 64-sample sliding window at 200 Hz).
  - `BadmintonShotDetector` with deterministic impact trigger (`≥ 5.0 G` + gyroscope spike + pre-swing energy), 380 ms refractory cooldown, Forehand/Backhand + Overhead/Drive/Underhand classification, and `v_head = v_wrist + (omega * r)` swing speed calculation (plus `1.65×` shuttle speed estimate).
  - Full JUnit 5 test suite (`CoordinateNormalizerTest`, `BadmintonShotDetectorTest`).
- **`:app` (Wear OS Application — minSdk 30, targetSdk 35, Pixel Watch 3 optimized):**
  - `BadmintonTrackingService` (`FOREGROUND_SERVICE_TYPE_HEALTH`) with 200 Hz IMU sampling and 750 ms hardware FIFO batching (`fifoMaxEventCount` fallback handling), Health Services `ExerciseClient` heart rate & active duration, Room persistence, and new-max-speed haptics.
  - `RawImuCsvLogger` non-blocking buffered CSV recorder (`Dispatchers.IO`) and `DataLayerExporter` (`DataClient` session sync + `ChannelClient` raw CSV transfer + Wireless ADB pull path logging).
  - `ImuSensorProbe` diagnostic screen reporting `minDelay`, max Hz, `maximumRange`, `resolution`, and `fifoMaxEventCount`.
  - Compose for Wear OS UI: pure black (`#000000`) LTPO AMOLED theme, `AmbientLifecycleObserver` 1 Hz AOD workout screen, 2-second hold Touch Lock, DataStore onboarding/calibration with Wear OS 7 elbow-facing crown tip, and post-session summary with Fatigue Indicator.
- **`:mobile` (Android Phone Companion Application — Material 3 Compose):**
  - `PhoneDataLayerListenerService` (`WearableListenerService`) automatically receiving synced sessions, individual shot telemetry, and raw IMU CSV files from Wear OS.
  - Local Room database (`MobileBadmintonDatabase`) and `WatchSyncManager` for manual sync and watch connection status.
  - Dashboard with career stats, match history, demo match generator, match detail view with interactive Canvas swing speed timeline chart, FH/BH & plane breakdowns, fatigue indicator, filterable per-shot telemetry list, and CSV sharing via `FileProvider`.
- **CI/CD & GitHub Releases (`.github/workflows/release-apk.yml`):**
  - Automated tag-triggered (`v*`) build, JUnit 5 DSP test verification, unified phone + Wear OS APK/AAB signing, and GitHub Release publishing with changelog extraction.
