# GameSpace Root Module (`gamespace_sheng`)

Packages GameSpace Next Gen as a privileged systemless module for **Magisk** and **KernelSU Next (including NoMount VFS redirection)** on **Xiaomi Pad 6S Pro (`sheng`)** and compatible ARM64 Android 14–17 (API 34+) ROMs.

## Contents

| Path | Purpose |
| --- | --- |
| `module.prop` | Magisk module metadata (`id=gamespace_sheng`) |
| `customize.sh` | Installer checks (ARM64, API ≥ 34), permissions, and hardware probe output |
| `post-fs-data.sh` | Early boot hook: creates `/data/adb/gamespace` and sets `persist.sys.battery_bypass_supported=1` when a bypass node exists |
| `service.sh` | Late boot hook: mirrors the priv-app APK into `/data/app` (`UPDATED_SYSTEM_APP`) so SystemUI & Launcher3 work cleanly under Zygisk Next / DenyList unmount, grants overlay/usage/settings/notification + `DanmakuServiceListener` media listener permissions, adds Doze whitelist, and starts `GameSpaceService` |
| `uninstall.sh` | Safety cleanup: restores bypass charging, powersave, and AFME/SGSR props to `0`, removes `/data/adb/gamespace`, and uninstalls the `/data/app` mirror cleanly after reboot |
| `native/gamespace_touch.c` | ARM64 CLI ioctl bridge for `/dev/xiaomi-touch` (SM8550 kernel ABI: `0x40005403`, `0xC2085400`, 520-byte `xiaomi_touch_common_data`) |
| `native/afme/` | Upstream [`IRedDragonICY/afme`](https://github.com/IRedDragonICY/afme) C++ GLES/EGL (`libAFME_layer.so`) and Vulkan (`libVkLayer_AFME.so`) frame-generation + MobFGSR + SGSR1 + AF + Color Filter layers with NDK compat headers |
| `native/zygisk/` | Per-game opt-in Zygisk API v4 loader + root companion (`zygisk/arm64-v8a.so`) reading `/data/adb/gamespace/config.json`, plus one-shot `Launcher3` Android 17 Bubble Bar bridge bootstrap |
| `META-INF/com/google/android/` | Standard Magisk/KernelSU flashable ZIP bootstrap scripts |

## Runtime Staging (built by CI)

GitHub Actions compiles `gamespace_touch`, `libAFME_layer.so`, `libVkLayer_AFME.so`, and `zygisk/arm64-v8a.so` with Android NDK r27c (`aarch64-linux-android34-clang/++`), builds `:app:assembleRelease`, and places:

- `system/priv-app/GameSpace/GameSpace.apk`
- `system/etc/permissions/privapp-permissions-com.ireddragonicy.gamespace.xml`
- `bin/gamespace_touch` and `system/bin/gamespace_touch`
- `system_ext/lib64/afme/libAFME_layer.so` and `system_ext/lib64/afme/libVkLayer_AFME.so` (linker-permitted namespace path; auto-relocated on classic Magisk)
- `zygisk/arm64-v8a.so`

into `GameSpace-Sheng-Magisk-<version>.zip` (version read dynamically from `module.prop`).

## `gamespace_touch` CLI

```sh
gamespace_touch set <kernel_mode> <value>
gamespace_touch get <kernel_mode>
gamespace_touch def <kernel_mode>
gamespace_touch min <kernel_mode>
gamespace_touch max <kernel_mode>
gamespace_touch reset <kernel_mode>
```
