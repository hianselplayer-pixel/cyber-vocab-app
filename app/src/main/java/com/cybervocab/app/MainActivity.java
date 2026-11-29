package com.cybervocab.app;

import android.annotation.SuppressLint;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.tts.TextToSpeech;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.gms.tasks.Task;
import com.google.firebase.FirebaseApp;
import com.google.firebase.auth.AuthResult;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseUser;
import com.google.firebase.auth.OAuthProvider;
import com.google.firebase.firestore.DocumentReference;
import com.google.firebase.firestore.DocumentSnapshot;
import com.google.firebase.firestore.FirebaseFirestore;
import com.google.firebase.firestore.Query;

import org.json.JSONArray;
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
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements TextToSpeech.OnInitListener {

    private static final String BASE_ORIGIN = "https://cybervocab.local/";
    private static final String GITHUB_COMMIT_API = "https://api.github.com/repos/hianselplayer-pixel/cyber-vocab-app/commits/main";
    private static final String GITHUB_RAW_HTML = "https://raw.githubusercontent.com/hianselplayer-pixel/cyber-vocab-app/main/index.html";
    private static final String GITHUB_RAW_VERSION = "https://raw.githubusercontent.com/hianselplayer-pixel/cyber-vocab-app/main/version.json";
    private static final String DEFAULT_APK_URL = "https://github.com/hianselplayer-pixel/cyber-vocab-app/releases/latest/download/CyberVocab.apk";
    private static final String PREFS_NAME = "cyber_vocab_ota_prefs";
    private static final String KEY_OTA_SHA = "last_ota_sha";
    private static final String LIVE_HTML_FILE = "live_index.html";

    private WebView webView;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private ValueCallback<Uri[]> filePathCallback;
    private long lastBackPressMs = 0L;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private FirebaseAuth firebaseAuth;
    private FirebaseFirestore firestore;
    private String firebaseInitError = "";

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

        try {
            FirebaseApp.initializeApp(this);
            firebaseAuth = FirebaseAuth.getInstance();
            firestore = FirebaseFirestore.getInstance();
        } catch (Exception e) {
            firebaseInitError = e.getMessage() != null ? e.getMessage() : e.toString();
        }

        tts = new TextToSpeech(this, this);

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#05060F"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);

        webView.addJavascriptInterface(new AndroidBridge(), "AndroidNative");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request != null ? request.getUrl() : null;
                if (uri != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))) {
                    String host = uri.getHost() != null ? uri.getHost() : "";
                    if (!host.equals("cybervocab.local")) {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, uri));
                            return true;
                        } catch (Exception ignored) {}
                    }
                }
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                pushAuthStateToWeb();
            }
        });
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
        checkPendingGoogleSignIn();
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

    private void checkPendingGoogleSignIn() {
        if (firebaseAuth == null) return;
        Task<AuthResult> pending = firebaseAuth.getPendingAuthResult();
        if (pending != null) {
            pending.addOnSuccessListener(authResult -> {
                pushAuthStateToWeb();
                pullCloudSaveNative();
            }).addOnFailureListener(e ->
                    Toast.makeText(MainActivity.this, "Google 登入失敗：" + e.getMessage(), Toast.LENGTH_LONG).show()
            );
        }
    }

    private String serializeUser(FirebaseUser user) {
        if (user == null) return "";
        try {
            JSONObject obj = new JSONObject();
            obj.put("uid", user.getUid());
            obj.put("email", user.getEmail() != null ? user.getEmail() : "");
            obj.put("displayName", user.getDisplayName() != null ? user.getDisplayName() : "");
            obj.put("photoURL", user.getPhotoUrl() != null ? user.getPhotoUrl().toString() : "");
            return obj.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void pushAuthStateToWeb() {
        if (webView == null || firebaseAuth == null) return;
        String json = serializeUser(firebaseAuth.getCurrentUser());
        String b64 = Base64.encodeToString(json.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        runOnUiThread(() -> webView.evaluateJavascript(
                "if (typeof window.__CYBER_AUTH_STATE__ === 'function') { window.__CYBER_AUTH_STATE__('" + b64 + "'); }",
                null
        ));
    }

    private void notifyCloudResultToWeb(String status, String msg) {
        if (webView == null) return;
        String b64Msg = Base64.encodeToString((msg == null ? "" : msg).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        runOnUiThread(() -> webView.evaluateJavascript(
                "if (typeof window.__CYBER_CLOUD_STATUS__ === 'function') { window.__CYBER_CLOUD_STATUS__('" + status + "', '" + b64Msg + "'); }",
                null
        ));
    }

    private void pullCloudSaveNative() {
        if (firebaseAuth == null || firestore == null) return;
        FirebaseUser user = firebaseAuth.getCurrentUser();
        if (user == null) return;
        DocumentReference docRef = firestore.collection("users").document(user.getUid())
                .collection("saves").document("main");
        docRef.get().addOnSuccessListener(snapshot -> {
            if (snapshot != null && snapshot.exists()) {
                String payload = snapshot.getString("payload");
                Long updatedAt = snapshot.getLong("updatedAt");
                if (payload != null && !payload.isEmpty()) {
                    String b64 = Base64.encodeToString(payload.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                    long ts = updatedAt != null ? updatedAt : 0L;
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "if (typeof window.__CYBER_CLOUD_PULLED__ === 'function') { window.__CYBER_CLOUD_PULLED__('" + b64 + "', " + ts + "); }",
                            null
                    ));
                    return;
                }
            }
            notifyCloudResultToWeb("empty", "雲端尚無存檔，將自動上傳目前進度");
        }).addOnFailureListener(e ->
                notifyCloudResultToWeb("error", "讀取雲端失敗：" + e.getMessage())
        );
    }

    private void pushCloudSaveNative(String payloadJson) {
        if (firebaseAuth == null || firestore == null) return;
        FirebaseUser user = firebaseAuth.getCurrentUser();
        if (user == null) {
            notifyCloudResultToWeb("error", "尚未登入 Google 帳號");
            return;
        }
        if (payloadJson == null || payloadJson.isEmpty() || payloadJson.length() > 900000) {
            notifyCloudResultToWeb("error", "存檔資料大小超出限制");
            return;
        }
        Map<String, Object> doc = new HashMap<>();
        doc.put("payload", payloadJson);
        doc.put("updatedAt", System.currentTimeMillis());
        doc.put("version", 1);
        String dev = ("Android " + Build.MODEL).trim();
        if (dev.length() > 120) dev = dev.substring(0, 120);
        doc.put("device", dev.isEmpty() ? "Android APK" : dev);

        firestore.collection("users").document(user.getUid())
                .collection("saves").document("main")
                .set(doc)
                .addOnSuccessListener(unused -> notifyCloudResultToWeb("saved", "已同步至 Google 雲端"))
                .addOnFailureListener(e -> notifyCloudResultToWeb("error", "雲端寫入失敗：" + e.getMessage()));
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

    private long getInstalledVersionCode() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return pi.getLongVersionCode();
            }
            return pi.versionCode;
        } catch (Exception e) {
            return 1L;
        }
    }

    private void submitLeaderboardNative(String name, int xp, int level, int bossKills, int bossUnlocked, int bestCombo, int totalCorrect) {
        if (firebaseAuth == null || firestore == null) {
            notifyLeaderboardSubmitted(false, "Firebase 尚未初始化");
            return;
        }
        FirebaseUser user = firebaseAuth.getCurrentUser();
        if (user == null) {
            notifyLeaderboardSubmitted(false, "請先在「設定」登入帳號後即可加入世界排行榜");
            return;
        }
        String cleanName = (name == null ? "" : name).trim();
        if (cleanName.isEmpty()) {
            String dn = user.getDisplayName();
            if (dn != null && !dn.trim().isEmpty()) {
                cleanName = dn.trim();
            } else if (user.getEmail() != null && user.getEmail().contains("@")) {
                cleanName = user.getEmail().substring(0, user.getEmail().indexOf('@'));
            } else {
                cleanName = "CyberPlayer";
            }
        }
        if (cleanName.length() > 32) cleanName = cleanName.substring(0, 32);

        Map<String, Object> doc = new HashMap<>();
        doc.put("name", cleanName);
        doc.put("xp", Math.max(0, Math.min(99999999, xp)));
        doc.put("level", Math.max(1, Math.min(99999, level)));
        doc.put("bossKills", Math.max(0, Math.min(9999999, bossKills)));
        doc.put("bossUnlocked", Math.max(0, Math.min(200, bossUnlocked)));
        doc.put("bestCombo", Math.max(0, Math.min(999999, bestCombo)));
        doc.put("totalCorrect", Math.max(0, Math.min(99999999, totalCorrect)));
        doc.put("updatedAt", System.currentTimeMillis());

        firestore.collection("leaderboard").document(user.getUid())
                .set(doc)
                .addOnSuccessListener(unused -> notifyLeaderboardSubmitted(true, "已更新世界排名"))
                .addOnFailureListener(e -> notifyLeaderboardSubmitted(false, "上傳排名失敗：" + e.getMessage()));
    }

    private void notifyLeaderboardSubmitted(boolean ok, String msg) {
        if (webView == null) return;
        String b64 = Base64.encodeToString((msg == null ? "" : msg).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        runOnUiThread(() -> webView.evaluateJavascript(
                "if (typeof window.__CYBER_LB_SUBMITTED__ === 'function') { window.__CYBER_LB_SUBMITTED__(" + (ok ? "true" : "false") + ", '" + b64 + "'); }",
                null
        ));
    }

    private void fetchLeaderboardNative(String sortField, int limitCount) {
        if (firestore == null) {
            notifyLeaderboardError("Firebase 尚未初始化");
            return;
        }
        String field = "xp";
        if ("bossKills".equals(sortField) || "bestCombo".equals(sortField) || "totalCorrect".equals(sortField)) {
            field = sortField;
        }
        final String finalField = field;
        int safeLimit = Math.max(1, Math.min(50, limitCount));
        String myUid = (firebaseAuth != null && firebaseAuth.getCurrentUser() != null)
                ? firebaseAuth.getCurrentUser().getUid()
                : "";

        firestore.collection("leaderboard")
                .orderBy(finalField, Query.Direction.DESCENDING)
                .limit(safeLimit)
                .get()
                .addOnSuccessListener(querySnapshot -> {
                    try {
                        JSONArray arr = new JSONArray();
                        for (DocumentSnapshot snap : querySnapshot.getDocuments()) {
                            JSONObject row = new JSONObject();
                            String uid = snap.getId();
                            row.put("uid", uid);
                            row.put("isMe", !myUid.isEmpty() && myUid.equals(uid));
                            row.put("name", snap.getString("name") != null ? snap.getString("name") : "匿名玩家");
                            Long xpVal = snap.getLong("xp");
                            Long lvVal = snap.getLong("level");
                            Long bkVal = snap.getLong("bossKills");
                            Long buVal = snap.getLong("bossUnlocked");
                            Long bcVal = snap.getLong("bestCombo");
                            Long tcVal = snap.getLong("totalCorrect");
                            Long updVal = snap.getLong("updatedAt");
                            row.put("xp", xpVal != null ? xpVal : 0L);
                            row.put("level", lvVal != null ? lvVal : 1L);
                            row.put("bossKills", bkVal != null ? bkVal : 0L);
                            row.put("bossUnlocked", buVal != null ? buVal : 0L);
                            row.put("bestCombo", bcVal != null ? bcVal : 0L);
                            row.put("totalCorrect", tcVal != null ? tcVal : 0L);
                            row.put("updatedAt", updVal != null ? updVal : 0L);
                            arr.put(row);
                        }
                        String b64 = Base64.encodeToString(arr.toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
                        runOnUiThread(() -> webView.evaluateJavascript(
                                "if (typeof window.__CYBER_LB_LOADED__ === 'function') { window.__CYBER_LB_LOADED__('" + b64 + "', '" + finalField + "'); }",
                                null
                        ));
                    } catch (Exception e) {
                        notifyLeaderboardError("解析排行榜失敗：" + e.getMessage());
                    }
                })
                .addOnFailureListener(e -> notifyLeaderboardError("讀取世界排行榜失敗：" + e.getMessage()));
    }

    private void notifyLeaderboardError(String msg) {
        if (webView == null) return;
        String b64 = Base64.encodeToString((msg == null ? "" : msg).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        runOnUiThread(() -> webView.evaluateJavascript(
                "if (typeof window.__CYBER_LB_ERROR__ === 'function') { window.__CYBER_LB_ERROR__('" + b64 + "'); }",
                null
        ));
    }

    private void checkOtaUpdate(boolean manualTrigger) {
        executor.execute(() -> {
            // 1. Check Native APK Version (version.json) first
            try {
                String verJson = httpGetString(GITHUB_RAW_VERSION + "?t=" + System.currentTimeMillis());
                JSONObject vo = new JSONObject(verJson);
                long remoteCode = vo.optLong("versionCode", 0L);
                String remoteName = vo.optString("versionName", "");
                String apkUrl = vo.optString("apkUrl", DEFAULT_APK_URL);
                if (remoteCode > getInstalledVersionCode()) {
                    String safeVer = remoteName.replace("'", "");
                    String safeUrl = apkUrl.replace("'", "");
                    runOnUiThread(() -> webView.evaluateJavascript(
                            "if (typeof window.__CYBER_APK_UPDATE__ === 'function') { window.__CYBER_APK_UPDATE__('" + safeVer + "', '" + safeUrl + "'); }",
                            null
                    ));
                }
            } catch (Exception ignored) {}

            // 2. Check Web HTML OTA Hot-Update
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
        public boolean hasNativeCloudAuth() {
            return firebaseAuth != null && firestore != null;
        }

        @JavascriptInterface
        public String getFirebaseInitError() {
            return firebaseInitError != null ? firebaseInitError : "";
        }

        @JavascriptInterface
        public String getAppSha1() {
            try {
                PackageInfo info;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES);
                    Signature[] sigs = info.signingInfo.getApkContentsSigners();
                    if (sigs != null && sigs.length > 0) {
                        MessageDigest md = MessageDigest.getInstance("SHA-1");
                        byte[] digest = md.digest(sigs[0].toByteArray());
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < digest.length; i++) {
                            if (i > 0) sb.append(":");
                            sb.append(String.format("%02X", digest[i]));
                        }
                        return sb.toString();
                    }
                }
            } catch (Exception ignored) {}
            return "";
        }

        @JavascriptInterface
        public void openExternalUrl(String url) {
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "無法開啟連結", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public String getAuthUserJson() {
            if (firebaseAuth == null) return "";
            return serializeUser(firebaseAuth.getCurrentUser());
        }

        @JavascriptInterface
        public void signInEmail(String email, String password, boolean createAccount) {
            runOnUiThread(() -> {
                if (firebaseAuth == null) {
                    notifyCloudResultToWeb("error", "Firebase 尚未初始化：" + firebaseInitError);
                    return;
                }
                Task<AuthResult> task = createAccount
                        ? firebaseAuth.createUserWithEmailAndPassword(email, password)
                        : firebaseAuth.signInWithEmailAndPassword(email, password);
                task.addOnSuccessListener(authResult -> {
                    Toast.makeText(MainActivity.this, "✅ 帳號登入成功！正在同步進度...", Toast.LENGTH_SHORT).show();
                    pushAuthStateToWeb();
                    pullCloudSaveNative();
                }).addOnFailureListener(e -> {
                    String msg = e.getMessage() != null ? e.getMessage() : "驗證失敗";
                    Toast.makeText(MainActivity.this, "❌ " + msg, Toast.LENGTH_LONG).show();
                    notifyCloudResultToWeb("error", msg);
                });
            });
        }

        @JavascriptInterface
        public void signInGoogle() {
            runOnUiThread(() -> {
                if (firebaseAuth == null) {
                    Toast.makeText(MainActivity.this, "Firebase 尚未初始化：" + firebaseInitError, Toast.LENGTH_LONG).show();
                    notifyCloudResultToWeb("error", "Firebase 初始化失敗：" + firebaseInitError);
                    return;
                }
                OAuthProvider.Builder provider = OAuthProvider.newBuilder("google.com");
                provider.addCustomParameter("prompt", "select_account");
                firebaseAuth.startActivityForSignInWithProvider(MainActivity.this, provider.build())
                        .addOnSuccessListener(authResult -> {
                            Toast.makeText(MainActivity.this, "✅ Google 帳號登入成功！正在同步進度...", Toast.LENGTH_SHORT).show();
                            pushAuthStateToWeb();
                            pullCloudSaveNative();
                        })
                        .addOnFailureListener(e -> {
                            String msg = e.getMessage() != null ? e.getMessage() : e.toString();
                            Toast.makeText(MainActivity.this, "❌ Google 登入失敗：" + msg, Toast.LENGTH_LONG).show();
                            notifyCloudResultToWeb("error", "Google 登入失敗：" + msg);
                        });
            });
        }

        @JavascriptInterface
        public void signOutGoogle() {
            runOnUiThread(() -> {
                if (firebaseAuth != null) {
                    firebaseAuth.signOut();
                }
                pushAuthStateToWeb();
                Toast.makeText(MainActivity.this, "已登出 Google 帳號（本機進度仍保留）", Toast.LENGTH_SHORT).show();
            });
        }

        @JavascriptInterface
        public void cloudPullSave() {
            runOnUiThread(MainActivity.this::pullCloudSaveNative);
        }

        @JavascriptInterface
        public void cloudPushSave(String payloadJson) {
            runOnUiThread(() -> pushCloudSaveNative(payloadJson));
        }

        @JavascriptInterface
        public String getCurrentOtaVersion() {
            SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String sha = prefs.getString(KEY_OTA_SHA, "");
            return sha.isEmpty() ? "v3.0" : sha.substring(0, Math.min(7, sha.length()));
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
        public void leaderboardSubmit(String name, int xp, int level, int bossKills, int bossUnlocked, int bestCombo, int totalCorrect) {
            runOnUiThread(() -> submitLeaderboardNative(name, xp, level, bossKills, bossUnlocked, bestCombo, totalCorrect));
        }

        @JavascriptInterface
        public void leaderboardFetch(String sortField, int limitCount) {
            runOnUiThread(() -> fetchLeaderboardNative(sortField, limitCount));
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
