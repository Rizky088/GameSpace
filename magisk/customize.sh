#!/system/bin/sh
# GameSpace Next Gen (sheng / Magisk) installer

SKIPUNZIP=0

if [ "$ARCH" != "arm64" ]; then
  abort "! Unsupported architecture ($ARCH). arm64 is required."
fi

if [ "$API" -lt 34 ]; then
  abort "! Android 14+ (API 34+) is required (detected API $API)."
fi

DEVICE=$(getprop ro.product.device)
MODEL=$(getprop ro.product.model)

ui_print "*********************************************"
ui_print "  GameSpace Next Gen — Magisk Port (Phase 1) "
ui_print "  Device : ${MODEL:-unknown} (${DEVICE:-unknown})"
ui_print "  API    : ${API} (${ARCH})"
ui_print "*********************************************"

ui_print "- Preparing /data/adb/gamespace config directory"
mkdir -p /data/adb/gamespace
chmod 0755 /data/adb/gamespace

ui_print "- Setting file permissions"
set_perm_recursive "$MODPATH" 0 0 0755 0644

if [ -f "$MODPATH/bin/gamespace_touch" ]; then
  set_perm "$MODPATH/bin/gamespace_touch" 0 0 0755
fi

if [ -f "$MODPATH/system/bin/gamespace_touch" ]; then
  set_perm "$MODPATH/system/bin/gamespace_touch" 0 0 0755
fi

if [ -f "$MODPATH/system/priv-app/GameSpace/GameSpace.apk" ]; then
  set_perm "$MODPATH/system/priv-app/GameSpace/GameSpace.apk" 0 0 0644
fi

if [ -f "$MODPATH/system/etc/permissions/privapp-permissions-com.ireddragonicy.gamespace.xml" ]; then
  set_perm "$MODPATH/system/etc/permissions/privapp-permissions-com.ireddragonicy.gamespace.xml" 0 0 0644
fi

if [ -e /sys/class/qcom-battery/charging_suspend_battery ]; then
  ui_print "- Detected bypass charging node: qcom-battery/charging_suspend_battery"
elif [ -e /sys/class/qcom-battery/input_suspend ]; then
  ui_print "- Detected bypass charging node: qcom-battery/input_suspend"
elif [ -e /sys/class/xm_power/power_supply/xm_power/bypass_chg ]; then
  ui_print "- Detected bypass charging node: xm_power/bypass_chg"
else
  ui_print "- Note: no known bypass charging node detected yet"
fi

if [ -e /dev/xiaomi-touch ]; then
  ui_print "- Detected /dev/xiaomi-touch (ioctl bridge enabled)"
fi

ui_print "- Done! Reboot to activate GameSpace priv-app."
