# GameSpace (Xiaomi Pad 6S Pro / Magisk Port)

Magisk / privileged-app port of [IRedDragonICY's GameSpace](https://github.com/IRedDragonICY/GameSpace) (originally forked from [chaldeaprjkt's GameSpace](https://github.com/chaldeaprjkt/packages_apps_GameSpace) with AxionOS / crDroid enhancements), adapted to run standalone via **Magisk** on **Xiaomi Pad 6S Pro (`sheng`, SM8550 / Adreno 740)** running **AOSPA (Android 14–17 / SDK 34–37)** and compatible custom ROMs.

## Highlights (v2.0.4 — Phase 1 + Phase 2)

- **No ROM Rebuild Required:** Ships as a flashable KernelSU Next (OverlayFS & NoMount) / Magisk module (`/system/priv-app/GameSpace` + priv-app permissions whitelist + `/system_ext/lib64/afme` + `zygisk/arm64-v8a.so`) without `android:sharedUserId="android.uid.system"`.
- **Authentic PixelOS / Android 16–17 Material 3 Expressive UI:**
  - Wallpaper-derived Material You tonal surfaces (`surfaceContainerLow` / `surfaceContainer` / `surfaceContainerHigh`), 2-column corner-morphing Quick Settings tiles (`16dp` OFF → `24dp` pill ON), iconic `40dp` chunky PixelOS pill brightness bar + Auto-Brightness toggle, and clean Material 3 telemetry cards with live hardware DRM + AFME FPS telemetry.
  - **In-Game PixelOS Music Player Bar:** Live album art, track title/artist, morphing Play/Pause + Prev/Next controls via `MediaSessionManager` (auto-approved at boot with `AudioManager` media-key fallback), and tap-to-open player directly inside an Android 17 Bubble.
  - One-tap removal across overlay tiles (plus Reset Defaults), floating monitors, sidebar quick apps, Game Hub, and clean app uninstall on module removal.
- **Android 17 Native Bubble Bar App Launcher:** Sidebar quick-launch apps open directly inside Android 17's native Bubble Bar via `LauncherBubbleBridge` (`SystemUiProxy.showAppBubble`, authenticated via AMS-verified `PendingIntent` token) and auto-dismiss the overlay, with centered Freeform fallback.
- **Phase 2 Per-Game Opt-In AFME Frame Generation & SGSR (Zygisk):**
  - Bundles NDK-compiled `libAFME_layer.so` (GLES/EGL) and `libVkLayer_AFME.so` (Vulkan) from [`IRedDragonICY/afme`](https://github.com/IRedDragonICY/afme) in Android's linker-permitted `/system_ext/lib64/afme/` directory, utilizing Snapdragon 8 Gen 2 / Adreno 740 hardware extensions (`glExtrapolateTex2DQCOM`, `glTexEstimateMotionQCOM`, `glShadingRateQCOM`, MobFGSR motion warp, SGSR1 sharpening, Anisotropic Filtering override, and HUD/moving anti-ghost).
  - **Automatic 120 Hz Integer-Pacing Boost & Fixed Pacer:** Automatically raises `peak_refresh_rate` to **120 Hz** (exact integer multiple for 60→120, 40→120, 30→120) while an AFME-armed game is active (restoring your preferred refresh rate on exit), and fixes `afme::Pacer::selectTier` so 60 FPS-capped games never falsely enter `n=0` passthrough.
  - Strictly **per-game opt-in** via a Zygisk API v4 loader + root companion reading `/data/adb/gamespace/config.json`: includes a pre-flight mount-namespace check and unloads immediately via `DLCLOSE_MODULE_LIBRARY` on all non-opted-in apps.
- **Ultra-Low Background Overhead:** ~33 MB idle PSS (`<0.3%` RAM), ~0.04% idle screen-on CPU, and `0.00%` screen-off CPU via `ACTION_SCREEN_OFF` polling sleep.
- **Bypass Charging (`qcom-battery`):** True hardware bypass charging via `/sys/class/qcom-battery/charging_suspend_battery` (with fallback to `input_suspend` / `xm_power`) plus configurable charge wattage / current caps.
- **Thermal & Performance Control Plane:** Drives stock Xiaomi `mi_thermald`, WALT `sched_boost`, 3-cluster SM8550 CPU + Adreno 740 DVFS (`PerfTuner`), and a 1 Hz custom thermal curve engine.
- **Native Touch Polling Rate & `/dev/xiaomi-touch` IOCTL Bridge:** Drives AOSPA's native `Settings.System.touch_polling_rate` (`ShengTouchControl` Novatek `nt36532` THP high-rate game profile) for real HTSR during games (restoring your Display setting on exit), alongside the compiled `gamespace_touch` ARM64 ioctl bridge (`0x40005403` / `0xC2085400`).

## Build via GitHub Actions

Push to `main` (or `sheng-magisk-port`) or run **Actions → Build GameSpace (sheng Magisk Module + APK) → Run workflow**:

- Runs `:app:testDebugUnitTest`
- Builds `:app:assembleRelease` (`GameSpace-v2.0.4.apk`)
- Compiles `gamespace_touch`, `libAFME_layer.so`, `libVkLayer_AFME.so`, and `zygisk/arm64-v8a.so` with Android NDK r27c (`aarch64-linux-android34-clang/++`)
- Packages the flashable module ZIP: **`GameSpace-Sheng-Magisk-v2.0.4.zip`**

Both the flashable module ZIP and standalone APK are attached as workflow artifacts.

## Installation (KernelSU Next + NoMount / Magisk + Zygisk)

1. Download **`GameSpace-Sheng-Magisk-<version>.zip`** from the GitHub Releases or Actions artifacts.
2. Flash the ZIP in **KernelSU Next** (*Modules → `+` → Install*, works with OverlayFS & **NoMount**) or **Magisk** (*Modules → Install from storage*).
   - For **Phase 2 AFME / SGSR**, make sure **Zygisk Next** (or Magisk Zygisk) is enabled.
3. **Reboot** the device.
4. Grant root access to **GameSpace** (`com.ireddragonicy.gamespace`).
5. Open **Settings → Diagnostics** inside GameSpace to verify all 6 core checks (Root, Monitor Service, AxPlatform, Xiaomi Touch ioctl bridge, Bypass Charging node, and Phase 2 AFME / SGSR Zygisk Layer).
6. To enable AFME Frame Gen or SGSR for a specific game, open that game's **Per-App Settings → Frame / Graphics** (or in-game **Tuner → Frame / GFX**), choose `2×`/`3×`/`4×` or `SGSR`, and restart the game. **Avoid enabling on strict anti-cheat online competitive titles.**

> **Uninstall Safety:** Removing the module runs `uninstall.sh`, which resets `charging_suspend_battery`, `powersave_mode`, and `persist.sys.afme.*` back to `0` and cleans up the `/data/app` mirror cleanly after reboot.

## Repository Structure

- [`app/`](app/README.md) — Android application (PixelOS Material 3 Expressive Compose UI, overlay, thermal/perf controller, root & framework bridges)
- [`hiddenapi-stubs/`](hiddenapi-stubs/README.md) — `compileOnly` stubs for hidden Android framework APIs
- [`magisk/`](magisk/README.md) — Module scripts, `module.prop`, `native/gamespace_touch.c`, `native/afme/` (EGL & Vulkan layers), and `native/zygisk/` (per-game opt-in Zygisk v4 loader)
- [`.github/workflows/build.yml`](.github/workflows/build.yml) — CI pipeline producing the flashable ZIP and APK

## Credits & Acknowledgements

Special thanks to the open-source projects and authors that made this possible:
- **[IRedDragonICY (GameSpace & AFME)](https://github.com/IRedDragonICY/GameSpace):** Compose migration, thermal/perf tuner, custom thermal curves, FPS stats, diagnostics, and [AFME](https://github.com/IRedDragonICY/afme) EGL/Vulkan frame generation + MobFGSR/SGSR layers.
- **[Chaldeaprjkt (packages_apps_GameSpace)](https://github.com/chaldeaprjkt/packages_apps_GameSpace):** Original GameSpace implementation.
- **[AxionOS / AxionAOSP](https://github.com/AxionAOSP):** Sidebar architecture, Material 3 Expressive components, and touch feature reverse engineering.
- **[crDroid Android Project](https://github.com/crdroidandroid):** UI components and features.
- **exTHmUI, AOSP-Krypton, Nameless-AOSP, risingOS:** Danmaku notifications and session utilities.
- **LSPosed (`HiddenApiBypass` / Zygisk Next)** and **Magisk (topjohnwu):** Runtime hidden API access, Zygisk API, and systemless deployment.

## License

This work is licensed under the [Apache 2.0 License](LICENSE.md).
