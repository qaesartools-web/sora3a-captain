package iq.sora3a.captain;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.core.content.FileProvider;

import com.google.firebase.messaging.FirebaseMessaging;

import org.json.JSONObject;

import java.io.File;

// تطبيق الكابتن: نفس صفحة الكابتن من الإنترنت (أي تحديث يوصل فوراً) + رنة أصلية من الأندرويد
public class MainActivity extends Activity {
    public static final String EXTRA_FROM_RING = "fromRing";
    public static volatile boolean inForeground = false;

    private static final String HOST = "qaesartools-web.github.io";
    private static final int REQ_NOTIF = 1, REQ_LOCATION = 2, REQ_FILE = 3;

    private WebView web;
    private volatile String pageUrl = "";   // الصفحة المفتوحة (دوال الجسر بخيط ثاني ما تكدر تسأل المتصفح)
    private ValueCallback<Uri[]> fileCallback;
    private Uri photoUri;
    private GeolocationPermissions.Callback geoCallback;
    private String geoOrigin;
    private boolean tokenWanted = false;
    private static java.lang.ref.WeakReference<MainActivity> live = new java.lang.ref.WeakReference<>(null);

    // وصل إشعار طلب والتطبيق مفتوح أو بالخلفية: نبلّغ الصفحة
    static void orderPushed() {
        MainActivity a = live.get();
        if (a == null || a.isDestroyed()) return;
        a.runOnUiThread(() -> { if (a.web != null) a.web.evaluateJavascript("window.__soraPush&&window.__soraPush()", null); });
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        handleRingIntent(getIntent());
        web = new WebView(this);
        live = new java.lang.ref.WeakReference<>(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false); // الرنة داخل التطبيق تشتغل بدون لمس
        s.setSupportMultipleWindows(false);
        s.setUserAgentString(s.getUserAgentString() + " SoraCaptainApp/" + BuildConfig.VERSION_NAME);
        web.addJavascriptInterface(new Bridge(), "SoraNative");
        web.addJavascriptInterface(new Remote(this, web, () -> pageUrl.startsWith("https://" + HOST + "/")), "SoraRemote");   // غرفة المطعم بالبرج

        web.setWebViewClient(new WebViewClient() {
            @Override public void onPageStarted(WebView v, String url, android.graphics.Bitmap icon) { pageUrl = url == null ? "" : url; }
            @Override public void doUpdateVisitedHistory(WebView v, String url, boolean reload) { pageUrl = url == null ? "" : url; }
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                String scheme = u.getScheme() == null ? "" : u.getScheme();
                if ("https".equals(scheme) && HOST.equals(u.getHost())) return false;   // https بس: صفحة http ممكن تنزوّر بالشبكة وتوصل لجسر التطبيق
                openExternal(u); // اتصال، واتساب، الخريطة… تفتح بتطبيقاتها
                return true;
            }

            // ماكو نت وماكو نسخة محفوظة (أول تشغيل): صفحة تعيد المحاولة وحدها بدل صفحة خطأ المتصفح
            @Override
            public void onReceivedError(WebView v, WebResourceRequest req, WebResourceError err) {
                if (req.isForMainFrame()) v.loadDataWithBaseURL(null, OFFLINE, "text/html", "utf-8", null);
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) { cb.invoke(origin, true, false); return; }
                geoOrigin = origin; geoCallback = cb;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOCATION);
            }

            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = cb;
                photoUri = null;
                // صورة التسليم (capture): تفتح الكاميرا مباشرة
                if (params.isCaptureEnabled()) {
                    Intent cam = cameraIntent();
                    if (cam != null) {
                        try { startActivityForResult(cam, REQ_FILE); return true; }
                        catch (ActivityNotFoundException ignored) { photoUri = null; }
                    }
                }
                try { startActivityForResult(params.createIntent(), REQ_FILE); }
                catch (ActivityNotFoundException e) { fileCallback = null; return false; }
                return true;
            }
        });

        // الرجوع لصفحة محفوظة: بس إذا كانت صفحة التطبيق (صفحة «ماكو نت» ما ترجع)
        android.webkit.WebBackForwardList back = state == null ? null : web.restoreState(state);
        String was = back == null || back.getCurrentItem() == null ? null : back.getCurrentItem().getUrl();
        if (was == null || !was.startsWith("https://" + HOST + "/")) web.loadUrl(BuildConfig.START_URL);
    }

    private static final String OFFLINE = "<html dir=rtl><meta name=viewport content='width=device-width'><body style='margin:0;height:100vh;display:flex;align-items:center;justify-content:center;background:#0B1220;color:#EEF2F7;font-family:sans-serif;text-align:center'>"
        + "<div style='padding:24px'><div style='font-size:52px'>📶</div><h2>ماكو نت هسه</h2>"
        + "<p style='color:#A9B5C6;line-height:1.8'>أول تشغيل لتطبيق الكابتن يحتاج إنترنت حتى ينحفظ بالتلفون.<br>بعدها ينفتح حتى لو انقطع النت — ونعيد المحاولة وحدنا.</p>"
        + "<button style='font-size:18px;padding:12px 28px;border:0;border-radius:14px;background:#16A34A;color:#fff' onclick=\"location.href='" + BuildConfig.START_URL + "'\">🔄 إعادة المحاولة</button>"
        + "</div><script>setTimeout(function(){location.href='" + BuildConfig.START_URL + "'},10000)</script></body></html>";

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleRingIntent(intent);
    }

    // فتح من إشعار الطلب: يشتغل فوق قفل الشاشة
    private void handleRingIntent(Intent intent) {
        if (intent == null || !intent.getBooleanExtra(EXTRA_FROM_RING, false)) return;
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true); }
    }

    @Override
    protected void onResume() {
        super.onResume();
        inForeground = true;
        stopRing();
        if (web != null) web.evaluateJavascript("window.__soraFg&&window.__soraFg(true)", null);
    }

    @Override
    protected void onPause() {
        super.onPause();
        inForeground = false;
        if (web != null) web.evaluateJavascript("window.__soraFg&&window.__soraFg(false)", null);
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(false); setTurnScreenOn(false); }
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        // ما نرجع لصفحة «ماكو نت» القديمة
        android.webkit.WebBackForwardList l = web.copyBackForwardList();
        int i = l.getCurrentIndex();
        if (i > 0 && String.valueOf(l.getItemAtIndex(i - 1).getUrl()).startsWith("https://")) web.goBack();
        else moveTaskToBack(true); // يبقى شغّال بالخلفية
    }

    // الكاميرا تحفظ الصورة بملف مؤقت داخل التطبيق
    private Intent cameraIntent() {
        try {
            File dir = new File(getCacheDir(), "photos");
            if (!dir.exists() && !dir.mkdirs()) return null;
            File f = new File(dir, "proof_" + System.currentTimeMillis() + ".jpg");
            photoUri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
            return new Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                    .putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            photoUri = null;
            return null;
        }
    }

    private void stopRing() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(PushService.RING_ID);
    }

    private boolean hasPerm(String p) {
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
    }

    private void openExternal(Uri u) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (ActivityNotFoundException ignored) {}
    }

    // ── الإشعارات: إذن + رمز FCM يرجع للصفحة ──
    private void startTokenFlow() {
        tokenWanted = true;
        if (Build.VERSION.SDK_INT >= 33 && !hasPerm(Manifest.permission.POST_NOTIFICATIONS)) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            return;
        }
        fetchToken();
    }

    private void fetchToken() {
        if (!tokenWanted) return;
        tokenWanted = false;
        try {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(t -> {
                if (t.isSuccessful() && t.getResult() != null) sendToken(t.getResult(), null);
                else sendToken(null, t.getException() != null ? String.valueOf(t.getException().getMessage()) : "no_token");
            });
        } catch (Exception e) {
            sendToken(null, String.valueOf(e.getMessage()));
        }
    }

    private void sendToken(String token, String err) {
        boolean allowed = Build.VERSION.SDK_INT < 33 || hasPerm(Manifest.permission.POST_NOTIFICATIONS);
        String js = "window.__soraNativeToken&&window.__soraNativeToken(" + JSONObject.quote(token == null ? "" : token) + ","
                + JSONObject.quote(err == null ? "" : err) + "," + allowed + ")";
        runOnUiThread(() -> web.evaluateJavascript(js, null));
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        super.onRequestPermissionsResult(code, perms, res);
        if (code == REQ_NOTIF) fetchToken();
        if (code == REQ_LOCATION && geoCallback != null) {
            boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
            geoCallback.invoke(geoOrigin, ok, false);
            geoCallback = null;
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (code == REQ_FILE && fileCallback != null) {
            if (photoUri != null) fileCallback.onReceiveValue(result == RESULT_OK ? new Uri[]{photoUri} : null);
            else fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            fileCallback = null;
            photoUri = null;
        }
    }

    // توفير البطارية يسكّر التطبيق بالخلفية ببعض التلفونات: نسأل الكابتن مرة وحدة يستثنيه
    private boolean batteryAsked = false;
    private void askBattery() {
        if (Build.VERSION.SDK_INT < 23 || batteryAsked || !inForeground) return;
        batteryAsked = true;
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        android.content.SharedPreferences p = getSharedPreferences("push", MODE_PRIVATE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName()) || p.getInt("batAsked", 0) >= 2) return;
        p.edit().putInt("batAsked", p.getInt("batAsked", 0) + 1).apply();
        try { startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName()))); }
        catch (Exception ignored) {}
    }

    // ── الجسر بين الصفحة والتطبيق ──
    class Bridge {
        @JavascriptInterface
        public void requestToken() { runOnUiThread(MainActivity.this::startTokenFlow); }

        // الطلبات اللي وصلت بالإشعارات (آخر ١٠ دقايق): [{o: الطلب, at: وقت الوصول}]
        @JavascriptInterface
        public String pushed() { return PushService.kept(MainActivity.this); }

        // الطلب انقبل أو انرفض أو انأخذ: ما نعرضه من جديد
        @JavascriptInterface
        public void orderDone(String id) { if (id != null) PushService.done(MainActivity.this, id); }

        // الخط المباشر (LineService): {"url","key"} أول ما الكابتن يصير متاح، وفارغ من يطلع أو يصير غير متاح
        @JavascriptInterface
        public void line(String json) {
            if (!pageUrl.startsWith("https://" + HOST + "/")) return;
            LineService.set(MainActivity.this, json);
            if (json != null && !json.isEmpty()) runOnUiThread(MainActivity.this::askBattery);
        }

        @JavascriptInterface
        public String version() { return BuildConfig.VERSION_NAME; }

        // يفتح إعدادات إشعارات التطبيق (لو الكابتن رفض الإذن)
        @JavascriptInterface
        public void openNotificationSettings() {
            runOnUiThread(() -> {
                Intent i;
                if (Build.VERSION.SDK_INT >= 26) i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                else i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
                try { startActivity(i); } catch (ActivityNotFoundException ignored) {}
            });
        }
    }
}
