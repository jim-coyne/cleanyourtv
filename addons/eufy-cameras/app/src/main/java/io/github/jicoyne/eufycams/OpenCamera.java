package io.github.jicoyne.eufycams;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.Toast;

/** A camera tile (an activity-alias with a "camera" meta-data): brings up the eufy app and has ClickService open that camera. */
public class OpenCamera extends Activity {
    static final String EUFY = "com.oceanwing.battery.cam";
    /** The entry eufy's notifications use: unlike its launcher splash it skips the intro animation, which never ends in a freeform window. */
    static final String PUSH_SPLASH = "com.oceanwing.battery.feature_main.mega_splash.PushSplashActivity";

    static Intent eufyIntent(android.content.Context c) {
        if (c.getPackageManager().getLaunchIntentForPackage(EUFY) == null) return null;
        return new Intent(Intent.ACTION_MAIN).setClassName(EUFY, PUSH_SPLASH);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        String camera = null;
        int icon = 0;
        try {
            ActivityInfo ai = getPackageManager().getActivityInfo(getComponentName(), PackageManager.GET_META_DATA);
            if (ai.metaData != null) camera = ai.metaData.getString("camera");
            icon = ai.getIconResource();
        } catch (PackageManager.NameNotFoundException ignored) {
        }
        Intent launch = eufyIntent(this);
        if (launch == null) {
            Toast.makeText(this, R.string.not_installed, Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        ClickService service = ClickService.running;
        if (service == null || camera == null) {
            if (service == null) Toast.makeText(this, R.string.service_off, Toast.LENGTH_LONG).show();
            startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK));
        } else {
            // Covers the screen, then brings eufy up. A running eufy comes back where it was (much faster than a fresh
            // start); ClickService finds its way to the camera from there.
            service.open(camera, icon, launch);
        }
        finish();
    }
}
