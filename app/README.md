# `:app` — GameSpace Android Application

Privileged Android application (`com.ireddragonicy.gamespace`, `minSdk 34`, `compileSdk/targetSdk 36`) ported from AOSP system-UID builds to standalone Gradle + Magisk deployment.

## Architecture Highlights

- **DI (`Hilt` 2.57.2 + KAPT):** Standard `@HiltAndroidApp` / `@AndroidEntryPoint` / `@HiltViewModel` wiring with `kotlin-metadata-jvm:2.3.0` override for Kotlin 2.3.0.
- **Root & Compat Layer (`root/`):**
  - `RootShell`: Persistent `su` shell for zero-fork sysfs I/O, `setprop`/`resetprop`, `settings`, and `gamespace_touch`.
  - `GameSpacePrefs`: `SharedPreferences` (`gamespace_store`) backing all custom GameSpace/MiThermal keys (avoiding `SettingsProvider` system-UID crashes) with live listeners and `/data/adb/gamespace/config.json` export.
  - `FrameworkCompat`: Reflection bridge (paired with `HiddenApiBypass`) for hidden methods on public SDK classes (`WindowManager.registerTaskFpsCallback`, `Display.getBrightnessInfo`, `GameManager` downscale, `ActivityOptions.setLaunchWindowingMode`, `BackgroundBlurDrawable`, `InputManager`, `Process`, `AudioManager`).
- **Foreground Game Monitoring (`gamebar/GameSpaceService`):** Persistent `specialUse` foreground service combining `IProcessObserver` with a 1.5 s fallback poller (`ActivityManager` → `UsageStatsManager` → `dumpsys activity`).
- **Thermal, Charging & Perf (`thermal/`):**
  - `DeviceProfile` / `ThermalNodes` / `KernelNodeIO`: Dynamic cluster & thermal-zone probing with SM8550 (`sheng`) fallbacks and `qcom-battery/charging_suspend_battery` bypass resolution.
  - `ThermalController`: Drives `mi_thermald` `sconfig`, bypass charging, charge-current limits, HBM/DC dimming, and an integrated 1 Hz custom thermal curve engine.
  - `PerfTuner`: Per-game CPU cluster & Adreno GPU frequency/governor control.
- **Touch (`touch/`):** `XiaomiTouchFeatureClient` transparently falls back from Xiaomi's AIDL HAL to the native `gamespace_touch` `/dev/xiaomi-touch` ioctl bridge.
