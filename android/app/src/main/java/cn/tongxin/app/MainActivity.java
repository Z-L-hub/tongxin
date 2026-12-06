package cn.tongxin.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.ViewGroup;
import android.webkit.SslErrorHandler;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

public final class MainActivity extends Activity {
    private static final String APP_URL = "https://z-l-hub.github.io/tongxin/?native=1";
    private static final String ALLOWED_HOST = "z-l-hub.github.io";
    private static final int REQUEST_FILE_CHOOSER = 5101;
    private static final int REQUEST_NOTIFICATIONS = 5102;
    private static volatile boolean appInForeground;

    private WebView webView;
    private ValueCallback<Uri[]> filePathCallback;

    public static boolean isAppInForeground() {
        return appInForeground;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NotificationHelper.ensureNotificationChannel(this);

        webView = new WebView(this);
        webView.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSafeBrowsingEnabled(true);

        webView.addJavascriptInterface(new NativeBridge(this), "TongxinNative");
        webView.setWebViewClient(new TongxinWebViewClient());
        webView.setWebChromeClient(new TongxinWebChromeClient());
        setContentView(webView);
        webView.loadUrl(urlForIntent(getIntent()));
        maybeRequestNotificationPermission();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (webView != null && hasValidPushKind(intent)) {
            webView.loadUrl(urlForIntent(intent));
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        appInForeground = true;
    }

    @Override
    protected void onPause() {
        appInForeground = false;
        super.onPause();
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQUEST_FILE_CHOOSER) {
            ValueCallback<Uri[]> callback = filePathCallback;
            filePathCallback = null;
            if (callback != null) {
                callback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onDestroy() {
        appInForeground = false;
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        if (webView != null) {
            webView.removeJavascriptInterface("TongxinNative");
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    void maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        }
    }

    void openNotificationSettings() {
        Intent intent;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intent = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
        } else {
            intent = applicationDetailsIntent();
        }
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException | SecurityException exception) {
            try {
                startActivity(applicationDetailsIntent());
            } catch (ActivityNotFoundException | SecurityException fallbackException) {
                Toast.makeText(this, R.string.toast_external_unavailable, Toast.LENGTH_SHORT).show();
            }
        }
    }

    private Intent applicationDetailsIntent() {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + getPackageName()));
    }

    private String urlForIntent(Intent intent) {
        String kind = intent == null ? null : intent.getStringExtra(NotificationHelper.EXTRA_PUSH_KIND);
        if (!NotificationHelper.isPushKind(kind)) {
            return APP_URL;
        }
        return APP_URL + "&push=" + Uri.encode(kind);
    }

    private boolean hasValidPushKind(Intent intent) {
        return intent != null && NotificationHelper.isPushKind(
                intent.getStringExtra(NotificationHelper.EXTRA_PUSH_KIND));
    }

    private boolean isTrustedUri(Uri uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())
                || !ALLOWED_HOST.equalsIgnoreCase(uri.getHost())) {
            return false;
        }
        return uri.getPort() == -1 || uri.getPort() == 443;
    }

    private boolean handleNavigation(Uri uri) {
        if (isTrustedUri(uri)) {
            return false;
        }
        if (uri != null && ("http".equalsIgnoreCase(uri.getScheme())
                || "https".equalsIgnoreCase(uri.getScheme()))) {
            try {
                Intent browserIntent = new Intent(Intent.ACTION_VIEW, uri)
                        .addCategory(Intent.CATEGORY_BROWSABLE);
                startActivity(browserIntent);
            } catch (ActivityNotFoundException | SecurityException exception) {
                Toast.makeText(this, R.string.toast_external_unavailable, Toast.LENGTH_SHORT).show();
            }
        }
        return true;
    }

    private final class TongxinWebViewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (request != null && !request.isForMainFrame()) {
                return false;
            }
            return handleNavigation(request == null ? null : request.getUrl());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleNavigation(url == null ? null : Uri.parse(url));
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       android.net.http.SslError error) {
            if (handler != null) {
                handler.cancel();
            }
        }
    }

    private final class TongxinWebChromeClient extends WebChromeClient {
        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(null);
            }
            filePathCallback = callback;
            if (callback == null) {
                return false;
            }

            Intent intent;
            try {
                intent = params == null ? null : params.createIntent();
            } catch (RuntimeException exception) {
                intent = null;
            }
            if (intent == null) {
                intent = new Intent(Intent.ACTION_GET_CONTENT).setType("*/*");
            }
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            if (params != null && params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            try {
                startActivityForResult(intent, REQUEST_FILE_CHOOSER);
            } catch (ActivityNotFoundException | SecurityException exception) {
                filePathCallback = null;
                callback.onReceiveValue(null);
                Toast.makeText(MainActivity.this, R.string.toast_external_unavailable,
                        Toast.LENGTH_SHORT).show();
            }
            return true;
        }
    }
}
