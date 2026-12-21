# Changelog

All notable changes to **BadmintonLab** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.5.0] - 2026-12-21

### Added
- **Full Slovak Localization (`values-sk/strings.xml` + `values/strings.xml`):**
  - Localized the entire Wear OS app (`:app`): permissions, calibration & settings, crown elbow tip, active workout & break screen, 2-second hold unlock, post-match summary, fatigue labels, sync/export statuses, sensor hardware probe, and foreground workout notification.
  - Polished remaining Slovak labels across the Android phone companion app (`:mobile`).

## [0.4.0] - 2026-12-20

### Added
- **Physics Core v2 — Rigid-Body & Collision Precision Upgrade (`:core-dsp`):**
  - **Rotating-Frame Transport Integration (`dv_B/dt = a_lin,B - omega_B x v_B`)**: Exact Rodrigues finite rotation at every integration step eliminates centripetal acceleration (`omega^2 * R`) inflation of wrist linear speed during fast forearm rotation.
  - **Dynamic Swing-Onset Detection**: Automatically locates the true backswing-to-forward reversal (`v_wrist ≈ 0`) in `[-180 ms, -35 ms]` instead of integrating from a fixed `-90 ms` offset, plus jerk-refined contact timestamp localization.
  - **Zero-Phase (`filtfilt`) Butterworth Acceleration Smoothing (`ZeroPhaseFilter`)**: Forward-backward bilinear low-pass filter (`38 Hz`) suppresses 60–95 Hz loose-strap oscillation before velocity integration with zero phase lag.
  - **Plane-Adaptive Lever Arm & Elastic Shaft/Wrist Whip**: Updated impact un-cocking angle to biomechanical motion-capture values (`42°` overhead, `50°` drive, `46°` underhand) and added bounded angular-acceleration (`||d(omega)/dt||`) elastic whip transfer.
  - **Watch-Roll-Invariant Forehand/Backhand Projection**: Projects transverse angular velocity onto transverse gravity so `±30°` watch strap rotation around the forearm preserves exact FH/BH classification scores.
  - **3D World-Trajectory Elevation Angle & Collision Restitution Model**: Added `arcsin(v_head · g_hat / ||v_head||)` elevation trajectory classification (`SMASH` vs `CLEAR` vs `DROP`) and category- + speed-dependent stringbed trampoline shuttle speed estimation (`computeShuttleSpeedKmh`).
  - **Time-Varying Parabolic Clipping Arch & Directional Stillness Gate**: `PeakReconstructor.evaluateClippedArch` preserves phase offsets across staggered multi-axis saturation, and `GyroBiasEstimator` rejects 1 G pendulum arm swings via 3-axis directional spread gating.
  - Added `PhysicsCoreV2Test` JUnit 5 verification suite covering all new mathematical models.

## [0.3.0] - 2026-12-20

### Added
- **Heart Rate Curve, HR Recovery & Calories (`:core-dsp`, `:app`, `:mobile`):**
  - Added `HeartRateAnalyzer` (with JUnit 5 tests) computing avg/max/min BPM and 60-second **HR Recovery** across rest/water breaks.
  - Added `DataType.CALORIES_TOTAL` and periodic 5-second `HeartRateSampleEntity` recording in `BadmintonTrackingService`, Room `MIGRATION_3_4` on both Wear OS and Mobile databases, and full Data Layer sync.
  - Added `HeartRateChart` in `SessionDetailScreen` visualizing BPM over time with shaded amber water-break bands, max/avg HR, HR Recovery, and calories.
- **Long-Term Trends Tab (`:mobile`):**
  - Added bottom navigation bar (`Zápasy` / `Trendy`) with `ProgressScreen` displaying cumulative net play time, break time, calories, avg HR Recovery, and multi-session trend charts (Max/Avg swing speed, FH %, Avg BPM).
- **Shareable OLED Match Card (`:mobile`):**
  - Added `MatchCardGenerator` rendering a `1080x1350` OLED Bento PNG match summary card (speed, shots, FH/BH bar, rallies & breaks, HR/calories, mini speed sparkline) and sharing it via Android Share Sheet.
- **Full JSON History Backup & Restore (`:mobile`):**
  - Added `BackupManager` supporting SAF export (`CreateDocument` — Google Drive / local storage) and non-destructive merge restore (`OpenDocument`) for all sessions, shots, and heart rate samples.
- **Custom Adaptive Launcher Icons (`:app`, `:mobile`):**
  - Added custom vector adaptive icons (`ic_launcher`, `ic_launcher_round`) for both Wear OS and Android phone apps, eliminating the `MissingApplicationIcon` lint warning.

## [0.2.0] - 2026-12-20

### Added
- **Rest & Water Break Tracking (`:core-dsp`, `:app`, `:mobile`):**
  - Extended `RallyAnalyzer` to distinguish active rallies, short between-point pauses, and rest/water breaks (`≥ 45 s` inactivity or manual pauses), merging overlapping breaks without double-counting.
  - Added live auto-break & manual pause break tracking in `BadmintonTrackingService` and `ActiveWorkoutScreen`, Room `MIGRATION_2_3` for `breakCount`, `totalBreakSeconds`, and `activePlaySeconds`, Data Layer sync, and break breakdown display in Wear OS summary and Mobile detail screens.
  - Added JUnit 5 false-positive rejection test for drinking water from a bottle and placing it on the bench.
- **Iteration 1 — Online Gyroscope Zero-Bias Calibration & Strap-Quality Monitor (`:core-dsp`):**
  - Added zero-allocation `GyroBiasEstimator` detecting stationary wrist intervals (`||a|| ≈ g`, low angular rate) to continuously remove MEMS gyroscope drift without corrupting bias during active swings.
  - Added post-impact high-frequency ringing analysis computing `measurementQuality` (`[0.0, 1.0]`) to flag loose watch strap bounce.
- **Iteration 2 — True 3D Vector Kinematics & Quaternion Orientation (`:core-dsp`, `:app`):**
  - Replaced scalar `v_wrist + ω·r` with time-synchronized 3D vector kinematics `v_head(t) = ||v_wrist(t) + (ω(t) × r)||` using an anatomical wrist-cocked lever arm `r` in the canonical wrist frame (preserving exact left/right-hand mirror invariance).
  - Added `onRotationVector` (`Sensor.TYPE_GAME_ROTATION_VECTOR`) and a timestamped gravity ring buffer for lag-free per-sample gravity removal and exact impact-time plane classification.
- **Iteration 3 — Hardware Rail-Clipping Compensation & Sub-Sample Peak Reconstruction (`:core-dsp`, `:app`):**
  - Added `PeakReconstructor` with flat-top saturation plateau detection and blended quadratic/Gaussian curvature reconstruction for rail-clipped smash peaks, plus 3-point parabolic sub-sample interpolation for unclipped 200 Hz peaks.
  - Auto-populates `accelMaxRangeMs2` and `gyroMaxRangeRadPerSec` from hardware `Sensor.maximumRange` in `BadmintonTrackingService` and flags reconstructed shots via `wasSensorClipped`.
- **Iteration 4 — Jerk-Based Soft/Net Shot Detection, Granular Stroke Classification & Rally Analytics (`:core-dsp`):**
  - Added secondary 3D jerk (`||da/dt|| >= 1400 m/s³`) trigger path with automatic soft-to-power promotion to detect delicate drops and net shots below 5 G while preserving walking/clapping/pickup rejection.
  - Added `ShotCategory` (`SMASH`, `CLEAR`, `DROP`, `DRIVE`, `LIFT`, `NET`) classification and physics-adjusted shuttle speed model (`ShuttleType`: `FEATHER`/`NYLON` + `stringTensionLbs`).
  - Added `RallyAnalyzer` for rally segmentation, average/longest rally length, active play time, and rally tempo (shots/min).
- **Iteration 5 — End-to-End Wear OS & Phone Companion Integration (`:app`, `:mobile`):**
  - Upgraded Room databases (`BadmintonDatabase` & `MobileBadmintonDatabase`) from v1 to v2 with non-destructive `MIGRATION_1_2` for `shotCategory`, `measurementQuality`, and `wasSensorClipped`.
  - Added Shuttle Type and String Tension calibration controls on Wear OS, live `detailedLabel()` + calibration/strap/clipping badges on `ActiveWorkoutScreen`, and Rally Analytics + category telemetry + updated CSV export in `SessionDetailScreen`.

### Fixed
- Expanded `BadmintonShotDetector` ring buffers and scratch arrays from 64 samples (320 ms) to 256 samples (1.28 s at 200 Hz, zero-allocation), replaced the single pending-impact slot with a 64-slot zero-allocation FIFO candidate queue, and synchronized active orientation/linear-acceleration streams with a 900 ms FIFO catch-up timeout so full 750 ms Wear OS hardware FIFO batches never evict samples, drop shots after early bumps or rapid rallies, or classify against stale gravity regardless of sensor delivery order.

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
