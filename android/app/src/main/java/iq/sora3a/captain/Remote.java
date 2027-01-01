package iq.sora3a.captain;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.net.Uri;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.view.PixelCopy;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// غرفة المطعم بالبرج — الجزء اللي ما تكدر عليه الصفحة (window.SoraRemote): صورة الشاشة، نت الراوتر، وحذف التطبيق.
//  الصفحة هي اللي تستلم أوامر البرج وتكتب «البرج متصل». دوال الجسر توقف الصفحة لحد ما ترجع،
//  فترجع آخر نتيجة جاهزة فوراً والقياس الجديد يمشي بخيط ثاني
public class Remote {
    interface Origin { boolean ok(); }
    private final Activity act; private final WebView web; private final Origin origin;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile String shot = "", net = ""; private volatile long shotAt = 0, netAt = 0; private volatile boolean shooting = false, measuring = false;

    Remote(Activity act, WebView web, Origin origin) { this.act = act; this.web = web; this.origin = origin; }

    // ── صورة الشاشة ── (كل طلب يرجّع الصورة اللي قبلها ويصوّر وحدة جديدة؛ القديمة أكثر من ٦ ثواني ما ترجع)
    @JavascriptInterface public String capture(String opts) {
        if (!origin.ok()) return "";
        long now = SystemClock.elapsedRealtime(); String s = now - shotAt < 6000 ? shot : ""; shot = "";
        if (!shooting) { shooting = true; ui.post(this::shoot); }
        return s;
    }
    private void shoot() {
        try {
            int w = web.getWidth(), h = web.getHeight(); if (w < 10 || h < 10 || act.isFinishing() || !web.isShown()) { shooting = false; return; }
            float k = Math.min(1f, 1100f / w); final Bitmap b = Bitmap.createBitmap(Math.round(w * k), Math.round(h * k), Bitmap.Config.ARGB_8888);
            if (Build.VERSION.SDK_INT >= 26) {
                int[] at = new int[2]; web.getLocationInWindow(at);
                PixelCopy.request(act.getWindow(), new android.graphics.Rect(at[0], at[1], at[0] + w, at[1] + h), b, (r) -> { if (r == PixelCopy.SUCCESS) save(b); else shooting = false; }, ui);
            } else { Canvas c = new Canvas(b); c.scale(k, k); c.translate(-web.getScrollX(), -web.getScrollY()); web.draw(c); save(b); }
        } catch (Throwable t) { shooting = false; }
    }
    private void save(final Bitmap b) {
        new Thread(() -> {
            try { ByteArrayOutputStream o = new ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.JPEG, 55, o); shot = "data:image/jpeg;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP); shotAt = SystemClock.elapsedRealtime(); }
            catch (Throwable ignored) {} finally { b.recycle(); shooting = false; }
        }, "sora-shot").start();
    }

    // ── نت الراوتر ── {link: wifi|cable|cell, gw: ملي للراوتر, gwl: ضياع٪, sig: قوة الواي فاي٪, lk: سرعة الوصلة}
    @JavascriptInterface public String net() {
        if (!origin.ok()) return "";
        long now = SystemClock.elapsedRealtime(); String s = now - netAt < 180000 ? net : "";
        if (!measuring) { measuring = true; new Thread(() -> { try { net = measure(); netAt = SystemClock.elapsedRealtime(); } catch (Throwable t) { net = ""; } finally { measuring = false; } }, "sora-net").start(); }
        return s;
    }
    private String measure() throws Exception {
        ConnectivityManager cm = (ConnectivityManager) act.getSystemService(Context.CONNECTIVITY_SERVICE); Network n = cm == null ? null : cm.getActiveNetwork(); if (n == null) return "";
        NetworkCapabilities c = cm.getNetworkCapabilities(n); LinkProperties lp = cm.getLinkProperties(n); if (c == null) return "";
        String link = c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wifi" : c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "cable" : c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "cell" : "";
        JSONObject o = new JSONObject(); if (!link.isEmpty()) o.put("link", link);
        if (link.equals("wifi")) {
            WifiManager wm = (WifiManager) act.getApplicationContext().getSystemService(Context.WIFI_SERVICE); WifiInfo i = wm == null ? null : wm.getConnectionInfo();
            if (i != null) { if (i.getRssi() > -127 && i.getRssi() < 0) o.put("sig", signal(i.getRssi())); if (i.getLinkSpeed() > 0) o.put("lk", i.getLinkSpeed()); }
        }
        // الراوتر: بالواي فاي والكيبل بس (بشبكة الخط ماكو راوتر مطعم)
        if (!link.equals("cell") && lp != null) for (RouteInfo r : lp.getRoutes()) if (r.isDefaultRoute() && r.getGateway() instanceof java.net.Inet4Address) {
            String ip = r.getGateway().getHostAddress(); if (ip == null || ip.equals("0.0.0.0")) continue;
            Process p = new ProcessBuilder("/system/bin/ping", "-n", "-c", "4", "-i", "0.2", "-W", "1", ip).redirectErrorStream(true).start(); StringBuilder out = new StringBuilder();
            try (BufferedReader b = new BufferedReader(new InputStreamReader(p.getInputStream()))) { String l; while ((l = b.readLine()) != null && out.length() < 4000) out.append(l).append('\n'); } finally { p.destroy(); }
            double[] v = ping(out.toString()); if (!ip.equals(seenGw)) { seenGw = ip; seen.clear(); } if (v != null) { seen.add(new int[]{4, (int) v[1]}); if (seen.size() > 5) seen.remove(0); }
            int loss = lossOf(seen); if (loss >= 0) { o.put("gwl", loss); if (v != null && v[0] >= 0) o.put("gw", Math.round(v[0])); }
            break;
        }
        return o.toString();
    }
    static int signal(int rssi) { return Math.max(0, Math.min(100, 2 * (rssi + 100))); }
    private static final Pattern MS = Pattern.compile("time[=<]([0-9.]+) ?ms");
    private final List<int[]> seen = new ArrayList<>(); private String seenGw = "";   // آخر ٥ قياسات {انرسل، رجع} لنفس الراوتر
    /** الضياع٪ من آخر القياسات: نبضة وحدة ضايعة مو مشكلة، وراوتر ما يجاوب من الأول = -1 (ما ينعرف، مو ضياع ١٠٠٪) */
    static int lossOf(List<int[]> w) { int s = 0, g = 0; for (int[] x : w) { s += x[0]; g += x[1]; } int lost = Math.max(0, s - g); return g == 0 ? -1 : lost <= 1 ? 0 : Math.round(lost * 100f / s); }
    /** {الوقت الأوسط (أو -1), كم نبضة رجعت}، أو null إذا ping ما اشتغل بالجهاز أصلاً */
    static double[] ping(String out) {
        if (!out.toLowerCase(Locale.US).contains("ping")) return null;
        List<Double> ms = new ArrayList<>(); Matcher m = MS.matcher(out); while (m.find()) try { ms.add(Double.parseDouble(m.group(1))); } catch (NumberFormatException ignored) {}
        Collections.sort(ms); return new double[]{ms.isEmpty() ? -1 : ms.get(ms.size() / 2), ms.size()};
    }

    // ── حذف التطبيق ── أندرويد ما يسمح بحذف صامت: تطلع رسالة النظام «تريد تحذف؟» واللي يم الجهاز يضغط «حسناً»
    @JavascriptInterface public boolean uninstall() {
        if (!origin.ok()) return false;
        ui.post(() -> { try { act.startActivity(new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + act.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {} });
        return true;
    }
}
