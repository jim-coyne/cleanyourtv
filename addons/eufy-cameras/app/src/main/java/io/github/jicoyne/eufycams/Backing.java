package io.github.jicoyne.eufycams;

import android.app.Activity;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;

/**
 * A black window on the main screen right under the corner window. The system draws the overlay display 80% opaque and
 * above every app window (the accessibility overlays are above it, so they can't back it), so this activity window is
 * what shows through, and the video looks solid. Closed with the corner window.
 */
public class Backing extends Activity {
    static final String AREA = "area";
    private static Backing up;

    static boolean isUp() {
        return up != null;
    }

    static void close() {
        if (up != null) up.finish();
        up = null;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Rect area = getIntent().getParcelableExtra(AREA);
        if (area == null) {
            finish();
            return;
        }
        up = this;
        getWindow().setBackgroundDrawable(new ColorDrawable(0xFF000000));
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = area.left;
        lp.y = area.top;
        lp.width = area.width();
        lp.height = area.height();
        lp.windowAnimations = 0;
        getWindow().setAttributes(lp);
    }

    @Override
    protected void onDestroy() {
        if (up == this) up = null;
        super.onDestroy();
    }
}
