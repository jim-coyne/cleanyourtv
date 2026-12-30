package io.github.jicoyne.eufycams;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Shows a camera in the corner window as its motion alert would, for testing over adb. */
public class TestAlert extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String camera = intent.getStringExtra("camera");
        if (camera == null) return;
        // A real alert's intent if one for this camera is still listed, otherwise the camera list route.
        AlertListener alerts = AlertListener.running;
        if (alerts != null && alerts.replay(camera)) return;
        ClickService service = ClickService.running;
        if (service != null) service.pip(camera, null);
    }
}
