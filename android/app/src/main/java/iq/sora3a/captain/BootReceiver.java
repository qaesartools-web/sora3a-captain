package iq.sora3a.captain;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

// التلفون انطفى واشتغل (أو التطبيق تحدّث) والكابتن بعده «متاح»: الخط يرجع وحده
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a = i == null ? null : i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) LineService.start(c);
    }
}
