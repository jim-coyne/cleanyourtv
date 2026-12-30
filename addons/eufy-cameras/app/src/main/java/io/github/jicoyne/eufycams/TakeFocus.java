package io.github.jicoyne.eufycams;

import android.app.Activity;

/**
 * Started on the corner window's display when it closes: the remote's focus moves to that display, so the Back
 * presses that close eufy there reach it rather than the main screen. Finishes as soon as it has the focus.
 */
public class TakeFocus extends Activity {
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        if (hasFocus) finish();
    }
}
