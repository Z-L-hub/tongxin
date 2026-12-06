package cn.tongxin.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;

import java.util.Locale;

public final class NotificationHelper {
    public static final String EXTRA_PUSH_KIND = "pushKind";
    public static final String KIND_CHAT = "chat";
    public static final String KIND_LETTER = "letter";
    public static final String KIND_TEST = "test";
    public static final String KIND_REPLY_CHAT = "reply_chat";
    public static final String KIND_REPLY_LETTER = "reply_letter";

    private static final String CHANNEL_ID = "tongxin_reminders";
    private static final String OPEN_ACTION = "cn.tongxin.app.action.OPEN_NOTIFICATION";

    private NotificationHelper() {
    }

    public static void ensureNotificationChannel(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.channel_reminders_name),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription(context.getString(R.string.channel_reminders_description));
        manager.createNotificationChannel(channel);
    }

    public static boolean areNotificationsEnabled(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ensureNotificationChannel(context);
            NotificationChannel channel = manager.getNotificationChannel(CHANNEL_ID);
            return channel != null && channel.getImportance() != NotificationManager.IMPORTANCE_NONE;
        }
        return true;
    }

    public static String normalizePushKind(String kind) {
        if (kind == null) {
            return null;
        }
        String normalized = kind.trim().toLowerCase(Locale.ROOT);
        return isPushKind(normalized) ? normalized : null;
    }

    public static boolean isPushKind(String kind) {
        return KIND_CHAT.equals(kind) || KIND_LETTER.equals(kind) || KIND_TEST.equals(kind);
    }

    static boolean isKnownKind(String kind) {
        return isPushKind(kind) || KIND_REPLY_CHAT.equals(kind) || KIND_REPLY_LETTER.equals(kind);
    }

    static boolean showScheduledNotification(Context context, String kind) {
        return showNotification(context, kind, null, null);
    }

    static boolean showNotification(Context context, String kind, String title, String body) {
        if (context == null || !isKnownKind(kind) || !areNotificationsEnabled(context)) {
            return false;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return false;
        }

        String pushKind = pushKindFor(kind);
        Intent openIntent = new Intent(context, MainActivity.class)
                .setAction(OPEN_ACTION)
                .setData(Uri.parse("tongxin://notification/" + kind))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_PUSH_KIND, pushKind);
        PendingIntent contentIntent = PendingIntent.getActivity(
                context,
                contentRequestCode(kind),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(context, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(context).setPriority(Notification.PRIORITY_DEFAULT);
        }
        String resolvedTitle = isBlank(title) ? defaultTitle(context, kind) : title.trim();
        String resolvedBody = isBlank(body) ? defaultBody(context, kind) : body.trim();
        Notification notification = builder
                .setSmallIcon(R.drawable.ic_notification_heart)
                .setColor(0xffc2185b)
                .setContentTitle(resolvedTitle)
                .setContentText(resolvedBody)
                .setStyle(new Notification.BigTextStyle().bigText(resolvedBody))
                .setContentIntent(contentIntent)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_REMINDER)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setWhen(System.currentTimeMillis())
                .setShowWhen(true)
                .build();
        try {
            manager.notify(notificationId(kind), notification);
            return true;
        } catch (SecurityException exception) {
            return false;
        }
    }

    private static String pushKindFor(String kind) {
        if (KIND_REPLY_CHAT.equals(kind)) {
            return KIND_CHAT;
        }
        if (KIND_REPLY_LETTER.equals(kind)) {
            return KIND_LETTER;
        }
        return kind;
    }

    private static String defaultTitle(Context context, String kind) {
        switch (kind) {
            case KIND_CHAT:
                return context.getString(R.string.notification_chat_title);
            case KIND_LETTER:
                return context.getString(R.string.notification_letter_title);
            case KIND_REPLY_CHAT:
                return context.getString(R.string.notification_reply_chat_title);
            case KIND_REPLY_LETTER:
                return context.getString(R.string.notification_reply_letter_title);
            case KIND_TEST:
                return context.getString(R.string.notification_test_title);
            default:
                return context.getString(R.string.app_name);
        }
    }

    private static String defaultBody(Context context, String kind) {
        switch (kind) {
            case KIND_CHAT:
                return context.getString(R.string.notification_chat_body);
            case KIND_LETTER:
                return context.getString(R.string.notification_letter_body);
            case KIND_REPLY_CHAT:
                return context.getString(R.string.notification_reply_chat_body);
            case KIND_REPLY_LETTER:
                return context.getString(R.string.notification_reply_letter_body);
            case KIND_TEST:
                return context.getString(R.string.notification_test_body);
            default:
                return context.getString(R.string.app_name);
        }
    }

    private static int contentRequestCode(String kind) {
        switch (kind) {
            case KIND_CHAT:
                return 2101;
            case KIND_LETTER:
                return 2102;
            case KIND_REPLY_CHAT:
                return 2103;
            case KIND_REPLY_LETTER:
                return 2104;
            case KIND_TEST:
                return 2105;
            default:
                throw new IllegalArgumentException("Unknown notification kind");
        }
    }

    private static int notificationId(String kind) {
        switch (kind) {
            case KIND_CHAT:
                return 3101;
            case KIND_LETTER:
                return 3102;
            case KIND_REPLY_CHAT:
                return 3103;
            case KIND_REPLY_LETTER:
                return 3104;
            case KIND_TEST:
                return 3105;
            default:
                throw new IllegalArgumentException("Unknown notification kind");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
