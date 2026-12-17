package fr.amos.launcher;

import android.Manifest;
import android.app.ActivityManager;
import android.app.NotificationManager;
import android.app.KeyguardManager;
import android.app.AppOpsManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.os.Process;
import android.bluetooth.BluetoothAdapter;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.AudioManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;

import androidx.biometric.BiometricManager;
import androidx.biometric.BiometricPrompt;
import androidx.core.app.ActivityCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Pont entre A&M OS (JavaScript) et le téléphone. Exposé sous window.AMOSNative. */
public class Bridge {

    static final int REQ_BT = 43;
    private final MainActivity act;
    private final Executor bg = Executors.newSingleThreadExecutor();
    private static final Map<String, String> iconCache = new HashMap<>();
    private boolean torchOn = false;
    private String torchId = null;

    Bridge(MainActivity a) { act = a; }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("amos", Context.MODE_PRIVATE); }
    static boolean prefHideBars(Context c) { return prefs(c).getBoolean("hideBars", true); }

    private void cb(String id, String jsonValue) {
        act.js("window.amosNativeCb&&amosNativeCb(" + JSONObject.quote(id) + "," + jsonValue + ")");
    }

    // ---------- général ----------
    @JavascriptInterface public String version() { return "1.2.0"; }
    @JavascriptInterface public String isLauncher() {
        Intent i = new Intent(Intent.ACTION_MAIN); i.addCategory(Intent.CATEGORY_HOME);
        ResolveInfo r = act.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        return (r != null && act.getPackageName().equals(r.activityInfo.packageName)) ? "1" : "0";
    }
    @JavascriptInterface public void reload() { act.runOnUiThread(() -> act.web.loadUrl(MainActivity.HOME_URL)); }
    @JavascriptInterface public void openUrl(String url) {
        try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
    }
    @JavascriptInterface public void vibrate(int ms) {
        Vibrator v = (Vibrator) act.getSystemService(Context.VIBRATOR_SERVICE);
        if (v == null) return;
        if (Build.VERSION.SDK_INT >= 26) v.vibrate(VibrationEffect.createOneShot(Math.max(1, ms), VibrationEffect.DEFAULT_AMPLITUDE));
        else v.vibrate(ms);
    }

    // ---------- empreinte ----------
    @JavascriptInterface public String biometricAvailable() {
        int r = BiometricManager.from(act).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK);
        if (r == BiometricManager.BIOMETRIC_SUCCESS) return "1";
        if (r == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) return "none";
        return "0";
    }
    @JavascriptInterface public void biometric(final String id, final String title) {
        act.runOnUiThread(() -> {
            try {
                BiometricPrompt p = new BiometricPrompt(act, ContextCompat.getMainExecutor(act),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { cb(id, "true"); }
                            @Override public void onAuthenticationError(int code, CharSequence msg) { cb(id, "false"); }
                        });
                BiometricPrompt.PromptInfo info = new BiometricPrompt.PromptInfo.Builder()
                        .setTitle(title == null || title.isEmpty() ? "A&M OS" : title)
                        .setSubtitle("Touche le capteur à l'arrière")
                        .setNegativeButtonText("Utiliser le code")
                        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                        .build();
                p.authenticate(info);
            } catch (Exception e) { cb(id, "false"); }
        });
    }

    // ---------- lampe torche ----------
    @JavascriptInterface public String torch(boolean on) {
        try {
            CameraManager cm = (CameraManager) act.getSystemService(Context.CAMERA_SERVICE);
            if (torchId == null) {
                for (String id : cm.getCameraIdList()) {
                    CameraCharacteristics c = cm.getCameraCharacteristics(id);
                    Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
                    Integer face = c.get(CameraCharacteristics.LENS_FACING);
                    if (Boolean.TRUE.equals(flash) && face != null && face == CameraCharacteristics.LENS_FACING_BACK) { torchId = id; break; }
                }
            }
            if (torchId == null) return "0";
            cm.setTorchMode(torchId, on);
            torchOn = on;
            return "1";
        } catch (Exception e) { return "0"; }
    }
    @JavascriptInterface public String torchState() { return torchOn ? "1" : "0"; }

    // ---------- apps Android ----------
    @JavascriptInterface public void apps(final String id) {
        bg.execute(() -> {
            try {
                PackageManager pm = act.getPackageManager();
                Intent i = new Intent(Intent.ACTION_MAIN); i.addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
                Collections.sort(list, (a, b) -> a.loadLabel(pm).toString().compareToIgnoreCase(b.loadLabel(pm).toString()));
                JSONArray arr = new JSONArray();
                for (ResolveInfo r : list) {
                    String pkg = r.activityInfo.packageName;
                    if (pkg.equals(act.getPackageName())) continue;
                    JSONObject o = new JSONObject();
                    o.put("n", r.loadLabel(pm).toString());
                    o.put("p", pkg);
                    o.put("c", r.activityInfo.name);
                    o.put("i", iconFor(pkg, r.loadIcon(pm)));
                    arr.put(o);
                }
                cb(id, arr.toString());
            } catch (Exception e) { cb(id, "[]"); }
        });
    }
    @JavascriptInterface public String launch(String pkg, String cls) {
        try {
            Intent i;
            if (cls != null && !cls.isEmpty()) {
                i = new Intent(Intent.ACTION_MAIN); i.addCategory(Intent.CATEGORY_LAUNCHER);
                i.setComponent(new ComponentName(pkg, cls));
            } else i = act.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) return "0";
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            act.startActivity(i);
            return "1";
        } catch (Exception e) { return "0"; }
    }
    @JavascriptInterface public void appInfo(String pkg) {
        try {
            act.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) { }
    }
    @JavascriptInterface public void uninstall(String pkg) {
        try {
            act.startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception ignored) { }
    }

    static String iconFor(String pkg, Drawable d) {
        synchronized (iconCache) { if (iconCache.containsKey(pkg)) return iconCache.get(pkg); }
        String s = "";
        try {
            int size = 96;
            Bitmap bm = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bm);
            if (d instanceof BitmapDrawable && ((BitmapDrawable) d).getBitmap() != null) {
                c.drawBitmap(Bitmap.createScaledBitmap(((BitmapDrawable) d).getBitmap(), size, size, true), 0, 0, null);
            } else { d.setBounds(0, 0, size, size); d.draw(c); }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, out);
            s = "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Exception ignored) { }
        synchronized (iconCache) { iconCache.put(pkg, s); }
        return s;
    }

    // ---------- réglages Android ----------
    @JavascriptInterface public void openSettings(String what) {
        String action;
        switch (what == null ? "" : what) {
            case "wifi": action = Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS; break;
            case "internet": action = Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_INTERNET_CONNECTIVITY : Settings.ACTION_WIRELESS_SETTINGS; break;
            case "volume": action = Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_VOLUME : Settings.ACTION_SOUND_SETTINGS; break;
            case "bt": action = Settings.ACTION_BLUETOOTH_SETTINGS; break;
            case "display": action = Settings.ACTION_DISPLAY_SETTINGS; break;
            case "sound": action = Settings.ACTION_SOUND_SETTINGS; break;
            case "apps": action = Settings.ACTION_APPLICATION_SETTINGS; break;
            case "home": action = Settings.ACTION_HOME_SETTINGS; break;
            case "notif": action = "android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"; break;
            case "dnd": action = Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS; break;
            case "battery": action = Intent.ACTION_POWER_USAGE_SUMMARY; break;
            case "storage": action = Settings.ACTION_INTERNAL_STORAGE_SETTINGS; break;
            case "about": action = Settings.ACTION_DEVICE_INFO_SETTINGS; break;
            case "date": action = Settings.ACTION_DATE_SETTINGS; break;
            case "lang": action = Settings.ACTION_LOCALE_SETTINGS; break;
            case "security": action = Settings.ACTION_SECURITY_SETTINGS; break;
            case "dev": action = Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS; break;
            case "usage": action = Settings.ACTION_USAGE_ACCESS_SETTINGS; break;
            case "writesettings": {
                try {
                    act.startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + act.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception ignored) { }
                return;
            }
            default: action = Settings.ACTION_SETTINGS;
        }
        try { act.startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (Exception e) {
            try { act.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) { }
        }
    }

    // ---------- écran ----------
    @JavascriptInterface public void setBrightness(final int pct) {
        act.runOnUiThread(() -> {
            WindowManager.LayoutParams lp = act.getWindow().getAttributes();
            lp.screenBrightness = pct < 0 ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : Math.max(0.02f, Math.min(1f, pct / 100f));
            act.getWindow().setAttributes(lp);
        });
        if (pct >= 0 && Settings.System.canWrite(act)) {
            try {
                Settings.System.putInt(act.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                Settings.System.putInt(act.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, Math.round(Math.max(2, pct) * 2.55f));
            } catch (Exception ignored) { }
        }
    }
    @JavascriptInterface public String canWriteSettings() { return Settings.System.canWrite(act) ? "1" : "0"; }
    @JavascriptInterface public String autoRotate() {
        try { return Settings.System.getInt(act.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION) == 1 ? "1" : "0"; }
        catch (Exception e) { return "0"; }
    }
    @JavascriptInterface public String setAutoRotate(boolean on) {
        if (!Settings.System.canWrite(act)) return "0";
        try { Settings.System.putInt(act.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, on ? 1 : 0); return "1"; }
        catch (Exception e) { return "0"; }
    }
    @JavascriptInterface public void keepScreenOn(final boolean on) {
        act.runOnUiThread(() -> {
            if (on) act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else act.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        });
    }
    @JavascriptInterface public void hideBars(boolean on) {
        prefs(act).edit().putBoolean("hideBars", on).apply();
        act.runOnUiThread(act::immersive);
    }

    // ---------- son ----------
    private int stream(String s) {
        switch (s == null ? "" : s) {
            case "ring": return AudioManager.STREAM_RING;
            case "alarm": return AudioManager.STREAM_ALARM;
            case "notif": return AudioManager.STREAM_NOTIFICATION;
            default: return AudioManager.STREAM_MUSIC;
        }
    }
    @JavascriptInterface public String volume(String s) {
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        int st = stream(s);
        return String.valueOf(Math.round(100f * am.getStreamVolume(st) / Math.max(1, am.getStreamMaxVolume(st))));
    }
    @JavascriptInterface public String setVolume(String s, int pct) {
        try {
            AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
            int st = stream(s);
            am.setStreamVolume(st, Math.round(am.getStreamMaxVolume(st) * pct / 100f), 0);
            return "1";
        } catch (Exception e) { return "0"; }
    }
    @JavascriptInterface public String ringer() {
        AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
        int m = am.getRingerMode();
        return m == AudioManager.RINGER_MODE_SILENT ? "silent" : m == AudioManager.RINGER_MODE_VIBRATE ? "vibrate" : "normal";
    }
    @JavascriptInterface public String setRinger(String mode) {
        try {
            AudioManager am = (AudioManager) act.getSystemService(Context.AUDIO_SERVICE);
            am.setRingerMode("silent".equals(mode) ? AudioManager.RINGER_MODE_SILENT
                    : "vibrate".equals(mode) ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_NORMAL);
            return "1";
        } catch (Exception e) { return "0"; }
    }
    @JavascriptInterface public String dndAccess() {
        NotificationManager nm = (NotificationManager) act.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm.isNotificationPolicyAccessGranted() ? "1" : "0";
    }
    @JavascriptInterface public String setDnd(boolean on) {
        NotificationManager nm = (NotificationManager) act.getSystemService(Context.NOTIFICATION_SERVICE);
        if (!nm.isNotificationPolicyAccessGranted()) return "0";
        nm.setInterruptionFilter(on ? NotificationManager.INTERRUPTION_FILTER_PRIORITY : NotificationManager.INTERRUPTION_FILTER_ALL);
        return "1";
    }

    // ---------- connexions ----------
    @JavascriptInterface public String wifi() {
        try {
            JSONObject o = new JSONObject();
            WifiManager wm = (WifiManager) act.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            o.put("on", wm != null && wm.isWifiEnabled());
            ConnectivityManager cm = (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
            o.put("connected", nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI));
            o.put("online", nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET));
            if (wm != null && wm.getConnectionInfo() != null)
                o.put("level", WifiManager.calculateSignalLevel(wm.getConnectionInfo().getRssi(), 4));
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }
    @JavascriptInterface public String bluetooth() {
        BluetoothAdapter b = BluetoothAdapter.getDefaultAdapter();
        if (b == null) return "none";
        try { return b.isEnabled() ? "1" : "0"; } catch (SecurityException e) { return "0"; }
    }
    @SuppressWarnings("deprecation")
    @JavascriptInterface public String setBluetooth(boolean on) {
        BluetoothAdapter b = BluetoothAdapter.getDefaultAdapter();
        if (b == null) return "0";
        try {
            if (Build.VERSION.SDK_INT >= 31 && ContextCompat.checkSelfPermission(act, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(act, new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT);
                return "0";
            }
            if (Build.VERSION.SDK_INT >= 33) { openSettings("bt"); return "0"; }
            boolean ok = on ? b.enable() : b.disable();
            return ok ? "1" : "0";
        } catch (Exception e) { openSettings("bt"); return "0"; }
    }

    // ---------- infos appareil ----------
    @JavascriptInterface public String device() {
        try {
            JSONObject o = new JSONObject();
            o.put("model", Build.MANUFACTURER + " " + Build.MODEL);
            o.put("device", Build.DEVICE);
            o.put("android", Build.VERSION.RELEASE);
            o.put("sdk", Build.VERSION.SDK_INT);
            o.put("build", Build.DISPLAY);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            ((ActivityManager) act.getSystemService(Context.ACTIVITY_SERVICE)).getMemoryInfo(mi);
            o.put("ramTotal", mi.totalMem); o.put("ramFree", mi.availMem);
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            o.put("diskTotal", fs.getTotalBytes()); o.put("diskFree", fs.getAvailableBytes());
            Intent bat = act.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int lvl = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), sc = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                o.put("battery", Math.round(100f * lvl / Math.max(1, sc)));
                o.put("charging", bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0);
                o.put("temp", bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0);
                int h = bat.getIntExtra(BatteryManager.EXTRA_HEALTH, 0);
                o.put("health", h == BatteryManager.BATTERY_HEALTH_GOOD ? "Bonne" : h == BatteryManager.BATTERY_HEALTH_OVERHEAT ? "Surchauffe"
                        : h == BatteryManager.BATTERY_HEALTH_DEAD ? "Usée" : "Inconnue");
                o.put("voltage", bat.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0));
            }
            o.put("uptime", SystemClock.elapsedRealtime());
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    // ---------- écran de verrouillage Android ----------
    /** "none" = déverrouillé, "swipe" = verrouillé sans code, "secure" = code / empreinte Android */
    @JavascriptInterface public String keyguard() {
        KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
        if (km == null || !km.isKeyguardLocked()) return "none";
        return km.isKeyguardSecure() ? "secure" : "swipe";
    }
    @JavascriptInterface public String androidLockSecure() {
        KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isDeviceSecure() ? "1" : "0";
    }
    /** Retire l'écran de verrouillage Android (demande le code / l'empreinte Android s'il y en a un). */
    @JavascriptInterface public void dismissKeyguard(final String id) {
        act.runOnUiThread(() -> {
            KeyguardManager km = (KeyguardManager) act.getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null || !km.isKeyguardLocked()) { cb(id, "true"); return; }
            if (Build.VERSION.SDK_INT >= 26) {
                km.requestDismissKeyguard(act, new KeyguardManager.KeyguardDismissCallback() {
                    @Override public void onDismissSucceeded() { cb(id, "true"); }
                    @Override public void onDismissCancelled() { cb(id, "false"); }
                    @Override public void onDismissError() { cb(id, "false"); }
                });
            } else {
                act.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
                cb(id, "true");
            }
        });
    }

    // ---------- apps récentes (vraies apps Android) ----------
    @JavascriptInterface public String usageAccess() {
        try {
            AppOpsManager ops = (AppOpsManager) act.getSystemService(Context.APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), act.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED ? "1" : "0";
        } catch (Exception e) { return "0"; }
    }
    /** Apps utilisées récemment (dernières `hours` heures), les plus récentes d'abord. */
    @JavascriptInterface public void recentApps(final String id, final int hours) {
        bg.execute(() -> {
            try {
                UsageStatsManager um = (UsageStatsManager) act.getSystemService(Context.USAGE_STATS_SERVICE);
                long now = System.currentTimeMillis(), from = now - Math.max(1, hours) * 3600000L;
                List<UsageStats> stats = um.queryUsageStats(UsageStatsManager.INTERVAL_BEST, from, now);
                PackageManager pm = act.getPackageManager();
                // apps qui ont un écran d'accueil à exclure (launchers) et apps lançables
                Intent home = new Intent(Intent.ACTION_MAIN); home.addCategory(Intent.CATEGORY_HOME);
                java.util.Set<String> homes = new java.util.HashSet<>();
                for (ResolveInfo r : pm.queryIntentActivities(home, 0)) homes.add(r.activityInfo.packageName);
                java.util.Map<String, UsageStats> best = new java.util.HashMap<>();
                if (stats != null) for (UsageStats u : stats) {
                    if (u.getLastTimeUsed() < from || u.getTotalTimeInForeground() <= 0) continue;
                    UsageStats b = best.get(u.getPackageName());
                    if (b == null || u.getLastTimeUsed() > b.getLastTimeUsed()) best.put(u.getPackageName(), u);
                }
                java.util.List<UsageStats> list = new java.util.ArrayList<>(best.values());
                Collections.sort(list, (a, b) -> Long.compare(b.getLastTimeUsed(), a.getLastTimeUsed()));
                JSONArray arr = new JSONArray();
                for (UsageStats u : list) {
                    String pkg = u.getPackageName();
                    if (pkg.equals(act.getPackageName()) || homes.contains(pkg) || pkg.equals("com.android.systemui")) continue;
                    Intent li = pm.getLaunchIntentForPackage(pkg);
                    if (li == null) continue;
                    JSONObject o = new JSONObject();
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    o.put("n", pm.getApplicationLabel(ai).toString());
                    o.put("p", pkg);
                    o.put("c", li.getComponent() != null ? li.getComponent().getClassName() : "");
                    o.put("t", u.getLastTimeUsed());
                    o.put("i", iconFor(pkg, pm.getApplicationIcon(ai)));
                    arr.put(o);
                    if (arr.length() >= 15) break;
                }
                cb(id, arr.toString());
            } catch (Exception e) { cb(id, "null"); }
        });
    }
    /** Arrête une app en arrière-plan (comme la fermer depuis les apps récentes). */
    @JavascriptInterface public String killApp(String pkg) {
        try {
            ((ActivityManager) act.getSystemService(Context.ACTIVITY_SERVICE)).killBackgroundProcesses(pkg);
            return "1";
        } catch (Exception e) { return "0"; }
    }

    // ---------- notifications système ----------
    @JavascriptInterface public String notifAccess() {
        return NotificationManagerCompat.getEnabledListenerPackages(act).contains(act.getPackageName()) ? "1" : "0";
    }
    @JavascriptInterface public String notifs() { return NotifService.listJson(act); }
    @JavascriptInterface public String notifOpen(String key) { return NotifService.open(key) ? "1" : "0"; }
    @JavascriptInterface public void notifDismiss(String key) { NotifService.dismiss(key); }
    @JavascriptInterface public void notifClearAll() { NotifService.clearAll(); }
}
