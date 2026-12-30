# Eufy camera shortcuts and motion corner window

Unofficial add-on for eufy security cameras such as the [eufy SoloCam S340](https://www.eufy.com/products/t81701w2), the [eufyCam S330 (eufyCam 3)](https://www.eufy.com/products/t88711w1) and the [Video Doorbell E340](https://www.eufy.com/products/t8214111), not affiliated with Anker or eufy.

- **Home tiles:** one tile per Eufy camera. OK on a tile opens the eufy app straight to that camera's live view.
- **Motion corner window:** when a eufy motion alert arrives, that camera's video shows for one minute in a window in the bottom-right corner, over whatever is on screen (an HDMI input such as an Apple TV, or any app). The sound stays with what you were watching.

Tested on a Sony BRAVIA XR-55A75L (Google TV, Android 12), with the launcher in this repo and an Apple TV on HDMI 1.

![The launcher's Home screen with one tile per camera](home.png)

![A camera's full-screen live view after OK on its tile (phone photo)](tile-live-view.jpg)

**Alert PiP**

![Alert PiP: a motion alert's camera in the bottom-right corner over Apple TV (phone photo)](screenshot.jpg)

Package `io.github.jicoyne.eufycams`. It needs the Android eufy app (`com.oceanwing.battery.cam`) installed and signed in.

## How it works

- Each tile is an `activity-alias` with the camera's name. Opening one opens the eufy app if it's not open already (restarting it if it was left on another screen), so it always starts on the camera list.
- The add-on's accessibility helper (`ClickService`) then waits for the list and selects the **Security** tab. It scrolls until the camera's name shows and clicks that camera's card.
- For 15 seconds afterwards it closes any eufy feature-tour tip ("More tools are in here"…), since a tip dims the video.
- Once the full-screen live view opens, it hides eufy's buttons and top bar (a click on the video toggles them). Holding OK on the remote shows or hides them again.
- OK on the remote zooms the full-screen live view to 2x, then 4x, then back to 1x, and the arrows move around it while zoomed. This is Android's screen magnifier (an orange frame shows while zoomed): eufy's own zoom needs a double tap on a touchscreen. The zoom ends when you leave the live view.
- eufy's buttons themselves (Record, Talk, Screenshot, Night Vision) can't be pressed from the remote: they ignore accessibility clicks, and the TV cancels injected touches.
- The helper reads only the eufy app's windows, and only during those few seconds after a tile opens, or when the remote's OK or arrows are used in eufy's live view.
- eufy's live-view screen isn't exported and the app has no per-camera links. Clicking the card is the only way in.
- This TV cancels injected touch gestures, so the helper uses accessibility clicks and scrolls only.

## Motion corner window

- `AlertListener` (notification access) reads eufy's alerts ("Front door : Someone has been spotted.") and passes the camera to `ClickService`.
- `ClickService` turns on two small Android overlay displays (`settings global overlay_display_devices`). The system draws overlay #2 in the bottom-right corner at 1280x720 half scale. It then sends the alert's own tap action to that display with a launch-behind option, so eufy opens its video there without taking focus from the main screen.
- Overlay #1 is a 50x50 stub in the top-left corner. The system draws it black and it can't be made transparent without root. The add-on covers it with a pulsing red "live" dot.
- The window closes after one minute, on any Sony remote key, or on three Mute presses within a second each (so the Apple TV remote, which only sends volume and mute over CEC, can close it too; the mute state is put back). Closing backs eufy out and turns the overlay displays off again.
- eufy is set to never take audio focus (`appops ... TAKE_AUDIO_FOCUS ignore`); otherwise the TV mutes the HDMI input until it is switched.

Known limits:

- eufy's buttons stay up in the corner window. Accessibility doesn't see overlay displays, so the helper can't click the video there, and the system keeps the window fully on screen.
- A eufy process that isn't running takes about 20 seconds to show video; a running one about 6 to 8 seconds. That is eufy connecting to the camera. Keeping a stream warm didn't help in measurements.
- Optional: `cmd package compile -m speed -f com.oceanwing.battery.cam` makes eufy start about a second sooner. A Play Store update undoes it.
- The TV may show a "eufy is running in the background" message.
- The adb test hook replays the last real alert, so if that alert is old, eufy opens its recorded clip instead of live view:
  `am broadcast -n io.github.jicoyne.eufycams/.TestAlert --es camera "Front door"`.

## Cameras

The list is in [`make_cameras.py`](make_cameras.py). Use each name exactly as the eufy app shows it, including capitals, with one colour per tile.

After a change, run `python3 make_cameras.py` (needs Pillow). It rewrites `AndroidManifest.xml` and the icons. Then run `build-and-install.sh`.

The icons keep their artwork between y=46 and y=204. The launcher's `uniform_tiles` colours the card from the icon's rows near the top and bottom edges, so artwork there would break the colour.

## Install

```sh
TV_HOST=<tv ip> addons/eufy-cameras/build-and-install.sh
TV_HOST=<tv ip> addons/eufy-cameras/build-and-install.sh --uninstall
```

The script installs the app and changes these settings on the TV; `--uninstall` puts them back:

- adds `ClickService` to the enabled accessibility services, keeping the launcher's;
- allows `AlertListener` notification access;
- grants `WRITE_SECURE_SETTINGS` (to switch the overlay displays) and usage stats (to see whether eufy is in front);
- sets `force_resizable_activities 1` (this TV only launches eufy on another display with it) and eufy's `TAKE_AUDIO_FOCUS` to ignore.

Permissions: accessibility service (reads only eufy's windows; filters remote keys only while the corner window is up, and OK and the arrows in eufy's full-screen live view; controls the screen magnifier there), notification access (reads only eufy's notifications), `WRITE_SECURE_SETTINGS`, `PACKAGE_USAGE_STATS`. No `INTERNET` permission; it collects nothing.

If the helper is off, a tile still opens eufy, on the camera list, and a message says to turn the helper on.

Log: `logcat -s EufyCams`.
