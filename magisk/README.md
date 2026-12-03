# GameSpace Root Module (`gamespace_sheng`)

Packages GameSpace Next Gen as a privileged systemless module for **Magisk** and **KernelSU Next (including NoMount VFS redirection)** on **Xiaomi Pad 6S Pro (`sheng`)** and compatible ARM64 Android 14–17 (API 34+) ROMs.

## Contents

| Path | Purpose |
| --- | --- |
| `module.prop` | Magisk module metadata (`id=gamespace_sheng`) |
| `customize.sh` | Installer checks (ARM64, API ≥ 34), permissions, and hardware probe output |
| `post-fs-data.sh` | Early boot hook: creates `/data/adb/gamespace` and sets `persist.sys.battery_bypass_supported=1` when a bypass node exists |
| `service.sh` | Late boot hook: mirrors the priv-app APK into `/data/app` (`UPDATED_SYSTEM_APP`) so SystemUI & Launcher3 work cleanly under Zygisk Next / DenyList unmount, grants overlay/usage/settings/notification permissions, adds Doze whitelist, and starts `GameSpaceService` |
| `uninstall.sh` | Safety cleanup: restores bypass charging & powersave sysfs nodes to `0` and removes `/data/adb/gamespace` |
| `native/gamespace_touch.c` | ARM64 CLI ioctl bridge for `/dev/xiaomi-touch` (SM8550 kernel ABI: `0x40005403`, `0xC2085400`, 520-byte `xiaomi_touch_common_data`) |
| `META-INF/com/google/android/` | Standard Magisk flashable ZIP bootstrap scripts |

## Runtime Staging (built by CI)

GitHub Actions compiles `gamespace_touch.c` with Android NDK r27c (`aarch64-linux-android34-clang`), builds `:app:assembleRelease`, and places:

- `system/priv-app/GameSpace/GameSpace.apk`
- `system/etc/permissions/privapp-permissions-com.ireddragonicy.gamespace.xml`
- `bin/gamespace_touch` and `system/bin/gamespace_touch`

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
