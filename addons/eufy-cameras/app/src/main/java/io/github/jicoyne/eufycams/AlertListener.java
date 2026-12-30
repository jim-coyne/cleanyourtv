package io.github.jicoyne.eufycams;

import android.app.Notification;
import android.os.Handler;
import android.os.Looper;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Eufy's motion alerts read "Front door : Someone has been spotted."; the part before " : " is the camera. */
public class AlertListener extends NotificationListenerService {
    static volatile AlertListener running;
    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public void onListenerConnected() {
        running = this;
    }

    @Override
    public void onListenerDisconnected() {
        running = null;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        String camera = camera(sbn);
        if (camera == null) return;
        Notification n = sbn.getNotification();
        handler.post(() -> {
            ClickService service = ClickService.running;
            if (service != null) service.pip(camera, n.contentIntent);
        });
    }

    /** Shows the newest alert still in the notification list for this camera again (test hook). */
    boolean replay(String camera) {
        StatusBarNotification newest = null;
        for (StatusBarNotification sbn : getActiveNotifications()) {
            if (camera.equals(camera(sbn)) && (newest == null || sbn.getPostTime() > newest.getPostTime())) newest = sbn;
        }
        if (newest == null) return false;
        onNotificationPosted(newest);
        return true;
    }

    private static String camera(StatusBarNotification sbn) {
        if (!OpenCamera.EUFY.equals(sbn.getPackageName())) return null;
        Notification n = sbn.getNotification();
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return null;
        CharSequence text = n.extras.getCharSequence(Notification.EXTRA_TEXT);
        int sep = text == null ? -1 : text.toString().indexOf(" : ");
        return sep <= 0 ? null : text.toString().substring(0, sep).trim();
    }
}
