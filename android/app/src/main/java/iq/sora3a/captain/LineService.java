package iq.sora3a.captain;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

// الخط المباشر ويّا سيرفر سرعة: الكابتن «متاح» والتطبيق بالخلفية أو مسكّر ← طلب مفتوح ينتظر، وأول ما يجي طلب يرجع فوراً ونرن.
//  إشعارات كوكل على النت الضعيف ممكن تسكت ربع ساعة والتلفون ما يدري إن اتصالها مات. هنا كل طلب عمره أقل من دقيقة:
//  إذا الاتصال مات نعرف ونفتح غيره، وأول ما الشبكة تتغيّر أو ترجع نفتح رأساً. الاثنين سوا (كوكل + الخط) وما يرن مرتين (PushService.incoming)
public class LineService extends Service {
    static final String PREF = "line";
    private static final int NOTE_ID = 4712;
    private static final int CONNECT_MS = 12_000, READ_MS = 45_000;      // السيرفر يجاوب كل 30 ثانية حتى لو ماكو شي
    private static final long MAX_MS = 14 * 3600_000L;                    // الكابتن نسى روحه «متاح»: نوقف بعد 14 ساعة بدون ما يفتح التطبيق
    private static final long[] BACKOFF = {1000, 2000, 4000, 8000, 15000, 25000};

    private volatile boolean run = false;
    private volatile int lastId = 0;
    private volatile HttpURLConnection conn;
    private final Object nap = new Object();
    private boolean kicked = false;
    private PowerManager.WakeLock lock;
    private ConnectivityManager.NetworkCallback netCb;

    // الصفحة تنطي الرابط والمفتاح أول ما الكابتن يصير متاح، وتنطي فارغ من يطلع أو يصير غير متاح
    static void set(Context c, String json) {
        SharedPreferences p = c.getSharedPreferences(PREF, MODE_PRIVATE);
        try {
            JSONObject o = json == null || json.isEmpty() ? null : new JSONObject(json);
            String url = o == null ? "" : o.optString("url"), key = o == null ? "" : o.optString("key");
            if (!url.startsWith("https://") || key.isEmpty()) { off(c); return; }
            p.edit().putString("url", url).putString("key", key).putLong("at", System.currentTimeMillis()).apply();
            start(c);
        } catch (Exception e) { off(c); }
    }

    static void off(Context c) {
        c.getSharedPreferences(PREF, MODE_PRIVATE).edit().clear().apply();
        try { c.stopService(new Intent(c, LineService.class)); } catch (Exception ignored) {}
    }

    // يشتغل إذا أكو مفتاح محفوظ: من الصفحة، من إشعار كوكل، أو بعد ما التلفون ينطفي ويشتغل
    static void start(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREF, MODE_PRIVATE);
        if (p.getString("key", "").isEmpty() || System.currentTimeMillis() - p.getLong("at", 0) > MAX_MS) return;
        try {
            Intent i = new Intent(c, LineService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
        } catch (Exception ignored) {}   // النظام ما يسمح من الخلفية بهاللحظة: إشعار كوكل يبقى شغّال، ونفتحه أول ما التطبيق ينفتح
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int id) {
        lastId = id;
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTE_ID, note(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            else startForeground(NOTE_ID, note());
        } catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
        if (!run) { run = true; watchNet(); new Thread(this::loop, "sora-line").start(); }
        else kick();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        run = false;
        if (netCb != null) { try { ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCb); } catch (Exception ignored) {} netCb = null; }
        kick();
        unlock();
        super.onDestroy();
    }

    private Notification note() {
        PendingIntent pi = PendingIntent.getActivity(this, 2, new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new NotificationCompat.Builder(this, App.CHANNEL_LINE)
                .setSmallIcon(R.drawable.ic_stat_order)
                .setColor(0xFF16A34A)
                .setContentTitle(getString(R.string.line_title))
                .setContentText(getString(R.string.line_text))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setOngoing(true).setShowWhen(false).setSilent(true)
                .setContentIntent(pi)
                .build();
    }

    // ── الشبكة رجعت أو تبدّلت (واي فاي ← بيانات): الاتصال القديم ميت، نفتح جديد هسه ──
    private void watchNet() {
        netCb = new ConnectivityManager.NetworkCallback() {
            private Network now;
            @Override public void onAvailable(Network n) { boolean other = !n.equals(now); now = n; if (other) kick(); }
            @Override public void onLost(Network n) { if (n.equals(now)) { now = null; kick(); } }
        };
        try { ((ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE)).registerDefaultNetworkCallback(netCb); } catch (Exception e) { netCb = null; }
    }

    private void kick() {
        final HttpURLConnection c = conn;
        if (c != null) new Thread(() -> { try { c.disconnect(); } catch (Exception ignored) {} }).start();   // القطع عملية شبكة: مو بخيط الواجهة
        synchronized (nap) { kicked = true; nap.notifyAll(); }
    }

    private void sleep(long ms) {
        long end = System.currentTimeMillis() + ms;
        synchronized (nap) {
            while (run && !kicked) { long left = end - System.currentTimeMillis(); if (left <= 0) break; try { nap.wait(left); } catch (InterruptedException e) { break; } }
            kicked = false;
        }
    }

    // والشاشة مطفية المعالج ينام وما نعرف إن الاتصال مات ← نمسكه صاحي طول ما الكابتن متاح
    private void hold() {
        try {
            if (lock == null) { lock = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sora3a:line"); lock.setReferenceCounted(false); }
            lock.acquire(3 * 60_000L);
        } catch (Exception ignored) {}
    }
    private void unlock() { try { if (lock != null && lock.isHeld()) lock.release(); } catch (Exception ignored) {} }

    private void loop() {
        SharedPreferences p = getSharedPreferences(PREF, MODE_PRIVATE);
        String seen = "", last = ""; int bad = 0; Set<String> open = new HashSet<>();
        int my = lastId;
        while (run) {
            my = lastId;
            String url = p.getString("url", ""), key = p.getString("key", "");
            if (key.isEmpty() || System.currentTimeMillis() - p.getLong("at", 0) > MAX_MS) break;
            if (!key.equals(last)) { last = key; seen = ""; }
            hold();
            int code = 0; JSONObject r = null;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(url + "?seen=" + URLEncoder.encode(seen, "UTF-8")).openConnection();
                conn = c;
                c.setConnectTimeout(CONNECT_MS); c.setReadTimeout(READ_MS); c.setUseCaches(false); c.setInstanceFollowRedirects(false);
                c.setRequestProperty("x-line", key);
                code = c.getResponseCode();
                if (code == 200) r = new JSONObject(read(c.getInputStream()));
            } catch (Exception e) { code = 0; r = null; }
            finally { HttpURLConnection c = conn; conn = null; if (c != null && r == null) { try { c.disconnect(); } catch (Exception ignored) {} } }
            if (!run) break;
            if (code == 401 || code == 403 || code == 410) { if (key.equals(p.getString("key", ""))) p.edit().clear().apply(); break; }   // الحساب انوقف أو انتقل
            if (r == null) { sleep(BACKOFF[Math.min(bad++, BACKOFF.length - 1)]); continue; }
            bad = 0;
            if (r.optBoolean("off")) break;   // صار «غير متاح»
            if (r.optBoolean("same")) continue;
            JSONArray L = r.optJSONArray("offers"); if (L == null) { sleep(BACKOFF[2]); continue; }
            seen = r.optString("sig");
            Set<String> now = new HashSet<>();
            for (int i = 0; i < L.length(); i++) {
                JSONObject o = L.optJSONObject(i); if (o == null) continue;
                String id = o.optString("id"); if (id.isEmpty()) continue;
                now.add(id);
                PushService.incoming(this, id, o.optLong("at"), o.optString("title", null), o.optString("body", null), o.optString("o"));
            }
            // انقبل أو انلغى أو راح لكابتن ثاني: نسكّت الرنة ونمسح نسخته
            boolean gone = false;
            for (String id : open) if (!now.contains(id)) { PushService.done(this, id); gone = true; }
            if (gone && now.isEmpty()) { try { NotificationManagerCompat.from(this).cancel(PushService.RING_ID); } catch (Exception ignored) {} }
            open = now;
        }
        run = false; unlock();
        stopSelfResult(my);   // إذا الصفحة شغّلته من جديد بنفس اللحظة ما نسكّره
    }

    private static String read(InputStream in) throws Exception {
        StringBuilder b = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[4096]; int n;
            while ((n = r.read(buf)) > 0) { b.append(buf, 0, n); if (b.length() > 400_000) throw new Exception("too long"); }
        }
        return b.toString();
    }
}
