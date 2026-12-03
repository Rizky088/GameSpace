# GameSpace (Xiaomi Pad 6S Pro / Magisk Port)

Magisk / privileged-app port of [IRedDragonICY's GameSpace](https://github.com/IRedDragonICY/GameSpace) (originally forked from [chaldeaprjkt's GameSpace](https://github.com/chaldeaprjkt/packages_apps_GameSpace) with AxionOS / crDroid enhancements), adapted to run standalone via **Magisk** on **Xiaomi Pad 6S Pro (`sheng`, SM8550 / Adreno 740)** running **AOSPA (Android 14–17 / SDK 34–37)** and compatible custom ROMs.

## Highlights (Phase 1)

- **No ROM Rebuild Required:** Ships as a flashable Magisk / KernelSU Next (OverlayFS & NoMount) module (`/system/priv-app/GameSpace` + priv-app permissions whitelist) without `android:sharedUserId="android.uid.system"`.
- **PixelOS / AOSPA Material You UI:** Adaptive light/dark dynamic color across the Hub & Settings, smooth Material You rounded overlay panels (`28dp`), tonal Quick Settings pills, sleek floating telemetry pills, one-tap tile/app/game removal, and a Reset Defaults option.
- **Ultra-Low Background Overhead:** Pauses foreground polling completely when the screen is off (`0.00%` screen-off CPU) and uses adaptive idle polling (`2.5s` idle / `1.5s` in-game).
- **Bypass Charging (`qcom-battery`):** True hardware bypass charging via `/sys/class/qcom-battery/charging_suspend_battery` (with fallback to `input_suspend` / `xm_power`) plus configurable charge wattage / current caps.
- **Thermal & Performance Control Plane:**
  - Drives stock Xiaomi `mi_thermald` (`/sys/class/thermal/thermal_message/sconfig`), WALT `sched_boost`, and `power_save/powersave_mode`.
  - Dynamic 3-cluster SM8550 CPU (`policy0` Silver / `policy3` Gold / `policy7` Prime) + Adreno 740 (`kgsl-3d0`) governor & frequency ceiling/floor tuner (`PerfTuner`).
  - Integrated **1 Hz custom thermal curve engine** for user-defined per-cluster & GPU temperature/hysteresis curves and backlight caps without needing a custom Rust daemon.
- **Native `/dev/xiaomi-touch` IOCTL Bridge (`gamespace_touch`):** Compiled ARM64 helper communicating directly with Xiaomi's SM8550 kernel touch driver (`0x40005403` / `0xC2085400`) when HyperOS's AIDL touch HAL is absent, alongside touch sample-rate benchmarking.
- **Per-Game Graphics & Display Controls:** Native Android `GameManager` render downscale, SurfaceFlinger GPU composition toggle, HBM / DC dimming (`disp_param`), AOSP/vendor color mode switching, and live Diagnostics.

## Build via GitHub Actions

Push to `main` (or `sheng-magisk-port`) or run **Actions → Build GameSpace (sheng Magisk Module + APK) → Run workflow**:

- Runs `:app:testDebugUnitTest`
- Builds `:app:assembleRelease` (`GameSpace-v1.0-sheng.apk`)
- Compiles `magisk/native/gamespace_touch.c` with Android NDK r27c (`aarch64-linux-android34-clang`)
- Packages the flashable Magisk module ZIP: **`GameSpace-Sheng-Magisk-v1.0-phase1.zip`**

Both the Magisk ZIP and standalone APK are attached as workflow artifacts.

## Installation (Magisk / KernelSU Next + NoMount)

1. Download **`GameSpace-Sheng-Magisk-<version>.zip`** from the GitHub Releases or Actions artifacts.
2. Flash the ZIP in **Magisk** (*Modules → Install from storage*) or **KernelSU Next** (*Modules → `+` → Install*, works with OverlayFS and **NoMount** VFS redirection).
3. **Reboot** the device.
4. Grant root access to **GameSpace** (`com.ireddragonicy.gamespace`):
   - **KernelSU Next:** Open **KernelSU Next → Superuser** and toggle **Game Space** ON.
   - **Magisk:** Approve the Magisk Superuser prompt on first launch.
5. Open **Settings → Diagnostics** inside GameSpace to verify all 5 core checks (Root, Monitor Service, AxPlatform, Xiaomi Touch ioctl bridge, and Bypass Charging node).
   - `service.sh` automatically mirrors the priv-app APK into `/data/app` (`UPDATED_SYSTEM_APP` — ensuring `SystemUI` and `Launcher3` load the icon/notifications even under Zygisk Next unmount), grants Overlay (`SYSTEM_ALERT_WINDOW`), Usage Access (`GET_USAGE_STATS`), `WRITE_SETTINGS`, `POST_NOTIFICATIONS`, Doze whitelist, and starts `GameSpaceService`.

> **Uninstall Safety:** Removing the module in Magisk runs `uninstall.sh`, which resets `charging_suspend_battery` and `powersave_mode` back to `0` so charging/performance are never left altered.

## Roadmap (Phase 2)

- **Opt-In AFME / SGSR Zygisk Layer (`IRedDragonICY/afme`):** Integrate EGL/Vulkan frame-generation and upscaling layers reading `/data/adb/gamespace/config.json` (already exported by `GameSpacePrefs`), strictly per-game opt-in with an explicit anti-cheat warning for online competitive titles.

## Repository Structure

- [`app/`](app/README.md) — Android application (Compose UI, overlay, thermal/perf controller, root & framework bridges)
- [`hiddenapi-stubs/`](hiddenapi-stubs/README.md) — `compileOnly` stubs for hidden Android framework APIs
- [`magisk/`](magisk/README.md) — Magisk module scripts, `module.prop`, and `native/gamespace_touch.c`
- [`.github/workflows/build.yml`](.github/workflows/build.yml) — CI pipeline producing the Magisk ZIP and APK

## Credits & Acknowledgements

Special thanks to the open-source projects and authors that made this possible:
- **[IRedDragonICY (GameSpace)](https://github.com/IRedDragonICY/GameSpace):** Compose migration, thermal/perf tuner, custom thermal curves, FPS stats, diagnostics, and touch/GPU tuning architecture.
- **[Chaldeaprjkt (packages_apps_GameSpace)](https://github.com/chaldeaprjkt/packages_apps_GameSpace):** Original GameSpace implementation.
- **[AxionOS / AxionAOSP](https://github.com/AxionAOSP):** Sidebar architecture, Material 3 Expressive components, and touch feature reverse engineering.
- **[crDroid Android Project](https://github.com/crdroidandroid):** UI components and features.
- **exTHmUI, AOSP-Krypton, Nameless-AOSP, risingOS:** Danmaku notifications and session utilities.
- **LSPosed (`HiddenApiBypass`)** and **Magisk (topjohnwu):** Runtime hidden API access and systemless priv-app deployment.

## License

This work is licensed under the [Apache 2.0 License](LICENSE.md).
