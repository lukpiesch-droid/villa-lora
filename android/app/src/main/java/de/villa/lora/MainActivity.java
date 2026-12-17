package de.villa.lora;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.Uri;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Villa Stoddard LoRa – Android-App (Aufbau wie Garage Tobi).
 *
 * Zu Hause: verbindet sich NUR für diese App mit dem WLAN "Villa Stoddard LoRa"
 * (WifiNetworkSpecifier) und zeigt die Oberfläche der Villa (http://192.168.4.1).
 * Unterwegs: ist das WLAN nicht in Reichweite, wechselt die App von selbst auf den
 * Fernzugriff (https://lukpiesch-droid.github.io/villa-lora/, über Broker + Gateway + LoRa).
 * Im Fernzugriff prüft sie jede Minute, ob das Villa-WLAN wieder da ist.
 */
public class MainActivity extends Activity {
    private static final int BG = 0xFF03111D;
    private static final int REQ_FILE = 7;
    static final String SSID_STANDARD = "Villa Stoddard LoRa";
    static final String REMOTE_BASE = "https://lukpiesch-droid.github.io/villa-lora/";
    static final String APK_URL = "https://lukpiesch-droid.github.io/villa-lora/app/VillaStoddardLoRa.apk";
    static final String VER_URL = "https://lukpiesch-droid.github.io/villa-lora/app/version.json";

    private WebView web;
    private LinearLayout overlay;
    private TextView status;
    private TextView modeBtn;
    private ConnectivityManager cm;
    private ConnectivityManager.NetworkCallback cb;
    private Network net;
    private SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean loaded = false;
    private ValueCallback<Uri[]> fileCb;
    private boolean remoteMode = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences("villalora", MODE_PRIVATE);
        cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        web = new WebView(this);
        web.setBackgroundColor(BG);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                String h = u.getHost();
                if (h != null && h.startsWith("192.168.")) {
                    // Link "Direkt mit Villa verbinden" aus dem Fernzugriff -> über das Villa-WLAN
                    if (remoteMode) {
                        ui.post(() -> connect());
                        return true;
                    }
                    return false;
                }
                if ("lukpiesch-droid.github.io".equals(h) && u.getPath() != null && u.getPath().startsWith("/villa-lora")
                        && !u.getPath().endsWith(".apk")) {
                    if (!remoteMode) {
                        ui.post(() -> openRemote());
                        return true;
                    }
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (ActivityNotFoundException ignored) {
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) {
                    loaded = false;
                    showOverlay(remoteMode ? "Fernzugriff nicht erreichbar.\nHat das Handy Internet?"
                            : "Villa nicht erreichbar.\nIst der ESP32 eingeschaltet?", true);
                }
            }

            @Override
            public void onPageFinished(WebView v, String url) {
                loaded = true;
                // Teilen (Einmal-Codes) über das Android-Teilen-Menü
                v.evaluateJavascript("if(window.VillaApp){navigator.share=function(d){d=d||{};"
                        + "VillaApp.share([d.title,d.text,d.url].filter(Boolean).join('\\n'));return Promise.resolve()};"
                        + "navigator.canShare=function(){return true}}", null);
                if (remoteMode && url != null && url.contains("#einrichtung=")) prefs.edit().putBoolean("linkUsed", true).apply();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cbk, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cbk;
                try {
                    startActivityForResult(p.createIntent(), REQ_FILE);
                } catch (ActivityNotFoundException ex) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "VillaApp");
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));

        // Kleiner Knopf unten rechts: Menü (WLAN / Internet / Einstellungen / App teilen)
        modeBtn = new TextView(this);
        modeBtn.setText("☰");
        modeBtn.setTextSize(20);
        modeBtn.setTextColor(0xFFE6EEFF);
        modeBtn.setGravity(Gravity.CENTER);
        GradientDrawable mg = new GradientDrawable();
        mg.setShape(GradientDrawable.OVAL);
        mg.setColor(0xCC10283A);
        modeBtn.setBackground(mg);
        FrameLayout.LayoutParams mlp = new FrameLayout.LayoutParams(dp(46), dp(46));
        mlp.gravity = Gravity.BOTTOM | Gravity.END;
        mlp.setMargins(0, 0, dp(14), dp(18));
        modeBtn.setOnClickListener(v -> showMenu());
        root.addView(modeBtn, mlp);

        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setGravity(Gravity.CENTER);
        overlay.setBackgroundColor(BG);
        int pad = dp(28);
        overlay.setPadding(pad, pad, pad, pad);

        TextView title = new TextView(this);
        title.setText("Villa Stoddard LoRa");
        title.setTextColor(0xFFF7F9FC);
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        overlay.addView(title);

        status = new TextView(this);
        status.setTextColor(0xFF91A2B5);
        status.setTextSize(17);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(14), 0, dp(26));
        overlay.addView(status);

        overlay.addView(button("Mit Villa-WLAN verbinden", true, v -> connect()));
        overlay.addView(button("Über Internet öffnen", false, v -> openRemote()));
        overlay.addView(button("Einstellungen", false, v -> askSettings(false)));
        overlay.addView(button("App-Link teilen", false, v -> shareText(appShareText())));
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);

        if (prefs.getString("pass", "").isEmpty()) askSettings(true);
        else connect();
        ui.postDelayed(() -> checkAppUpdate(false), 4000);
    }

    /** Von der Web-Oberfläche aufrufbar. */
    private class Bridge {
        @JavascriptInterface
        public void share(String text) {
            ui.post(() -> shareText(text));
        }

        @JavascriptInterface
        public String version() {
            return appVersion();
        }

        @JavascriptInterface
        public void openUrl(String u) {
            ui.post(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
                } catch (ActivityNotFoundException ignored) {
                }
            });
        }
    }

    private void shareText(String text) {
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(i, "Teilen"));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private String appShareText() {
        return "App „Villa Stoddard LoRa“ für Android herunterladen:\n" + APK_URL
                + "\n\nNach dem Installieren WLAN-Passwort eintragen und als Gast oder mit Einmal-Code anmelden.";
    }

    private void showMenu() {
        String[] punkte = {
                remoteMode ? "Mit Villa-WLAN verbinden" : "Über Internet öffnen",
                "Neu laden",
                "Einstellungen",
                "App-Link teilen",
                "Nach App-Update suchen (" + appVersion() + ")"
        };
        new AlertDialog.Builder(this)
                .setTitle(remoteMode ? "Verbunden über Internet" : (net != null ? "Verbunden über WLAN" : "Villa Stoddard LoRa"))
                .setItems(punkte, (d, w) -> {
                    if (w == 0) {
                        if (remoteMode) connect();
                        else openRemote();
                    } else if (w == 1) {
                        loaded = false;
                        web.reload();
                    } else if (w == 2) askSettings(false);
                    else if (w == 3) shareText(appShareText());
                    else checkAppUpdate(true);
                })
                .show();
    }

    String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    long appCode() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
        } catch (Exception e) {
            return 0;
        }
    }

    /** App-Version über ein Netz MIT Internet prüfen (die App hängt evtl. am Villa-WLAN ohne Internet). */
    void checkAppUpdate(boolean manuell) {
        if (!manuell) {
            long zuletzt = prefs.getLong("updCheck", 0);
            if (System.currentTimeMillis() - zuletzt < 12L * 3600L * 1000L) return;
        }
        NetworkRequest req = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                .build();
        final boolean[] done = {false};
        ConnectivityManager.NetworkCallback c = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network n) {
                if (done[0]) return;
                done[0] = true;
                final ConnectivityManager.NetworkCallback self = this;
                new Thread(() -> {
                    long code = -1;
                    String name = "";
                    try {
                        java.net.HttpURLConnection h = (java.net.HttpURLConnection) n.openConnection(new java.net.URL(VER_URL + "?t=" + System.currentTimeMillis()));
                        h.setConnectTimeout(8000);
                        h.setReadTimeout(8000);
                        h.setUseCaches(false);
                        java.io.InputStream in = h.getInputStream();
                        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                        byte[] buf = new byte[2048];
                        int k;
                        while ((k = in.read(buf)) > 0) bo.write(buf, 0, k);
                        in.close();
                        org.json.JSONObject o = new org.json.JSONObject(bo.toString("UTF-8"));
                        code = o.optLong("code", -1);
                        name = o.optString("name");
                        prefs.edit().putLong("updCheck", System.currentTimeMillis()).apply();
                    } catch (Exception ignored) {
                    }
                    try {
                        cm.unregisterNetworkCallback(self);
                    } catch (Exception ignored) {
                    }
                    final long fc = code;
                    final String fn = name;
                    ui.post(() -> updateErgebnis(fc, fn, manuell));
                }).start();
            }

            @Override
            public void onUnavailable() {
                if (manuell) ui.post(() -> updateErgebnis(-1, "", true));
            }
        };
        try {
            cm.requestNetwork(req, c, 10000);
        } catch (Exception e) {
            if (manuell) updateErgebnis(-1, "", true);
        }
    }

    private void updateErgebnis(long code, String name, boolean manuell) {
        if (isFinishing()) return;
        if (code > appCode()) {
            new AlertDialog.Builder(this)
                    .setTitle("Neue App-Version " + name)
                    .setMessage("Installiert ist " + appVersion() + ". Jetzt herunterladen?\n(Die Datei öffnet sich im Browser, danach installieren.)")
                    .setPositiveButton("Herunterladen", (d, w) -> openUrlExtern(APK_URL))
                    .setNegativeButton("Später", null)
                    .show();
        } else if (manuell) {
            new AlertDialog.Builder(this)
                    .setTitle("App-Update")
                    .setMessage(code < 0 ? "Keine Internet-Verbindung – bitte später nochmal." : "Die App ist aktuell (" + appVersion() + ").")
                    .setPositiveButton("OK", null)
                    .show();
        }
    }

    private void openUrlExtern(String u) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    /** Fernzugriff: App vom Villa-WLAN lösen und die Fernzugriff-Seite übers Internet laden. */
    private void openRemote() {
        String link = prefs.getString("remote", "");
        String ziel = (!link.isEmpty() && !prefs.getBoolean("linkUsed", false)) ? link : REMOTE_BASE;
        release();
        remoteMode = true;
        loaded = false;
        hideOverlay();
        web.loadUrl(ziel);
        scheduleLocalCheck();
    }

    private final Runnable localCheck = () -> {
        if (remoteMode && cb == null && hasWindowFocus()) connect(true);
        scheduleLocalCheck();
    };

    private void scheduleLocalCheck() {
        ui.removeCallbacks(localCheck);
        if (remoteMode) ui.postDelayed(localCheck, 60000);
    }

    private Button button(String text, boolean primary, View.OnClickListener l) {
        Button bt = new Button(this);
        bt.setText(text);
        bt.setAllCaps(false);
        bt.setTextSize(17);
        bt.setTextColor(primary ? Color.WHITE : 0xFFE6EEFF);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(16));
        g.setColor(primary ? 0xFF2EA8FF : 0xFF10283A);
        bt.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(270), dp(54));
        lp.topMargin = dp(10);
        bt.setLayoutParams(lp);
        bt.setOnClickListener(l);
        return bt;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private String ssid() {
        return prefs.getString("ssid", SSID_STANDARD);
    }

    private String url() {
        return prefs.getString("url", "http://192.168.4.1/");
    }

    private void showOverlay(String msg, boolean buttons) {
        ui.post(() -> {
            status.setText(msg);
            for (int i = 2; i < overlay.getChildCount(); i++)
                overlay.getChildAt(i).setVisibility(buttons ? View.VISIBLE : View.GONE);
            overlay.setVisibility(View.VISIBLE);
            modeBtn.setVisibility(View.GONE);
        });
    }

    private void hideOverlay() {
        ui.post(() -> {
            overlay.setVisibility(View.GONE);
            modeBtn.setVisibility(View.VISIBLE);
        });
    }

    private void release() {
        if (cb != null) {
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (Exception ignored) {
            }
            cb = null;
        }
        cm.bindProcessToNetwork(null);
        net = null;
    }

    private void connect() {
        connect(false);
    }

    /**
     * Mit dem Villa-WLAN verbinden. Nicht in Reichweite -> von selbst Fernzugriff übers Internet.
     * silent: im Fernzugriff im Hintergrund prüfen, ob das WLAN wieder da ist (nur bei Erfolg umschalten).
     */
    private void connect(boolean silent) {
        String pass = prefs.getString("pass", "");
        if (pass.isEmpty()) {
            if (!silent) askSettings(true);
            return;
        }
        if (silent) {
            if (cb != null) {
                try {
                    cm.unregisterNetworkCallback(cb);
                } catch (Exception ignored) {
                }
                cb = null;
            }
        } else {
            release();
            remoteMode = false;
            ui.removeCallbacks(localCheck);
            showOverlay("Verbinde mit WLAN „" + ssid() + "“ …", false);
        }
        WifiNetworkSpecifier.Builder sb = new WifiNetworkSpecifier.Builder().setSsid(ssid());
        sb.setWpa2Passphrase(pass);
        NetworkRequest req = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(sb.build())
                .build();
        cb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network n) {
                net = n;
                cm.bindProcessToNetwork(n);
                final boolean wasRemote = remoteMode;
                ui.post(() -> {
                    remoteMode = false;
                    ui.removeCallbacks(localCheck);
                    hideOverlay();
                    if (!loaded || wasRemote) {
                        loaded = false;
                        web.loadUrl(url());
                    } else web.reload();
                });
            }

            @Override
            public void onUnavailable() {
                cb = null;
                if (silent) return;   // im Fernzugriff bleiben
                showOverlay("„" + ssid() + "“ nicht in Reichweite –\nverbinde über Internet …", false);
                ui.postDelayed(MainActivity.this::openRemote, 700);
            }

            @Override
            public void onLost(Network n) {
                if (net != null && net.equals(n)) {
                    cm.bindProcessToNetwork(null);
                    net = null;
                    showOverlay("„" + ssid() + "“ verloren –\nverbinde über Internet …", false);
                    ui.postDelayed(MainActivity.this::openRemote, 700);
                }
            }
        };
        try {
            cm.requestNetwork(req, cb, silent ? 6000 : 10000);
        } catch (Exception e) {
            cb = null;
            if (!silent) showOverlay("WLAN konnte nicht angefordert werden:\n" + e.getMessage(), true);
        }
    }

    private void askSettings(boolean first) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = dp(20);
        box.setPadding(p, dp(8), p, 0);

        final EditText ssid = new EditText(this);
        ssid.setHint("WLAN-Name");
        ssid.setText(ssid());
        ssid.setSingleLine(true);
        box.addView(ssid);

        final EditText pass = new EditText(this);
        pass.setHint("WLAN-Passwort");
        pass.setText(prefs.getString("pass", ""));
        pass.setSingleLine(true);
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        box.addView(pass);

        final EditText link = new EditText(this);
        link.setHint("Fernzugriff-Link (optional, …#einrichtung=…)");
        link.setText(prefs.getString("remote", ""));
        link.setSingleLine(true);
        link.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        box.addView(link);

        new AlertDialog.Builder(this)
                .setTitle(first ? "Villa Stoddard LoRa einrichten" : "Einstellungen")
                .setMessage("WLAN-Passwort der Villa (wie auf dem QR-Blatt). Den Fernzugriff-Link bekommst du vom Admin – ohne Link kannst du ihn auch später auf der Internet-Seite einfügen.")
                .setView(box)
                .setPositiveButton("Speichern", (dlg, w) -> {
                    String l = link.getText().toString().trim();
                    if (!l.isEmpty() && !l.startsWith(REMOTE_BASE)) l = "";
                    boolean neuerLink = !l.equals(prefs.getString("remote", ""));
                    SharedPreferences.Editor e = prefs.edit()
                            .putString("ssid", ssid.getText().toString().trim().isEmpty() ? SSID_STANDARD : ssid.getText().toString().trim())
                            .putString("pass", pass.getText().toString())
                            .putString("remote", l);
                    if (neuerLink) e.putBoolean("linkUsed", false);
                    e.apply();
                    loaded = false;
                    if (neuerLink && !l.isEmpty()) openRemote();
                    else connect();
                })
                .setNegativeButton(first ? "Später" : "Abbrechen", (dlg, w) -> {
                    if (first) showOverlay("Bitte WLAN-Passwort eintragen\noder „Über Internet öffnen“.", true);
                })
                .show();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
            return;
        }
        super.onActivityResult(req, res, data);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (prefs.getString("pass", "").isEmpty()) return;
        if (!remoteMode && net == null && cb == null) connect();
        else if (remoteMode && cb == null) connect(true);   // zurück ins Villa-WLAN, wenn wieder in Reichweite
    }

    @Override
    public void onBackPressed() {
        if (overlay.getVisibility() != View.VISIBLE && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        release();
        web.destroy();
        super.onDestroy();
    }
}
