package cn.tongxin.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;

import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;

public final class AlarmScheduler {
    private static final String PREFS_NAME = "tongxin_local_reminders";
    private static final String ALARM_ACTION = "cn.tongxin.app.action.LOCAL_REMINDER";
    static final String EXTRA_ALARM_KIND = "alarmKind";

    private static final String KEY_VERSION = "version";
    private static final String KEY_NOTIFY_ENABLED = "notifyEnabled";
    private static final String KEY_MJ_NAME = "mjName";
    private static final String KEY_CHAT_ENABLED = "chatEnabled";
    private static final String KEY_CHAT_EVERY = "chatEvery";
    private static final String KEY_CHAT_NEXT_AT = "chatNextAt";
    private static final String KEY_LETTER_ENABLED = "letterEnabled";
    private static final String KEY_LETTER_EVERY = "letterEvery";
    private static final String KEY_LETTER_NEXT_AT = "letterNextAt";
    private static final String KEY_REPLY_CHAT_AT = "replyChatAt";
    private static final String KEY_REPLY_LETTER_AT = "replyLetterAt";

    private static final String[] KINDS = {
            NotificationHelper.KIND_CHAT,
            NotificationHelper.KIND_LETTER,
            NotificationHelper.KIND_REPLY_CHAT,
            NotificationHelper.KIND_REPLY_LETTER
    };

    private AlarmScheduler() {
    }

    public static synchronized void syncSettings(Context context, String json) throws JSONException {
        Settings settings = Settings.parse(json);
        preferences(context).edit()
                .putInt(KEY_VERSION, settings.version)
                .putBoolean(KEY_NOTIFY_ENABLED, settings.notifyEnabled)
                .putString(KEY_MJ_NAME, settings.mjName)
                .putBoolean(KEY_CHAT_ENABLED, settings.chatEnabled)
                .putLong(KEY_CHAT_EVERY, settings.chatEvery)
                .putLong(KEY_CHAT_NEXT_AT, settings.chatNextAt)
                .putBoolean(KEY_LETTER_ENABLED, settings.letterEnabled)
                .putLong(KEY_LETTER_EVERY, settings.letterEvery)
                .putLong(KEY_LETTER_NEXT_AT, settings.letterNextAt)
                .putLong(KEY_REPLY_CHAT_AT, settings.replyChatAt)
                .putLong(KEY_REPLY_LETTER_AT, settings.replyLetterAt)
                .apply();
        rescheduleAll(context);
    }

    public static synchronized void rescheduleAll(Context context) {
        SharedPreferences preferences = preferences(context);
        for (String kind : KINDS) {
            cancelAlarm(context, kind);
        }
        if (!preferences.getBoolean(KEY_NOTIFY_ENABLED, false)) {
            return;
        }
        for (String kind : KINDS) {
            if (isActive(preferences, kind)) {
                scheduleAlarm(context, kind, preferences.getLong(nextAtKey(kind), 0L));
            }
        }
    }

    static synchronized boolean onAlarmFired(Context context, String kind) {
        if (!isScheduledKind(kind)) {
            return false;
        }
        SharedPreferences preferences = preferences(context);
        if (!preferences.getBoolean(KEY_NOTIFY_ENABLED, false)
                || !isActive(preferences, kind)) {
            cancelAlarm(context, kind);
            return false;
        }

        if (NotificationHelper.KIND_CHAT.equals(kind)
                || NotificationHelper.KIND_LETTER.equals(kind)) {
            long everySeconds = preferences.getLong(everyKey(kind), 0L);
            long nextAt = nextOccurrence(System.currentTimeMillis(), everySeconds);
            preferences.edit().putLong(nextAtKey(kind), nextAt).apply();
            if (nextAt > 0L) {
                scheduleAlarm(context, kind, nextAt);
            } else {
                cancelAlarm(context, kind);
            }
        } else {
            preferences.edit().putLong(nextAtKey(kind), 0L).apply();
            cancelAlarm(context, kind);
        }
        return true;
    }

    static boolean isScheduledKind(String kind) {
        return NotificationHelper.KIND_CHAT.equals(kind)
                || NotificationHelper.KIND_LETTER.equals(kind)
                || NotificationHelper.KIND_REPLY_CHAT.equals(kind)
                || NotificationHelper.KIND_REPLY_LETTER.equals(kind);
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static boolean isActive(SharedPreferences preferences, String kind) {
        if (preferences.getLong(nextAtKey(kind), 0L) <= 0L) {
            return false;
        }
        if (NotificationHelper.KIND_CHAT.equals(kind)) {
            return preferences.getBoolean(KEY_CHAT_ENABLED, false)
                    && preferences.getLong(KEY_CHAT_EVERY, 0L) > 0L;
        }
        if (NotificationHelper.KIND_LETTER.equals(kind)) {
            return preferences.getBoolean(KEY_LETTER_ENABLED, false)
                    && preferences.getLong(KEY_LETTER_EVERY, 0L) > 0L;
        }
        return true;
    }

    private static String nextAtKey(String kind) {
        switch (kind) {
            case NotificationHelper.KIND_CHAT:
                return KEY_CHAT_NEXT_AT;
            case NotificationHelper.KIND_LETTER:
                return KEY_LETTER_NEXT_AT;
            case NotificationHelper.KIND_REPLY_CHAT:
                return KEY_REPLY_CHAT_AT;
            case NotificationHelper.KIND_REPLY_LETTER:
                return KEY_REPLY_LETTER_AT;
            default:
                throw new IllegalArgumentException("Unknown reminder kind");
        }
    }

    private static String everyKey(String kind) {
        if (NotificationHelper.KIND_CHAT.equals(kind)) {
            return KEY_CHAT_EVERY;
        }
        if (NotificationHelper.KIND_LETTER.equals(kind)) {
            return KEY_LETTER_EVERY;
        }
        throw new IllegalArgumentException("Not a repeating reminder");
    }

    private static long nextOccurrence(long now, long everySeconds) {
        try {
            return Math.addExact(now, Math.multiplyExact(everySeconds, 1000L));
        } catch (ArithmeticException exception) {
            return 0L;
        }
    }

    private static void scheduleAlarm(Context context, String kind, long triggerAtMillis) {
        if (triggerAtMillis <= 0L) {
            cancelAlarm(context, kind);
            return;
        }
        AlarmManager manager = context.getSystemService(AlarmManager.class);
        PendingIntent operation = alarmPendingIntent(context, kind, true);
        if (manager == null || operation == null) {
            if (operation != null) {
                operation.cancel();
            }
            return;
        }
        manager.cancel(operation);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, operation);
        } else {
            manager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, operation);
        }
    }

    private static void cancelAlarm(Context context, String kind) {
        PendingIntent operation = alarmPendingIntent(context, kind, false);
        if (operation == null) {
            return;
        }
        AlarmManager manager = context.getSystemService(AlarmManager.class);
        if (manager != null) {
            manager.cancel(operation);
        }
        operation.cancel();
    }

    private static PendingIntent alarmPendingIntent(Context context, String kind, boolean create) {
        Intent intent = new Intent(context, AlarmReceiver.class)
                .setAction(ALARM_ACTION)
                .setData(Uri.parse("tongxin://alarm/" + kind))
                .putExtra(EXTRA_ALARM_KIND, kind);
        int flags = PendingIntent.FLAG_IMMUTABLE
                | (create ? PendingIntent.FLAG_UPDATE_CURRENT : PendingIntent.FLAG_NO_CREATE);
        return PendingIntent.getBroadcast(context, alarmRequestCode(kind), intent, flags);
    }

    private static int alarmRequestCode(String kind) {
        switch (kind) {
            case NotificationHelper.KIND_CHAT:
                return 1101;
            case NotificationHelper.KIND_LETTER:
                return 1102;
            case NotificationHelper.KIND_REPLY_CHAT:
                return 1103;
            case NotificationHelper.KIND_REPLY_LETTER:
                return 1104;
            default:
                throw new IllegalArgumentException("Unknown reminder kind");
        }
    }

    private static final class Settings {
        int version;
        boolean notifyEnabled;
        String mjName;
        boolean chatEnabled;
        long chatEvery;
        long chatNextAt;
        boolean letterEnabled;
        long letterEvery;
        long letterNextAt;
        long replyChatAt;
        long replyLetterAt;

        static Settings parse(String json) throws JSONException {
            if (json == null || json.trim().isEmpty()) {
                throw new JSONException("Missing settings JSON");
            }
            JSONObject object = new JSONObject(json);
            Settings settings = new Settings();
            settings.version = checkedVersion(object);
            settings.notifyEnabled = requiredBoolean(object, KEY_NOTIFY_ENABLED);
            settings.mjName = optionalName(object);
            settings.chatEnabled = requiredBoolean(object, KEY_CHAT_ENABLED);
            settings.chatEvery = requiredNonNegativeLong(object, KEY_CHAT_EVERY);
            settings.chatNextAt = requiredNonNegativeLong(object, KEY_CHAT_NEXT_AT);
            settings.letterEnabled = requiredBoolean(object, KEY_LETTER_ENABLED);
            settings.letterEvery = requiredNonNegativeLong(object, KEY_LETTER_EVERY);
            settings.letterNextAt = requiredNonNegativeLong(object, KEY_LETTER_NEXT_AT);
            settings.replyChatAt = requiredNonNegativeLong(object, KEY_REPLY_CHAT_AT);
            settings.replyLetterAt = requiredNonNegativeLong(object, KEY_REPLY_LETTER_AT);
            return settings;
        }

        private static int checkedVersion(JSONObject object) throws JSONException {
            long version = requiredNonNegativeLong(object, KEY_VERSION);
            if (version != 1L) {
                throw new JSONException("Unsupported settings version");
            }
            return 1;
        }

        private static boolean requiredBoolean(JSONObject object, String key) throws JSONException {
            Object value = object.get(key);
            if (!(value instanceof Boolean)) {
                throw new JSONException(key + " must be a boolean");
            }
            return (Boolean) value;
        }

        private static String optionalName(JSONObject object) throws JSONException {
            Object value = object.get(KEY_MJ_NAME);
            if (value == JSONObject.NULL) {
                return "";
            }
            if (!(value instanceof String)) {
                throw new JSONException("mjName must be a string or null");
            }
            return (String) value;
        }

        private static long requiredNonNegativeLong(JSONObject object, String key)
                throws JSONException {
            Object value = object.get(key);
            if (!(value instanceof Number)) {
                throw new JSONException(key + " must be an integer");
            }
            try {
                long result = new BigDecimal(value.toString()).longValueExact();
                if (result < 0L) {
                    throw new JSONException(key + " must not be negative");
                }
                return result;
            } catch (ArithmeticException | NumberFormatException exception) {
                throw new JSONException(key + " must be an integer");
            }
        }
    }
}
