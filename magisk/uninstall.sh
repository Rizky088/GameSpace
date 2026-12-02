#!/system/bin/sh
# Uninstall cleanup for GameSpace Next Gen (sheng / Magisk)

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
