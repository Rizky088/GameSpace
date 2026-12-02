#!/system/bin/sh
# Late-start service script for GameSpace Next Gen (sheng / Magisk)

MODDIR="${0%/*}"
PKG="com.ireddragonicy.gamespace"

# Wait for Android boot completion (max ~120 s)
TRIES=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$TRIES" -lt 60 ]; do
  sleep 2
  TRIES=$((TRIES + 1))
done

# Give PackageManager and ActivityManager a moment to settle
sleep 5

# Expose bypass charging property if kernel node exists
if [ -e /sys/class/qcom-battery/charging_suspend_battery ] \
  || [ -e /sys/class/qcom-battery/input_suspend ] \
  || [ -e /sys/class/xm_power/power_supply/xm_power/bypass_chg ]; then
  resetprop persist.sys.battery_bypass_supported 1 2>/dev/null
fi

# Ensure config directory exists
mkdir -p /data/adb/gamespace
chmod 0755 /data/adb/gamespace

# Grant required overlay, usage-stats, settings, and notification permissions
appops set "$PKG" SYSTEM_ALERT_WINDOW allow 2>/dev/null
appops set "$PKG" GET_USAGE_STATS allow 2>/dev/null
appops set "$PKG" WRITE_SETTINGS allow 2>/dev/null
pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null
pm grant "$PKG" android.permission.READ_PHONE_STATE 2>/dev/null

# Exempt GameSpace from Doze so foreground game monitor and thermal loop stay alive
dumpsys deviceidle whitelist +"$PKG" 2>/dev/null

# Start the foreground game monitor service
am start-foreground-service -n "$PKG/.gamebar.GameSpaceService" 2>/dev/null \
  || cmd activity start-foreground-service -n "$PKG/.gamebar.GameSpaceService" 2>/dev/null
