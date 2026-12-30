#!/usr/bin/env bash
# Build Eufy camera shortcuts, install it on the TV and switch on its accessibility helper.
# Usage: TV_HOST=192.168.1.50 addons/eufy-cameras/build-and-install.sh
#        TV_HOST=192.168.1.50 addons/eufy-cameras/build-and-install.sh --uninstall
# Change the camera list in make_cameras.py (then run it) before building.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
TOOLS="$HERE/../../tools"
: "${TV_HOST:?set TV_HOST to the TV IP address}"
PY="$TOOLS/venv/bin/python"
PKG=io.github.jicoyne.eufycams
SVC=$PKG/$PKG.ClickService
tv() { "$PY" -I "$TOOLS/tv.py" "$@"; }
if [ "${1:-}" = "--uninstall" ]; then
  tv "pm uninstall $PKG; settings delete global overlay_display_devices; settings delete global force_resizable_activities; appops set com.oceanwing.battery.cam TAKE_AUDIO_FOCUS default"
  exit 0
fi

(cd "$HERE" && ./gradlew assembleRelease -q)
"$PY" -I "$TOOLS/b64push.py" "$HERE/app/build/outputs/apk/release/app-release.apk" /data/local/tmp/eufycams.apk >/dev/null
OUT="$(tv 'pm install -r /data/local/tmp/eufycams.apk; rm -f /data/local/tmp/eufycams.apk')"
echo "$OUT"
case "$OUT" in *Success*) ;; *) echo "ERROR: pm install failed" >&2; exit 1 ;; esac
# Add the helper to the enabled accessibility services, keeping the ones already there (the launcher's).
CUR="$(tv 'settings get secure enabled_accessibility_services' | tr -d '\r')"
case "$CUR" in
  *"$SVC"*|*"$PKG/.ClickService"*) ;;   # either form: the launcher's installer rewrites the list short
  null|"") tv "settings put secure enabled_accessibility_services $SVC" ;;
  *) tv "settings put secure enabled_accessibility_services '$CUR:$SVC'" ;;
esac
tv "settings put secure accessibility_enabled 1"
# Motion alerts: read eufy's notifications, and show the camera on a small overlay display (a system setting the app
# toggles; launching eufy on it needs multi-display activities, which this TV only allows with force_resizable).
tv "cmd notification allow_listener $PKG/$PKG.AlertListener"
tv "pm grant $PKG android.permission.WRITE_SECURE_SETTINGS; appops set $PKG GET_USAGE_STATS allow"
# eufy taking audio focus makes the TV mute HDMI (Apple TV) for good: the sound stays with what is playing
tv "appops set com.oceanwing.battery.cam TAKE_AUDIO_FOCUS ignore"
tv "settings put global force_resizable_activities 1; settings delete global enable_freeform_support; settings delete global hidden_api_policy"
echo "Installed. One Home tile per camera."
