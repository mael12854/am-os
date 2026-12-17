package fr.amos.launcher;

import android.Manifest;
import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.PermissionRequest;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.view.Gravity;
import android.content.pm.PackageInfo;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

/**
 * A&M OS — launcher Android.
 * Remplace l'écran d'accueil et affiche A&M OS en plein écran,
 * avec un pont natif (empreinte, flash, apps, réglages, notifications).
 */
public class MainActivity extends AppCompatActivity {

    public static final String HOME_URL = "https://am-os.vercel.app/";
    private static final String HOST = "am-os.vercel.app";
    private static final int REQ_CAMERA = 42;

    static MainActivity current;
    WebView web;
    TextView diag;
    private final StringBuilder errors = new StringBuilder();
    private PermissionRequest pendingRequest;

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        current = this;

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        // A&M OS s'affiche au-dessus de l'écran de verrouillage Android
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED);
        disableAndroidLock();
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }

        WebView.setWebContentsDebuggingEnabled(true);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        FrameLayout root = new FrameLayout(this);
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        diag = new TextView(this);
        diag.setTextColor(0xFFDDDDDD);
        diag.setTextSize(13);
        diag.setPadding(40, 140, 40, 40);
        diag.setGravity(Gravity.TOP);
        diag.setBackgroundColor(0xEE121215);
        diag.setText("A&M OS\nChargement…\n\nMoteur web : " + webViewVersion());
        diag.setOnClickListener(v -> diag.setVisibility(View.GONE));
        root.addView(diag, new FrameLayout.LayoutParams(-1, -1));
        setContentView(root);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setAllowFileAccess(false);
        s.setUserAgentString(s.getUserAgentString() + " AMOS-Launcher/1.1");

        web.addJavascriptInterface(new Bridge(this), "AMOSNative");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (HOST.equals(u.getHost())) return false;
                // Les liens externes s'ouvrent dans le navigateur, pas à la place du système
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) { }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) showOffline();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                // Vérifie qu'A&M OS a bien démarré ; sinon affiche le diagnostic
                view.postDelayed(() -> view.evaluateJavascript(
                        "(function(){var d=document.getElementById('device');return d?(d.offsetWidth+'x'+d.offsetHeight+' '+(window.__amosOk?'ok':'nojs')):'nodevice'})()",
                        r -> {
                            String res = r == null ? "" : r.replace("\"", "");
                            boolean good = res.endsWith(" ok") && !res.startsWith("0x") && !res.contains("x0 ");
                            if (good) diag.setVisibility(View.GONE);
                            else showDiag("Page : " + res);
                        }), 4000);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR && errors.length() < 1500) {
                    errors.append("• ").append(m.message()).append(" (ligne ").append(m.lineNumber()).append(")\n");
                }
                return false;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    boolean wantsCam = false;
                    for (String r : request.getResources())
                        if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) wantsCam = true;
                    if (!wantsCam) { request.deny(); return; }
                    if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA)
                            == PackageManager.PERMISSION_GRANTED) {
                        request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                    } else {
                        pendingRequest = request;
                        ActivityCompat.requestPermissions(MainActivity.this,
                                new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
                    }
                });
            }
        });

        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(HOME_URL);
        immersive();
        // MIUI remet parfois les barres : on les recache
        getWindow().getDecorView().setOnSystemUiVisibilityChangeListener(v -> {
            if ((v & View.SYSTEM_UI_FLAG_FULLSCREEN) == 0 && Bridge.prefHideBars(this))
                web.postDelayed(this::immersive, 1500);
        });
    }

    private String webViewVersion() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                PackageInfo p = WebView.getCurrentWebViewPackage();
                if (p != null) return p.packageName + " " + p.versionName;
            }
        } catch (Exception ignored) { }
        return "inconnu";
    }

    private void showDiag(String state) {
        runOnUiThread(() -> {
            diag.setVisibility(View.VISIBLE);
            diag.setText("A&M OS — diagnostic\n\nMoteur web : " + webViewVersion() + "\n" + state
                    + "\n\nErreurs :\n" + (errors.length() == 0 ? "aucune" : errors.toString())
                    + "\n\n(Fais une capture d'écran et envoie-la. Touche pour fermer.)");
        });
    }

    private void showOffline() {
        String html = "<html><body style='margin:0;background:#121215;color:#eee;font-family:sans-serif;"
                + "display:flex;flex-direction:column;align-items:center;justify-content:center;height:100vh;text-align:center'>"
                + "<h2 style='margin:0 0 8px'>A&amp;M OS</h2><p style='opacity:.7;margin:0 24px 24px'>"
                + "Pas de connexion pour le premier démarrage.<br>Connecte-toi au Wi-Fi.</p>"
                + "<button onclick=\"location.href='" + HOME_URL + "'\" style='padding:14px 28px;border-radius:24px;"
                + "border:0;font-size:16px'>Réessayer</button>"
                + "<button onclick='AMOSNative.openSettings(\"wifi\")' style='margin-top:12px;padding:12px 24px;"
                + "border-radius:24px;border:1px solid #555;background:none;color:#eee;font-size:15px'>Réglages Wi-Fi</button>"
                + "</body></html>";
        web.loadDataWithBaseURL(HOME_URL, html, "text/html", "utf-8", null);
    }

    /** Cache les barres Android : A&M OS dessine sa propre barre d'état. */
    void immersive() {
        View decor = getWindow().getDecorView();
        if (Bridge.prefHideBars(this)) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            decor.setSystemUiVisibility(flags);
            if (web != null) web.setSystemUiVisibility(flags);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        }
    }

    static android.app.KeyguardManager.KeyguardLock kgLock;

    /** Coupe l'écran « glisser pour déverrouiller » d'Android (seulement s'il n'y a pas de code Android). */
    @SuppressWarnings("deprecation")
    void disableAndroidLock() {
        try {
            android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(KEYGUARD_SERVICE);
            if (km == null || km.isDeviceSecure() || !Bridge.prefs(this).getBoolean("noAndroidLock", true)) return;
            if (kgLock == null) kgLock = km.newKeyguardLock("amos");
            kgLock.disableKeyguard();
        } catch (Exception ignored) { }
    }

    /** Envoie un appel JavaScript à A&M OS (depuis n'importe quel thread). */
    void js(final String code) {
        runOnUiThread(() -> { if (web != null) web.evaluateJavascript(code, null); });
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    @Override
    protected void onResume() {
        super.onResume();
        current = this;
        immersive();
        disableAndroidLock();
        js("window.amosResume&&amosResume()");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        // Bouton accueil pressé alors qu'on est déjà sur A&M OS
        js("window.amosHome&&amosHome()");
    }

    @SuppressLint("MissingSuperCall")
    @Override
    public void onBackPressed() {
        // Un launcher ne se ferme pas : A&M OS gère le retour
        js("window.amosBack&&amosBack()");
    }

    @Override
    public void onRequestPermissionsResult(int code, @NonNull String[] perms, @NonNull int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_CAMERA && pendingRequest != null) {
            if (res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED)
                pendingRequest.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
            else pendingRequest.deny();
            pendingRequest = null;
        }
        if (code == Bridge.REQ_BT) js("window.amosResume&&amosResume()");
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) web.saveState(out);
    }

    @Override
    protected void onDestroy() {
        if (current == this) current = null;
        super.onDestroy();
    }
}
