package cn.tongxin.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.widget.Toast;

import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

public final class NativeBridge {
    private static final String TAG = "TongxinNative";
    private final MainActivity activity;

    NativeBridge(MainActivity activity) {
        this.activity = activity;
    }

    @JavascriptInterface
    public int getVersion() {
        return 1;
    }

    @JavascriptInterface
    public void syncSettings(String json) {
        try {
            AlarmScheduler.syncSettings(activity.getApplicationContext(), json);
        } catch (JSONException | IllegalArgumentException exception) {
            Log.w(TAG, "Ignored invalid notification settings", exception);
        }
    }

    @JavascriptInterface
    public boolean areNotificationsEnabled() {
        return NotificationHelper.areNotificationsEnabled(activity.getApplicationContext());
    }

    @JavascriptInterface
    public void openNotificationSettings() {
        activity.runOnUiThread(activity::openNotificationSettings);
    }

    @JavascriptInterface
    public void showTestNotification() {
        Context context = activity.getApplicationContext();
        boolean shown = NotificationHelper.showNotification(
                context,
                NotificationHelper.KIND_TEST,
                context.getString(R.string.notification_test_title),
                context.getString(R.string.notification_test_body));
        activity.runOnUiThread(() -> Toast.makeText(activity,
                shown ? R.string.toast_test_sent : R.string.toast_notifications_disabled,
                Toast.LENGTH_SHORT).show());
        if (!shown) {
            activity.runOnUiThread(activity::maybeRequestNotificationPermission);
        }
    }

    @JavascriptInterface
    public void notifyNow(String title, String body, String kind) {
        String normalizedKind = NotificationHelper.normalizePushKind(kind);
        if (normalizedKind == null) {
            return;
        }
        Context context = activity.getApplicationContext();
        boolean shown = NotificationHelper.showNotification(
                context, normalizedKind, title, body);
        if (!shown) {
            activity.runOnUiThread(() -> {
                Toast.makeText(activity, R.string.toast_notifications_disabled,
                        Toast.LENGTH_SHORT).show();
                activity.maybeRequestNotificationPermission();
            });
        }
    }

    @JavascriptInterface
    public boolean saveBase64(String filename, String mimeType, String base64) {
        boolean saved = false;
        if (filename != null && base64 != null) {
            String safeName = safeFilename(filename);
            String safeMimeType = mimeType == null || mimeType.trim().isEmpty()
                    ? "application/octet-stream" : mimeType.trim();
            if (safeName != null) {
                Uri pendingUri = null;
                try {
                    byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        pendingUri = createDownload(activity, safeName, safeMimeType);
                        if (pendingUri == null) {
                            throw new IOException("Could not create download");
                        }
                        writeToUri(activity, pendingUri, bytes);
                        ContentValues values = new ContentValues();
                        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
                        activity.getContentResolver().update(pendingUri, values, null, null);
                    } else {
                        writeToLegacyDownload(activity, safeName, bytes);
                    }
                    saved = true;
                } catch (IllegalArgumentException | IOException | SecurityException exception) {
                    Log.w(TAG, "Could not save download", exception);
                    if (pendingUri != null) {
                        try {
                            activity.getContentResolver().delete(pendingUri, null, null);
                        } catch (SecurityException deleteException) {
                            Log.w(TAG, "Could not remove incomplete download", deleteException);
                        }
                    }
                }
            }
        }
        final boolean result = saved;
        activity.runOnUiThread(() -> Toast.makeText(activity,
                result ? R.string.toast_saved : R.string.toast_save_failed,
                Toast.LENGTH_SHORT).show());
        return saved;
    }

    private static String safeFilename(String filename) {
        String name = filename.trim().replace('/', '_').replace('\\', '_');
        StringBuilder cleaned = new StringBuilder(name.length());
        for (int index = 0; index < name.length(); index++) {
            char character = name.charAt(index);
            if (character >= 0x20 && character != 0x7f) {
                cleaned.append(character);
            }
        }
        name = cleaned.toString().trim();
        return name.isEmpty() || ".".equals(name) || "..".equals(name) ? null : name;
    }

    @android.annotation.TargetApi(Build.VERSION_CODES.Q)
    private static Uri createDownload(Context context, String filename, String mimeType) {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
        values.put(MediaStore.MediaColumns.MIME_TYPE, mimeType);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        ContentResolver resolver = context.getContentResolver();
        return resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
    }

    private static void writeToUri(Context context, Uri uri, byte[] bytes) throws IOException {
        try (OutputStream output = context.getContentResolver().openOutputStream(uri, "w")) {
            if (output == null) {
                throw new IOException("Could not open download");
            }
            output.write(bytes);
        }
    }

    private static void writeToLegacyDownload(Context context, String filename, byte[] bytes)
            throws IOException {
        File directory = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (directory == null) {
            throw new IOException("External Downloads directory unavailable");
        }
        if (!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory()) {
            throw new IOException("Could not create Downloads directory");
        }
        File target = new File(directory, filename);
        try (FileOutputStream output = new FileOutputStream(target, false)) {
            output.write(bytes);
        }
    }
}
