#!/system/bin/sh
# Uninstall cleanup for GameSpace Next Gen (sheng / Magisk & KernelSU Next)

# Safety restore: never leave bypass charging or powersave stuck ON
for node in \
  /sys/class/qcom-battery/charging_suspend_battery \
  /sys/class/qcom-battery/input_suspend \
  /sys/class/xm_power/power_supply/xm_power/bypass_chg \
  /sys/class/thermal/power_save/powersave_mode; do
  if [ -w "$node" ]; then
    echo 0 > "$node" 2>/dev/null
  fi
done

rm -rf /data/adb/gamespace
for prop in persist.sys.afme.enable persist.sys.afme.fg persist.sys.sgsr.enable persist.sys.sgsr.mode persist.sys.afme.af; do
  setprop "$prop" 0 2>/dev/null || true
done

# Also uninstall the /data/app UPDATED_SYSTEM_APP mirror after boot completes
(
  TRIES=0
  while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$TRIES" -lt 60 ]; do
    sleep 2
    TRIES=$((TRIES + 1))
  done
  sleep 5
  pm uninstall com.ireddragonicy.gamespace </dev/null >/dev/null 2>&1
) &
