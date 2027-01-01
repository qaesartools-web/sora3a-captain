package iq.sora3a.captain;

import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;

// يستلم إشعار الطلب من السيرفر حتى والتطبيق مسكّر، ويرن رنة متواصلة لحد ما الكابتن يفتحه
public class PushService extends FirebaseMessagingService {
    public static final int RING_ID = 4711;
    private static final long RING_MAX_MS = 60_000;

    @Override
    public void onMessageReceived(RemoteMessage msg) {
        Map<String, String> d = msg.getData();
        if (!"order".equals(d.get("kind"))) return;
        long at = 0; try { at = Long.parseLong(String.valueOf(d.get("sentAt"))); } catch (NumberFormatException ignored) {}
        incoming(this, d.get("orderId"), at, d.get("title"), d.get("body"), d.get("o"));
        LineService.start(this); // إذا النظام سكّر الخط المباشر: إشعار الطلب يسمحلنا نرجّعه
    }

    // الطلب وصل (من إشعار كوكل أو من الخط المباشر — أيهم أسرع). at = وقت الرنة من السيرفر: نفس الرنة من الطريقين ترن مرة وحدة
    static void incoming(android.content.Context c, String id, long at, String title, String body, String o) {
        if (!fresh(c, id, at)) return;
        keep(c, o);
        MainActivity.orderPushed(); // الصفحة تعرض الطلب من الإشعار فوراً، وتفحص اتصالها
        if (MainActivity.inForeground) return; // التطبيق مفتوح قدامه — هو يرن بنفسه
        ring(c, title, body);
    }

    private static synchronized boolean fresh(android.content.Context c, String id, long at) {
        if (id == null || id.isEmpty() || at <= 0) return true;
        android.content.SharedPreferences p = c.getSharedPreferences("push", MODE_PRIVATE);
        try {
            JSONArray in = new JSONArray(p.getString("rung", "[]")), out = new JSONArray();
            for (int i = Math.max(0, in.length() - 40); i < in.length(); i++) {
                JSONObject x = in.getJSONObject(i);
                if (!x.optString("id").equals(id)) { out.put(x); continue; }
                if (x.optLong("at") >= at) return false;
            }
            out.put(new JSONObject().put("id", id).put("at", at));
            p.edit().putString("rung", out.toString()).apply();
        } catch (Exception e) { p.edit().remove("rung").apply(); }
        return true;
    }

    @Override
    public void onNewToken(String token) {
        getSharedPreferences("push", MODE_PRIVATE).edit().putString("token", token).apply();
    }

    // ── الطلب داخل الإشعار: ينحفظ بالتلفون حتى الصفحة تعرضه أول ما تنفتح، بدون ما تنتظر السيرفر ──
    private static final String KEPT = "pushed";
    private static final long KEEP_MS = 10 * 60_000L;
    private static final int KEEP_MAX = 12;

    static synchronized void keep(android.content.Context c, String o) {
        if (o == null || o.isEmpty()) return;
        try {
            JSONObject order = new JSONObject(o);
            String id = order.optString("id");
            if (id.isEmpty()) return;
            JSONArray out = without(c, id);
            out.put(new JSONObject().put("o", order).put("at", System.currentTimeMillis()));
            save(c, out);
        } catch (Exception ignored) {}
    }

    static synchronized String kept(android.content.Context c) {
        try { return without(c, null).toString(); } catch (Exception e) { return "[]"; }
    }

    static synchronized void done(android.content.Context c, String id) {
        try { save(c, without(c, id)); } catch (Exception ignored) {}
    }

    // المحفوظ بدون هذا الطلب وبدون القديم (وآخر KEEP_MAX بس)
    private static JSONArray without(android.content.Context c, String id) throws Exception {
        JSONArray in = new JSONArray(c.getSharedPreferences("push", MODE_PRIVATE).getString(KEPT, "[]")), out = new JSONArray();
        long now = System.currentTimeMillis();
        for (int i = Math.max(0, in.length() - KEEP_MAX + 1); i < in.length(); i++) {
            JSONObject x = in.getJSONObject(i);
            if (now - x.optLong("at") > KEEP_MS || x.getJSONObject("o").optString("id").equals(id)) continue;
            out.put(x);
        }
        return out;
    }

    private static void save(android.content.Context c, JSONArray a) {
        c.getSharedPreferences("push", MODE_PRIVATE).edit().putString(KEPT, a.toString()).apply();
    }

    private static void ring(android.content.Context c, String title, String body) {
        Intent open = new Intent(c, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_FROM_RING, true);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(c, 1, open, flags);

        NotificationCompat.Builder b = new NotificationCompat.Builder(c, App.CHANNEL_ORDERS)
                .setSmallIcon(R.drawable.ic_stat_order)
                .setColor(0xFFD9480F)
                .setContentTitle(title != null ? title : "🛵 طلب توصيل جديد")
                .setContentText(body != null ? body : "")
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body != null ? body : ""))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setSound(App.ringUri(c))
                .setVibrate(new long[]{0, 800, 400, 800, 400, 800})
                .setAutoCancel(true)
                .setTimeoutAfter(RING_MAX_MS)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true);
        Notification n = b.build();
        n.flags |= Notification.FLAG_INSISTENT; // الصوت يتكرر لحد ما يضغط أو يسحب الإشعار
        try { NotificationManagerCompat.from(c).notify(RING_ID, n); } catch (SecurityException ignored) {}
    }
}
