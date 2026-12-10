package ru.mozgnet.gate;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Star Gate в стиле приложения Алисы. Окно — WebView с экраном из assets/gate.
 * Все запросы к облаку идут через мост Gate.call (HTTP + cookie владельца), голос — системный
 * распознаватель и синтезатор Android. Облако — neuro12-cloud >= 3.352 (устройства, код вместо токена).
 */
public class MainActivity extends Activity {
    WebView web;
    android.widget.FrameLayout root;
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService pool = Executors.newFixedThreadPool(4);
    TextToSpeech tts;
    boolean ttsOk;
    SpeechRecognizer rec;
    String cookie = "";
    SharedPreferences sp;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        sp = getSharedPreferences("gate", Context.MODE_PRIVATE);
        cookie = sp.getString("cookie", "");
        web = new WebView(this);
        web.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // v1.3: WebView — в контейнере; отступы от строки состояния, выреза и жестов задаются КОНТЕЙНЕРУ.
        // Отступ самому WebView содержимое не соблюдает: окна с position:fixed (панель настроек облака)
        // заезжали под часы и значки.
        root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(0xFF0B0F17);
        root.addView(web, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        root.setOnApplyWindowInsetsListener((View v, WindowInsets in) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets b = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = in.getInsets(WindowInsets.Type.ime());
                v.setPadding(b.left, b.top, b.right, Math.max(b.bottom, ime.bottom));
            } else {
                v.setPadding(in.getSystemWindowInsetLeft(), in.getSystemWindowInsetTop(),
                        in.getSystemWindowInsetRight(), in.getSystemWindowInsetBottom());
            }
            return Build.VERSION.SDK_INT >= 30 ? WindowInsets.CONSUMED : in;   // WebView внутри отступы уже не нужны
        });
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Gate(), "Gate");
        tts = new TextToSpeech(this, st -> {
            if (st == TextToSpeech.SUCCESS) {
                int r = tts.setLanguage(new Locale("ru", "RU"));
                ttsOk = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED;
            }
        });
        web.loadUrl("file:///android_asset/gate/index.html");
    }

    @Override
    protected void onDestroy() {
        try { if (rec != null) rec.destroy(); } catch (Exception ignored) { }
        try { if (tts != null) tts.shutdown(); } catch (Exception ignored) { }
        pool.shutdownNow();
        super.onDestroy();
    }

    void js(String code) {
        ui.post(() -> web.evaluateJavascript(code, null));
    }

    static String q(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }

    /** Мост JS -> Android. Ответы приходят вызовом window.onGate(id, json). */
    public class Gate {
        @JavascriptInterface
        public String load(String k) { return sp.getString("k_" + k, ""); }

        @JavascriptInterface
        public void save(String k, String v) { sp.edit().putString("k_" + k, v == null ? "" : v).apply(); }

        /** HTTP к облаку: method, полный url, тело JSON ('' — без тела). Cookie владельца хранится здесь. */
        @JavascriptInterface
        public void call(String id, String method, String url, String body) {
            pool.execute(() -> {
                JSONObject out = new JSONObject();
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                    c.setRequestMethod(method);
                    c.setConnectTimeout(6000);
                    c.setReadTimeout(120000);
                    c.setRequestProperty("Content-Type", "application/json");
                    if (!cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
                    if (body != null && !body.isEmpty()) {
                        c.setDoOutput(true);
                        try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
                    }
                    int code = c.getResponseCode();
                    String sc = c.getHeaderField("Set-Cookie");
                    if (sc != null && sc.contains("=")) {
                        cookie = sc.split(";")[0];
                        sp.edit().putString("cookie", cookie).apply();
                    }
                    InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                    StringBuilder sb = new StringBuilder();
                    if (is != null) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = is.read(buf)) > 0) sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                    }
                    out.put("status", code);
                    out.put("body", sb.toString());
                } catch (Exception e) {
                    try { out.put("status", 0); out.put("error", String.valueOf(e.getMessage())); } catch (Exception ignored) { }
                }
                js("window.onGate(" + q(id) + "," + q(out.toString()) + ")");
            });
        }

        /** Найти облако в Wi-Fi: [{ip, port, kind, url}...] */
        @JavascriptInterface
        public void scan(String id) {
            pool.execute(() -> {
                JSONArray res = new JSONArray();
                try {
                    JSONArray all = Scanner.scan((d, t, f) -> { });
                    for (int i = 0; i < all.length(); i++) {
                        JSONObject o = all.getJSONObject(i);
                        if (o.has("cloud")) res.put(o);
                    }
                } catch (Exception ignored) { }
                js("window.onGate(" + q(id) + "," + q(res.toString()) + ")");
            });
        }

        @JavascriptInterface
        public void speak(String text) {
            if (ttsOk && text != null) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "gate");
        }

        @JavascriptInterface
        public void stopSpeak() { if (tts != null) tts.stop(); }

        /** Голосовой ввод: результат — window.onGate(id, {"text":…} | {"error":…}). */
        @JavascriptInterface
        public void listen(String id) {
            ui.post(() -> {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 7);
                    js("window.onGate(" + q(id) + "," + q("{\"error\":\"Разрешите микрофон и нажмите ещё раз\"}") + ")");
                    return;
                }
                if (!SpeechRecognizer.isRecognitionAvailable(MainActivity.this)) {
                    js("window.onGate(" + q(id) + "," + q("{\"error\":\"На телефоне нет службы распознавания речи\"}") + ")");
                    return;
                }
                try { if (rec != null) rec.destroy(); } catch (Exception ignored) { }
                rec = SpeechRecognizer.createSpeechRecognizer(MainActivity.this);
                rec.setRecognitionListener(new RecognitionListener() {
                    public void onResults(Bundle r) {
                        ArrayList<String> l = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                        String t = (l == null || l.isEmpty()) ? "" : l.get(0);
                        JSONObject o = new JSONObject();
                        try { o.put("text", t); } catch (Exception ignored) { }
                        js("window.onGate(" + q(id) + "," + q(o.toString()) + ")");
                    }
                    public void onError(int e) {
                        js("window.onGate(" + q(id) + "," + q("{\"error\":\"Не расслышала (код " + e + ")\"}") + ")");
                    }
                    public void onReadyForSpeech(Bundle p) { js("window.onGateState && onGateState('listening')"); }
                    public void onBeginningOfSpeech() { }
                    public void onRmsChanged(float v) { }
                    public void onBufferReceived(byte[] b) { }
                    public void onEndOfSpeech() { js("window.onGateState && onGateState('thinking')"); }
                    public void onPartialResults(Bundle p) { }
                    public void onEvent(int t, Bundle p) { }
                });
                Intent it = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                it.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                it.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU");
                rec.startListening(it);
            });
        }
    }
}
