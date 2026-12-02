#!/system/bin/sh
# Late-start service script for GameSpace Next Gen (sheng / Magisk)

MODDIR="${0%/*}"
PKG="com.ireddragonicy.gamespace"
PRIV_APK="$MODDIR/system/priv-app/GameSpace/GameSpace.apk"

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

# Mirror the priv-app APK into /data/app (UPDATED_SYSTEM_APP) when Zygisk Next /
# DenyList unmounts /system/priv-app/GameSpace from SystemUI & Launcher3.
# Android retains FLAG_SYSTEM | FLAG_PRIVILEGED and all privapp-permissions,
# while SystemUI & Launcher3 can always load the app icon, label, and FGS icons.
if [ -f "$PRIV_APK" ]; then
  MOD_VER=$(grep -m1 '^versionCode=' "$MODDIR/module.prop" | cut -d= -f2)
  CUR_PATH=$(dumpsys package "$PKG" 2>/dev/null | grep -m1 'codePath=' | tr -d ' ')
  CUR_VER=$(dumpsys package "$PKG" 2>/dev/null | grep -m1 'versionCode=' | sed -n 's/.*versionCode=\([0-9]*\).*/\1/p')
  if [ "$CUR_PATH" != "${CUR_PATH#/system/}" ] || [ -z "$CUR_PATH" ] || [ "$CUR_VER" != "$MOD_VER" ]; then
    TMP_APK="/data/local/tmp/GameSpace_sync.apk"
    cp "$PRIV_APK" "$TMP_APK" 2>/dev/null
    chmod 0644 "$TMP_APK" 2>/dev/null
    pm install -r -d "$TMP_APK" </dev/null >/dev/null 2>&1
    rm -f "$TMP_APK" 2>/dev/null
  fi
fi

# Grant required overlay, usage-stats, settings, and notification permissions
appops set "$PKG" SYSTEM_ALERT_WINDOW allow </dev/null >/dev/null 2>&1
appops set "$PKG" GET_USAGE_STATS allow </dev/null >/dev/null 2>&1
appops set "$PKG" WRITE_SETTINGS allow </dev/null >/dev/null 2>&1
pm grant "$PKG" android.permission.POST_NOTIFICATIONS </dev/null >/dev/null 2>&1
pm grant "$PKG" android.permission.READ_PHONE_STATE </dev/null >/dev/null 2>&1

# Exempt GameSpace from Doze so foreground game monitor and thermal loop stay alive
dumpsys deviceidle whitelist +"$PKG" </dev/null >/dev/null 2>&1

# Start the foreground game monitor service
am start-foreground-service -n "$PKG/.gamebar.GameSpaceService" </dev/null >/dev/null 2>&1 \
  || cmd activity start-foreground-service -n "$PKG/.gamebar.GameSpaceService" </dev/null >/dev/null 2>&1
