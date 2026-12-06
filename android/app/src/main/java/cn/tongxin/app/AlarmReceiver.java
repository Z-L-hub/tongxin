package cn.tongxin.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class AlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String kind = intent == null ? null : intent.getStringExtra(AlarmScheduler.EXTRA_ALARM_KIND);
        if (!AlarmScheduler.onAlarmFired(context.getApplicationContext(), kind)) {
            return;
        }
        if (!MainActivity.isAppInForeground()) {
            NotificationHelper.showScheduledNotification(context.getApplicationContext(), kind);
        }
    }
}
