package fr.amos.launcher;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Lit les vraies notifications Android pour les afficher dans le volet d'A&M OS.
 * Il faut l'autoriser une fois : Paramètres > Accès aux notifications > A&M OS.
 */
public class NotifService extends NotificationListenerService {

    static NotifService instance;

    @Override public void onListenerConnected() {
        instance = this;
        push("window.amosSysNotifs&&amosSysNotifs()");
    }

    @Override public void onListenerDisconnected() { instance = null; }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn.getPackageName().equals(getPackageName())) return;
        try {
            JSONObject o = toJson(this, sbn);
            if (o == null) return;
            push("window.amosSysNotif&&amosSysNotif(" + o.toString() + ")");
        } catch (Exception ignored) { }
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) {
        push("window.amosSysNotifs&&amosSysNotifs()");
    }

    private static void push(String js) {
        MainActivity a = MainActivity.current;
        if (a != null) a.js(js);
    }

    static JSONObject toJson(Context c, StatusBarNotification sbn) throws Exception {
        Notification n = sbn.getNotification();
        Bundle ex = n.extras;
        CharSequence title = ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT);
        if (text == null) text = ex.getCharSequence(Notification.EXTRA_TEXT);
        if (title == null && text == null) return null;
        // Les résumés de groupe font doublon avec leurs notifications
        if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return null;
        PackageManager pm = c.getPackageManager();
        String pkg = sbn.getPackageName(), label = pkg;
        String icon = "";
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            label = pm.getApplicationLabel(ai).toString();
            icon = Bridge.iconFor(pkg, pm.getApplicationIcon(ai));
        } catch (Exception ignored) { }
        JSONObject o = new JSONObject();
        o.put("k", sbn.getKey());
        o.put("p", pkg);
        o.put("a", label);
        o.put("t", title == null ? "" : title.toString());
        o.put("x", text == null ? "" : text.toString());
        o.put("d", sbn.getPostTime());
        o.put("i", icon);
        o.put("ongoing", sbn.isOngoing());
        o.put("clear", sbn.isClearable());
        return o;
    }

    static String listJson(Context c) {
        JSONArray arr = new JSONArray();
        NotifService s = instance;
        if (s == null) return "null";
        try {
            StatusBarNotification[] all = s.getActiveNotifications();
            if (all != null) for (StatusBarNotification sbn : all) {
                if (sbn.getPackageName().equals(c.getPackageName())) continue;
                JSONObject o = toJson(c, sbn);
                if (o != null) arr.put(o);
            }
        } catch (Exception ignored) { }
        return arr.toString();
    }

    private static StatusBarNotification find(String key) {
        NotifService s = instance;
        if (s == null) return null;
        try {
            for (StatusBarNotification sbn : s.getActiveNotifications())
                if (sbn.getKey().equals(key)) return sbn;
        } catch (Exception ignored) { }
        return null;
    }

    static boolean open(String key) {
        StatusBarNotification sbn = find(key);
        if (sbn == null) return false;
        PendingIntent pi = sbn.getNotification().contentIntent;
        try {
            if (pi != null) pi.send();
            if ((sbn.getNotification().flags & Notification.FLAG_AUTO_CANCEL) != 0 && instance != null)
                instance.cancelNotification(key);
            return pi != null;
        } catch (Exception e) { return false; }
    }

    static void dismiss(String key) {
        if (instance != null) try { instance.cancelNotification(key); } catch (Exception ignored) { }
    }

    static void clearAll() {
        if (instance != null) try { instance.cancelAllNotifications(); } catch (Exception ignored) { }
    }
}
