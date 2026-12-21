package com.waimai.shell;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 极简原生 WebView 壳子：零侵入承载小饿外卖 H5（用户端 / 骑手端）。
 * 特性：
 * - 自动适配 Android 状态栏安全区，并被动同步 H5 的浅色/暗色主题；
 * - 完整支持 HTML5 GPS 定位授权、文件/相册上传、WebSocket、SSE 流式输出；
 * - 支持桌面长按图标快捷方式、错误页按钮、或 adb Intent 随时切换服务器地址（无需重打 APK）。
 */
public class MainActivity extends Activity {

    private static final String ACTION_CONFIG = "com.waimai.shell.ACTION_CONFIG";
    private static final String PREFS_NAME = "waimai_shell_prefs";
    private static final String KEY_SERVER_URL = "server_url";
    private static final int REQ_LOCATION = 1001;
    private static final int REQ_FILE_CHOOSER = 1002;

    private FrameLayout rootLayout;
    private WebView webView;
    private ProgressBar progressBar;
    private LinearLayout errorOverlay;
    private TextView errorUrlText;
    private TextView errorDetailText;

    private ValueCallback<Uri[]> filePathCallback;
    private long lastBackPressMs = 0L;
    private boolean mainFrameFailed = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        setupWebView();
        ensureLocationPermissions();
        applyStatusBarTheme(false);

        handleIncomingIntent(getIntent(), true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingIntent(intent, false);
    }

    private void handleIncomingIntent(Intent intent, boolean isInitialLaunch) {
        if (intent != null) {
            String overrideUrl = intent.getStringExtra("url");
            if (overrideUrl != null && !overrideUrl.trim().isEmpty()) {
                // 仅在调试构建下允许外部 Intent 覆写服务地址，并严格校验白名单域名
                if (!BuildConfig.DEBUG) {
                    Toast.makeText(this, "生产构建禁止外部覆写服务地址", Toast.LENGTH_SHORT).show();
                } else {
                    String normalized = normalizeUrl(overrideUrl);
                    if (!isAllowedServerUrl(normalized)) {
                        Toast.makeText(this, "拒绝不受信任的服务地址", Toast.LENGTH_SHORT).show();
                    } else {
                        saveServerUrl(normalized);
                        loadCurrentUrl();
                        Toast.makeText(this, "已切换至：" + normalized, Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
            }
            if (ACTION_CONFIG.equals(intent.getAction())) {
                if (isInitialLaunch) {
                    loadCurrentUrl();
                }
                rootLayout.post(this::showServerConfigDialog);
                return;
            }
        }
        if (isInitialLaunch || mainFrameFailed || (intent != null && intent.getBooleanExtra("reload", false))) {
            loadCurrentUrl();
        }
    }

    private void buildUi() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(Color.parseColor("#F2F2F7"));
        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Insets bars = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                );
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                v.setPadding(
                        insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom()
                );
            }
            return insets;
        });

        webView = new WebView(this);
        rootLayout.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(BuildConfig.ACCENT_COLOR));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        progressBar.setVisibility(View.GONE);
        rootLayout.addView(progressBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(3),
                Gravity.TOP
        ));

        buildErrorOverlay();
        rootLayout.addView(errorOverlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
        ));

        setContentView(rootLayout);
    }

    private void buildErrorOverlay() {
        errorOverlay = new LinearLayout(this);
        errorOverlay.setOrientation(LinearLayout.VERTICAL);
        errorOverlay.setGravity(Gravity.CENTER);
        errorOverlay.setBackgroundColor(Color.parseColor("#F2F2F7"));
        errorOverlay.setPadding(dp(28), dp(28), dp(28), dp(28));
        errorOverlay.setVisibility(View.GONE);

        TextView title = new TextView(this);
        title.setText("暂时无法连接到 " + getString(R.string.app_name));
        title.setTextColor(Color.parseColor("#1C1C1E"));
        title.setTextSize(18f);
        title.setGravity(Gravity.CENTER);
        errorOverlay.addView(title);

        errorUrlText = new TextView(this);
        errorUrlText.setTextColor(BuildConfig.ACCENT_COLOR);
        errorUrlText.setTextSize(13f);
        errorUrlText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        urlLp.topMargin = dp(10);
        errorOverlay.addView(errorUrlText, urlLp);

        errorDetailText = new TextView(this);
        errorDetailText.setTextColor(Color.parseColor("#6E6E73"));
        errorDetailText.setTextSize(13f);
        errorDetailText.setGravity(Gravity.CENTER);
        errorDetailText.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams detailLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        detailLp.topMargin = dp(12);
        detailLp.bottomMargin = dp(24);
        errorOverlay.addView(errorDetailText, detailLp);

        Button retryBtn = createPillButton("重新连接", BuildConfig.ACCENT_COLOR, Color.WHITE);
        retryBtn.setOnClickListener(v -> loadCurrentUrl());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                dp(220),
                dp(44)
        );
        errorOverlay.addView(retryBtn, btnLp);

        Button configBtn = createPillButton("切换服务器地址", Color.WHITE, Color.parseColor("#1C1C1E"));
        configBtn.setOnClickListener(v -> showServerConfigDialog());
        LinearLayout.LayoutParams cfgLp = new LinearLayout.LayoutParams(
                dp(220),
                dp(44)
        );
        cfgLp.topMargin = dp(12);
        errorOverlay.addView(configBtn, cfgLp);
    }

    private Button createPillButton(String text, int bgColor, int textColor) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setAllCaps(false);
        btn.setTextColor(textColor);
        btn.setTextSize(15f);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(bgColor);
        bg.setCornerRadius(dp(22));
        if (bgColor == Color.WHITE) {
            bg.setStroke(dp(1), Color.parseColor("#D1D1D6"));
        }
        btn.setBackground(bg);
        btn.setStateListAnimator(null);
        return btn;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(s.getUserAgentString() + " WaimaiShell/1.0");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.addJavascriptInterface(new ThemeBridge(), "__waimaiShell");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme();
                if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
                    return false;
                }
                // 仅对白名单外部协议放行 Intent，防止页面借任意自定义 scheme 拉起本地应用
                if (scheme == null || !(
                        "tel".equalsIgnoreCase(scheme)
                                || "mailto".equalsIgnoreCase(scheme)
                                || "alipays".equalsIgnoreCase(scheme)
                                || "weixin".equalsIgnoreCase(scheme))) {
                    Toast.makeText(MainActivity.this, "已拦截不受支持的链接协议", Toast.LENGTH_SHORT).show();
                    return true;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (Exception ignored) {
                    Toast.makeText(MainActivity.this, "无法打开链接：" + uri, Toast.LENGTH_SHORT).show();
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                // 主框架每次开始加载新页面时重置错误标记，防止瞬时错误导致错误遮罩永久锁死
                mainFrameFailed = false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                if (!mainFrameFailed) {
                    errorOverlay.setVisibility(View.GONE);
                }
                // 被动观察 H5 根节点 data-theme，自动同步 Android 状态栏深浅色
                String observerJs = "(function(){"
                        + "function push(){try{window.__waimaiShell&&window.__waimaiShell.syncTheme("
                        + "document.documentElement.getAttribute('data-theme')||'light');}catch(e){}}"
                        + "push();"
                        + "if(!window.__waimaiThemeObs){"
                        + "window.__waimaiThemeObs=new MutationObserver(push);"
                        + "window.__waimaiThemeObs.observe(document.documentElement,{attributes:true,attributeFilter:['data-theme']});"
                        + "}"
                        + "})();";
                view.evaluateJavascript(observerJs, null);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request == null || !request.isForMainFrame()) {
                    return;
                }
                String desc = error != null && error.getDescription() != null
                        ? error.getDescription().toString()
                        : "连接失败";
                // 忽略页面快速跳转/重定向引发的瞬时中止，避免误弹全屏错误页
                if (desc.contains("ERR_ABORTED") || desc.contains("ERR_CACHE_MISS")) {
                    return;
                }
                mainFrameFailed = true;
                showErrorPage(desc);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress >= 100) {
                    progressBar.setVisibility(View.GONE);
                } else {
                    progressBar.setVisibility(View.VISIBLE);
                    progressBar.setProgress(newProgress);
                }
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                boolean allowed = isSameOriginAsServer(origin);
                callback.invoke(origin, allowed, false);
            }

            @Override
            public boolean onShowFileChooser(
                    WebView webView,
                    ValueCallback<Uri[]> callback,
                    FileChooserParams fileChooserParams
            ) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent intent = fileChooserParams.createIntent();
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                } catch (Exception e) {
                    Intent fallback = new Intent(Intent.ACTION_GET_CONTENT);
                    fallback.addCategory(Intent.CATEGORY_OPENABLE);
                    fallback.setType("image/*");
                    fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    try {
                        startActivityForResult(Intent.createChooser(fallback, "选择文件"), REQ_FILE_CHOOSER);
                    } catch (Exception ex) {
                        filePathCallback = null;
                        Toast.makeText(MainActivity.this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
                        return false;
                    }
                }
                return true;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(R.string.app_name)
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle(R.string.app_name)
                        .setMessage(message)
                        .setPositiveButton("确定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }
        });
    }

    private void showErrorPage(String reason) {
        String url = getServerUrl();
        errorUrlText.setText("当前地址：" + url);
        errorDetailText.setText(
                "错误详情：" + reason + "\n\n"
                        + "1. 请先确认宿主机后端与前端（端口 " + BuildConfig.DEFAULT_PORT + "）已启动\n"
                        + "2. 在电脑端运行 connect-mumu.ps1 即可自动打通 localhost 端口转发\n"
                        + "3. 也可点击下方按钮切换为局域网 IP 或公网 HTTPS 演示地址"
        );
        errorOverlay.setVisibility(View.VISIBLE);
    }

    private void showServerConfigDialog() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(14), dp(20), dp(4));

        TextView tip = new TextView(this);
        tip.setText("提示：桌面长按应用图标可随时打开本配置窗口。\n推荐搭配电脑端 connect-mumu.ps1 使用 localhost 地址，可完整启用 GPS 定位。");
        tip.setTextSize(12.5f);
        tip.setTextColor(Color.parseColor("#6E6E73"));
        container.addView(tip);

        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setSingleLine(true);
        input.setHint(BuildConfig.DEFAULT_URL);
        input.setText(getServerUrl());
        input.setSelection(input.getText().length());
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        inputLp.topMargin = dp(12);
        container.addView(input, inputLp);

        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.topMargin = dp(10);

        Button localPreset = createSmallPresetButton("localhost（推荐）");
        localPreset.setOnClickListener(v -> {
            input.setText(BuildConfig.DEFAULT_URL);
            input.setSelection(input.getText().length());
        });
        presetRow.addView(localPreset);

        Button emuPreset = createSmallPresetButton("10.0.2.2 直连");
        LinearLayout.LayoutParams p2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        p2Lp.leftMargin = dp(8);
        emuPreset.setOnClickListener(v -> {
            input.setText(BuildConfig.FALLBACK_EMU_URL);
            input.setSelection(input.getText().length());
        });
        presetRow.addView(emuPreset, p2Lp);
        container.addView(presetRow, rowLp);

        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.app_name) + " · 服务器地址")
                .setView(container)
                .setPositiveButton("保存并加载", (d, w) -> {
                    String val = normalizeUrl(input.getText().toString());
                    saveServerUrl(val);
                    loadCurrentUrl();
                })
                .setNeutralButton("清缓存刷新", (d, w) -> {
                    webView.clearCache(true);
                    loadCurrentUrl();
                    Toast.makeText(this, "已清除缓存并刷新", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private Button createSmallPresetButton(String label) {
        Button btn = new Button(this);
        btn.setText(label);
        btn.setAllCaps(false);
        btn.setTextSize(12f);
        btn.setPadding(dp(10), dp(4), dp(10), dp(4));
        btn.setMinHeight(0);
        btn.setMinimumHeight(0);
        return btn;
    }

    private void loadCurrentUrl() {
        mainFrameFailed = false;
        errorOverlay.setVisibility(View.GONE);
        webView.loadUrl(getServerUrl());
    }

    private String getServerUrl() {
        SharedPreferences sp = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String saved = sp.getString(KEY_SERVER_URL, "");
        return (saved == null || saved.trim().isEmpty()) ? BuildConfig.DEFAULT_URL : saved;
    }

    private void saveServerUrl(String url) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString(KEY_SERVER_URL, url)
                .apply();
    }

    private String normalizeUrl(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) {
            return BuildConfig.DEFAULT_URL;
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://" + s;
        }
        return s;
    }

    /** 校验调试 Intent 覆写的服务地址是否属于白名单（本地回环、私网 LAN、Cloudflare 隧道或默认主机） */
    private boolean isAllowedServerUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) {
            return false;
        }
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            return false;
        }
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        if ("localhost".equals(lower) || "127.0.0.1".equals(lower) || "10.0.2.2".equals(lower)) {
            return true;
        }
        // 严格校验 RFC1918 私网 IPv4（四段 0-255 数字），防止 10.evil.com / 192.168.evil.com 等域名绕过
        String octet = "(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)";
        if (lower.matches("^10\\." + octet + "\\." + octet + "\\." + octet + "$")
                || lower.matches("^192\\.168\\." + octet + "\\." + octet + "$")
                || lower.matches("^172\\.(?:1[6-9]|2\\d|3[0-1])\\." + octet + "\\." + octet + "$")) {
            return true;
        }
        if (lower.length() > ".trycloudflare.com".length() && lower.endsWith(".trycloudflare.com")) {
            return true;
        }
        Uri defUri = Uri.parse(BuildConfig.DEFAULT_URL);
        String defHost = defUri.getHost();
        return defHost != null && defHost.equalsIgnoreCase(lower);
    }

    /** 仅允许与当前配置 server_url 同源（scheme + host + port 一致）的页面申请地理定位权限 */
    private boolean isSameOriginAsServer(String origin) {
        if (origin == null || origin.trim().isEmpty()) {
            return false;
        }
        Uri reqUri = Uri.parse(origin);
        Uri srvUri = Uri.parse(getServerUrl());
        if (reqUri.getScheme() == null || reqUri.getHost() == null
                || srvUri.getScheme() == null || srvUri.getHost() == null) {
            return false;
        }
        if (!reqUri.getScheme().equalsIgnoreCase(srvUri.getScheme())) {
            return false;
        }
        if (!reqUri.getHost().equalsIgnoreCase(srvUri.getHost())) {
            return false;
        }
        return effectivePort(reqUri) == effectivePort(srvUri);
    }

    private int effectivePort(Uri uri) {
        int port = uri.getPort();
        if (port > 0) {
            return port;
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private void ensureLocationPermissions() {
        boolean fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        boolean coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQ_LOCATION);
        }
    }

    private void applyStatusBarTheme(boolean dark) {
        int bgColor = Color.parseColor(dark ? "#0B0C10" : "#F2F2F7");
        rootLayout.setBackgroundColor(bgColor);
        Window window = getWindow();
        if (window == null) return;
        window.setStatusBarColor(bgColor);
        window.setNavigationBarColor(bgColor);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            WindowInsetsController ctrl = window.getInsetsController();
            if (ctrl != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(dark ? 0 : mask, mask);
            }
        } else {
            View decor = window.getDecorView();
            int flags = decor.getSystemUiVisibility();
            if (dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private class ThemeBridge {
        @JavascriptInterface
        public void syncTheme(String theme) {
            boolean dark = "dark".equalsIgnoreCase(theme);
            runOnUiThread(() -> applyStatusBarTheme(dark));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback == null) return;
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                ClipData clipData = data.getClipData();
                if (clipData != null && clipData.getItemCount() > 0) {
                    results = new Uri[clipData.getItemCount()];
                    for (int i = 0; i < clipData.getItemCount(); i++) {
                        results[i] = clipData.getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack() && errorOverlay.getVisibility() != View.VISIBLE) {
            webView.goBack();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 2000L) {
            finish();
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "再按一次退出" + getString(R.string.app_name), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            webView.removeJavascriptInterface("__waimaiShell");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
