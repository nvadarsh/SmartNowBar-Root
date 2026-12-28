#!/system/bin/sh
echo "=== Power Supply Nodes ==="
su -c 'for f in /sys/class/power_supply/battery/* /sys/class/power_supply/usb/*; do
  [ -f "$f" ] && [ -r "$f" ] && echo "$(basename $(dirname "$f"))/$(basename "$f")=$(cat "$f" 2>/dev/null)"
done'

echo ""
echo "=== Bluetooth Manager Battery Fields ==="
su -c 'dumpsys bluetooth_manager | grep -iE "battery|mActiveDevice|AdapterState|connected|name:" | head -n 40'

echo ""
echo "=== LineageOS Lock-Screen Media Secure Keys ==="
su -c 'settings list secure | grep -i media'

echo ""
echo "=== Sample Recent Tasks ==="
su -c 'dumpsys activity recents | grep -E "A=[0-9]+:|realActivity=" | head -n 20'
