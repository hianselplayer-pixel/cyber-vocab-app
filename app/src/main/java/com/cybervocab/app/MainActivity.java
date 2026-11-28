package com.cybervocab.app;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements TextToSpeech.OnInitListener {

    private static final String BASE_ORIGIN = "https://cybervocab.local/";
    private static final String GITHUB_COMMIT_API = "https://api.github.com/repos/hianselplayer-pixel/cyber-vocab-app/commits/main";
    private static final String GITHUB_RAW_HTML = "https://raw.githubusercontent.com/hianselplayer-pixel/cyber-vocab-app/main/index.html";
    private static final String PREFS_NAME = "cyber_vocab_ota_prefs";
    private static final String KEY_OTA_SHA = "last_ota_sha";
    private static final String LIVE_HTML_FILE = "live_index.html";

    private WebView webView;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private ValueCallback<Uri[]> filePathCallback;
    private long lastBackPressMs = 0L;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private final ActivityResultLauncher<Intent> fileChooserLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (filePathCallback == null) return;
                Uri[] uris = null;
                if (result.getResultCode() == RESULT_OK && result.getData() != null) {
                    Intent data = result.getData();
                    if (data.getData() != null) {
                        uris = new Uri[]{data.getData()};
                    } else if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                        int count = data.getClipData().getItemCount();
                        uris = new Uri[count];
                        for (int i = 0; i < count; i++) {
                            uris[i] = data.getClipData().getItemAt(i).getUri();
                        }
                    }
                }
                filePathCallback.onReceiveValue(uris);
                filePathCallback = null;
            });

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window window = getWindow();
        window.setStatusBarColor(Color.parseColor("#05060F"));
        window.setNavigationBarColor(Color.parseColor("#070A18"));

        tts = new TextToSpeech(this, this);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#05060F"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidNative");
        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    intent.setType("*/*");
                    fileChooserLauncher.launch(Intent.createChooser(intent, "選擇要匯入的題庫檔案 (CSV / JSON / TXT)"));
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    Toast.makeText(MainActivity.this, "無法開啟檔案選擇器", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }

            @Override
            public boolean onJsConfirm(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("確認操作")
                        .setMessage(message)
                        .setPositiveButton("確定", (d, w) -> result.confirm())
                        .setNegativeButton("取消", (d, w) -> result.cancel())
                        .setOnCancelListener(d -> result.cancel())
                        .show();
                return true;
            }

            @Override
            public boolean onJsAlert(WebView view, String url, String message, JsResult result) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("提示")
                        .setMessage(message)
                        .setPositiveButton("知道了", (d, w) -> result.confirm())
                        .setOnCancelListener(d -> result.confirm())
                        .show();
                return true;
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String defaultValue, JsPromptResult result) {
                return super.onJsPrompt(view, url, message, defaultValue, result);
            }
        });

        loadCurrentAppHtml();
        checkOtaUpdate(false);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                webView.evaluateJavascript(
                        "(function(){ return typeof window.__CYBER_HANDLE_BACK__ === 'function' ? window.__CYBER_HANDLE_BACK__() : false; })()",
                        val -> {
                            if ("true".equals(val)) {
                                return;
                            }
                            long now = System.currentTimeMillis();
                            if (now - lastBackPressMs < 1800) {
                                finish();
                            } else {
                                lastBackPressMs = now;
                                Toast.makeText(MainActivity.this, "再按一次返回鍵退出「英文單字特訓隨身寶」", Toast.LENGTH_SHORT).show();
                            }
                        }
                );
            }
        });
    }

    private void loadCurrentAppHtml() {
        try {
            File liveFile = new File(getFilesDir(), LIVE_HTML_FILE);
            String html;
            if (liveFile.exists() && liveFile.length() > 1000) {
                html = readStreamToString(new FileInputStream(liveFile));
            } else {
                html = readStreamToString(getAssets().open("index.html"));
            }
            webView.loadDataWithBaseURL(BASE_ORIGIN, html, "text/html", "UTF-8", null);
        } catch (Exception e) {
            webView.loadUrl("file:///android_asset/index.html");
        }
    }

    private String readStreamToString(InputStream is) throws Exception {
        try (InputStream in = is; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private String httpGetString(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", "CyberVocab-Android-OTA");
        conn.setRequestProperty("Cache-Control", "no-cache");
        int code = conn.getResponseCode();
        if (code != 200) {
            throw new Exception("HTTP " + code);
        }
        return readStreamToString(conn.getInputStream());
    }

    private void checkOtaUpdate(boolean manualTrigger) {
        executor.execute(() -> {
            try {
                String commitJson = httpGetString(GITHUB_COMMIT_API);
                JSONObject obj = new JSONObject(commitJson);
                String latestSha = obj.optString("sha", "").trim();
                if (latestSha.isEmpty()) return;

                SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                String savedSha = prefs.getString(KEY_OTA_SHA, "");
                File liveFile = new File(getFilesDir(), LIVE_HTML_FILE);

                if (latestSha.equals(savedSha) && liveFile.exists()) {
                    if (manualTrigger) {
                        String shortSha = latestSha.substring(0, Math.min(7, latestSha.length()));
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "✅ 目前已是雲端最新版本 (" + shortSha + ")", Toast.LENGTH_SHORT).show());
                    }
                    return;
                }

                String latestHtml = httpGetString(GITHUB_RAW_HTML + "?t=" + System.currentTimeMillis());
                if (!latestHtml.contains("<!DOCTYPE html>") || !latestHtml.contains("</html>")) {
                    throw new Exception("Invalid HTML payload");
                }

                File tmpFile = new File(getFilesDir(), LIVE_HTML_FILE + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmpFile)) {
                    fos.write(latestHtml.getBytes(StandardCharsets.UTF_8));
                    fos.flush();
                }
                if (liveFile.exists()) liveFile.delete();
                tmpFile.renameTo(liveFile);

                prefs.edit().putString(KEY_OTA_SHA, latestSha).apply();
                String shortSha = latestSha.substring(0, Math.min(7, latestSha.length()));

                runOnUiThread(() -> {
                    if (manualTrigger) {
                        Toast.makeText(MainActivity.this, "⚡ 已更新至最新版本 (" + shortSha + ")，正在重新載入...", Toast.LENGTH_SHORT).show();
                        loadCurrentAppHtml();
                    } else {
                        String js = "if (typeof window.__CYBER_OTA_READY__ === 'function') { window.__CYBER_OTA_READY__('" + shortSha + "'); }";
                        webView.evaluateJavascript(js, null);
                    }
                });
            } catch (Exception e) {
                if (manualTrigger) {
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "⚠️ 無法連線檢查更新（離線仍可正常使用）", Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true;
            tts.setLanguage(Locale.US);
        }
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        if (tts != null) {
            tts.stop();
            tts.shutdown();
        }
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    public class AndroidBridge {
        @JavascriptInterface
        public boolean isAndroidApp() {
            return true;
        }

        @JavascriptInterface
        public String getCurrentOtaVersion() {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String sha = prefs.getString(KEY_OTA_SHA, "");
            return sha.isEmpty() ? "內建版" : sha.substring(0, Math.min(7, sha.length()));
        }

        @JavascriptInterface
        public void checkUpdateNow() {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, "🔄 正在檢查 GitHub 最新版本...", Toast.LENGTH_SHORT).show());
            checkOtaUpdate(true);
        }

        @JavascriptInterface
        public void applyUpdateNow() {
            runOnUiThread(() -> {
                Toast.makeText(MainActivity.this, "⚡ 正在套用最新版本...", Toast.LENGTH_SHORT).show();
                loadCurrentAppHtml();
            });
        }

        @JavascriptInterface
        public void speak(String text, String langTag, float rate) {
            runOnUiThread(() -> {
                if (!ttsReady || tts == null || text == null || text.trim().isEmpty()) {
                    Toast.makeText(MainActivity.this, "語音引擎初始化中，請稍後再試", Toast.LENGTH_SHORT).show();
                    return;
                }
                Locale locale = "en-GB".equalsIgnoreCase(langTag) ? Locale.UK : Locale.US;
                tts.setLanguage(locale);
                tts.setSpeechRate(Math.max(0.5f, Math.min(1.8f, rate)));
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "vocab_" + System.currentTimeMillis());
            });
        }

        @JavascriptInterface
        public String saveFile(String filename, String content, String mimeType) {
            try {
                String safeName = (filename == null || filename.trim().isEmpty()) ? "cyber-vocab-export.txt" : filename.trim();
                String cleanMime = (mimeType == null || mimeType.trim().isEmpty()) ? "text/plain" : mimeType.split(";")[0].trim();
                byte[] data = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, cleanMime);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);

                    ContentResolver resolver = getContentResolver();
                    Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) return "ERR_URI";
                    try (OutputStream out = resolver.openOutputStream(uri)) {
                        if (out == null) return "ERR_STREAM";
                        out.write(data);
                        out.flush();
                    }
                } else {
                    File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                    if (!dir.exists()) dir.mkdirs();
                    File outFile = new File(dir, safeName);
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(data);
                        fos.flush();
                    }
                }
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "已儲存至手機「下載」資料夾：" + safeName, Toast.LENGTH_LONG).show());
                return "OK";
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "儲存失敗：" + e.getMessage(), Toast.LENGTH_LONG).show());
                return "ERR:" + e.getMessage();
            }
        }
    }
}
