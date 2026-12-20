# BadmintonLab (Wear OS + Android Companion)

Native Wear OS application in **Kotlin** and **Jetpack Compose for Wear OS**, engineered for the **Google Pixel Watch 3 (45 mm / Snapdragon W5 Gen 1 + Cortex-M33)** and Wear OS 5+ (`minSdk 30`, `targetSdk 35`).

## Modules
- **`:core-dsp`** — Pure Kotlin JVM signal-processing module with zero-allocation primitive ring buffers (`ImuRingBuffer`), canonical wrist coordinate transform with proper axial-vector mirroring (`CoordinateNormalizer`), and deterministic shot detector & swing speed physics engine (`BadmintonShotDetector`).
- **`:app`** — Wear OS Compose UI, Foreground Health Service (`BadmintonTrackingService`) with 200 Hz hardware FIFO batching, Health Services (`ExerciseClient`) HR integration, Room database persistence, DataStore calibration settings, non-blocking CSV logger (`RawImuCsvLogger`), Wear OS Data Layer (`DataClient` + `ChannelClient`) exporter, and Pixel Watch 3 hardware `ImuSensorProbe`.
- **`:mobile`** — Android phone companion app (Kotlin + Material 3 Compose) sharing `applicationId = "com.badminton.wear"` for automatic Wear OS Data Layer pairing. Receives completed sessions + all individual shots via `PhoneDataLayerListenerService` (`DataClient`) and raw IMU CSV files via `ChannelClient`, displays career stats, swing speed charts, FH/BH & plane breakdowns, fatigue indicators, per-shot telemetry, and CSV sharing.

## Install Companion Phone App (`:mobile`)
```powershell
adb install -r mobile\build\outputs\apk\debug\mobile-debug.apk
```
> Both `:app` (watch) and `:mobile` (phone) must be built with the same debug keystore and `applicationId` (`com.badminton.wear`) so Wear OS `DataClient` and `ChannelClient` sync automatically.

## Pixel Watch 3 Wireless ADB Workflow

Because Pixel Watch 3 does not support wired USB data, deploy and pull debug CSV files over Wireless ADB:

1. On Pixel Watch 3: **Settings → Developer options → Wireless debugging → Pair new device**.
2. Pair and connect from your workstation:
   ```powershell
   adb pair <watch-ip>:<pairing-port>
   adb connect <watch-ip>:<connect-port>
   ```
3. Install the debug APK:
   ```powershell
   adb install -r app\build\outputs\apk\debug\app-debug.apk
   ```
4. View the hardware IMU probe report (`minDelay`, `maximumRange`, `fifoMaxEventCount`) and exact CSV path in logcat:
   ```powershell
   adb logcat -s ImuSensorProbe RawImuCsvLogger BadmintonTrackingSvc DataLayerExporter
   ```
5. Pull a recorded raw IMU CSV file (or use the **Export Raw IMU CSV** button in Session Summary to send via Wear OS `ChannelClient`):
   ```powershell
   adb pull "/sdcard/Android/data/com.badminton.wear/files/imu_sessions/badminton_session_<id>.csv" ./
   ```
