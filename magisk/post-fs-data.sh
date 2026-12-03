#!/system/bin/sh
# Early boot hook for GameSpace Next Gen (sheng / Magisk & KernelSU Next)

MODDIR="${0%/*}"
RESETPROP=$(command -v resetprop 2>/dev/null || echo /data/adb/ksu/bin/resetprop)

# Ensure shared config directory exists for GameSpacePrefs export (Phase 2 Zygisk ready)
mkdir -p /data/adb/gamespace
chmod 0755 /data/adb/gamespace

# Expose bypass charging support flag early if kernel node is present
if [ -e /sys/class/qcom-battery/charging_suspend_battery ] \
  || [ -e /sys/class/qcom-battery/input_suspend ] \
  || [ -e /sys/class/xm_power/power_supply/xm_power/bypass_chg ]; then
  "$RESETPROP" persist.sys.battery_bypass_supported 1 2>/dev/null
fi
