package com.agy.zh;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 多引擎实时机翻引擎（支持 Google 免费接口 / OpenAI 兼容大模型 / DeepLX / DeepL 官方 API）。
 * 永不阻塞 UI 主线程：命中缓存立即返回中文，未命中则后台异步翻译并在完成后触发回调与本地缓存。
 */
public final class AutoTranslator {
    private static final int MAX_CACHE_ENTRIES = 4000;
    private static final int MAX_CHUNK_LEN = 1200;
    private static final long FAIL_COOLDOWN_MS = 60_000L;
    private static final String META_CACHE_VER_KEY = "__agyzh_cache_ver__";

    public interface TranslationListener {
        void onTranslated(String sourceText, String translatedText);
    }

    public static final class TestResult {
        public final boolean ok;
        public final String translated;
        public final String error;
        public final long elapsedMs;
        public final String endpoint;

        TestResult(boolean ok, String translated, String error, long elapsedMs, String endpoint) {
            this.ok = ok;
            this.translated = translated;
            this.error = error;
            this.elapsedMs = elapsedMs;
            this.endpoint = endpoint;
        }
    }

    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Long> failedUntil = new ConcurrentHashMap<>();
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final AtomicBoolean saveScheduled = new AtomicBoolean(false);

    private volatile File cacheFile;
    private volatile TranslationListener listener;
    private volatile Prefs.Config config = new Prefs.Config();
    private volatile long activeCacheVersion = 1L;
    private volatile String lastEngineSig = "";

    public void setListener(TranslationListener listener) {
        this.listener = listener;
    }

    public void setEnabled(boolean enabled) {
        Prefs.Config c = this.config;
        c.autoTranslate = enabled;
    }

    public boolean isEnabled() {
        return config.autoTranslate;
    }

    public void applyConfig(Prefs.Config newCfg) {
        if (newCfg == null) return;
        boolean cacheCleared = false;
        if (newCfg.cacheVersion != this.activeCacheVersion) {
            this.activeCacheVersion = newCfg.cacheVersion;
            clearCacheInternal();
            cacheCleared = true;
        }
        String sig = newCfg.engineSignature();
        if (!sig.equals(this.lastEngineSig)) {
            this.lastEngineSig = sig;
            failedUntil.clear();
        }
        this.config = newCfg;
        if (cacheCleared) {
            Log.i("机翻缓存已重置（version=" + activeCacheVersion + "）");
        }
    }

    private void clearCacheInternal() {
        cache.clear();
        failedUntil.clear();
        File f = this.cacheFile;
        if (f != null && f.exists()) {
            try { f.delete(); } catch (Throwable ignored) {}
        }
    }

    public void initCacheFile(File dir) {
        if (dir == null) return;
        File f = new File(dir, "auto_cache.json");
        this.cacheFile = f;
        if (f.isFile()) {
            pool.execute(() -> loadCacheFromDisk(f));
        }
    }

    private void loadCacheFromDisk(File f) {
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) Math.min(f.length(), 8 * 1024 * 1024)];
            int read = 0;
            while (read < buf.length) {
                int n = fis.read(buf, read, buf.length - read);
                if (n < 0) break;
                read += n;
            }
            String json = new String(buf, 0, read, StandardCharsets.UTF_8);
            JSONObject obj = new JSONObject(json);
            long diskVer = obj.optLong(META_CACHE_VER_KEY, 1L);
            if (diskVer != this.activeCacheVersion) {
                f.delete();
                Log.i("检测到旧版本机翻缓存，已自动清理");
                return;
            }
            Iterator<String> keys = obj.keys();
            int count = 0;
            while (keys.hasNext()) {
                String k = keys.next();
                if (META_CACHE_VER_KEY.equals(k)) continue;
                String v = obj.optString(k, null);
                if (v != null && !v.isEmpty()) {
                    cache.put(k, v);
                    count++;
                }
            }
            Log.i("机翻缓存已加载：" + count + " 条");
        } catch (Throwable t) {
            Log.w("读取机翻缓存失败：" + t.getMessage());
        }
    }

    private void scheduleSave() {
        final File f = this.cacheFile;
        if (f == null) return;
        if (!saveScheduled.compareAndSet(false, true)) return;
        pool.execute(() -> {
            try {
                Thread.sleep(2000);
                saveScheduled.set(false);
                JSONObject obj = new JSONObject();
                obj.put(META_CACHE_VER_KEY, activeCacheVersion);
                int count = 0;
                for (Map.Entry<String, String> e : cache.entrySet()) {
                    if (count++ >= MAX_CACHE_ENTRIES) break;
                    obj.put(e.getKey(), e.getValue());
                }
                File tmp = new File(f.getParentFile(), "auto_cache.json.tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                }
                if (!tmp.renameTo(f)) {
                    try (FileOutputStream fos = new FileOutputStream(f)) {
                        fos.write(obj.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    tmp.delete();
                }
            } catch (Throwable t) {
                saveScheduled.set(false);
            }
        });
    }

    /**
     * 命中缓存立刻返回中文；未命中则按智能过滤规则决定是否提交后台异步翻译，同时返回 null。
     */
    public String translateOrEnqueue(String text) {
        Prefs.Config cfg = this.config;
        if (!cfg.autoTranslate || text == null) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return null;

        String hit = cache.get(trimmed);
        if (hit != null) {
            return hit;
        }
        Long until = failedUntil.get(trimmed);
        if (until != null && System.currentTimeMillis() < until) {
            return null;
        }
        if (!shouldTranslate(trimmed, cfg.minLength)) {
            return null;
        }
        if (inFlight.add(trimmed)) {
            final Prefs.Config snap = cfg;
            pool.execute(() -> doTranslate(trimmed, snap));
        }
        return null;
    }

    /**
     * 专供设置页“测试翻译”按钮调用（需在子线程执行），返回译文、耗时与详细报错。
     */
    public static TestResult translateSyncForTest(String text, Prefs.Config cfg) {
        long start = System.currentTimeMillis();
        String endpoint = resolveEndpointPreview(cfg);
        try {
            String out = translateLongText(text.trim(), cfg);
            long elapsed = System.currentTimeMillis() - start;
            if (out == null || out.trim().isEmpty()) {
                return new TestResult(false, null, "接口返回内容为空，请检查 API 地址、密钥或模型名", elapsed, endpoint);
            }
            return new TestResult(true, out.trim(), null, elapsed, endpoint);
        } catch (Throwable t) {
            long elapsed = System.currentTimeMillis() - start;
            String msg = t.getMessage();
            if (msg == null || msg.isEmpty()) msg = t.getClass().getSimpleName();
            return new TestResult(false, null, msg, elapsed, endpoint);
        }
    }

    public boolean shouldConsider(String s) {
        if (s == null) return false;
        return shouldTranslate(s.trim(), config.minLength);
    }

    static boolean shouldTranslate(String s) {
        return shouldTranslate(s, Prefs.DEFAULT_MIN_LENGTH);
    }

    /**
     * 智能防误翻过滤器：只翻英文自然语言句子/思考过程/插件说明，跳过代码、路径、URL、邮箱与短品牌词。
     */
    static boolean shouldTranslate(String s, int minLen) {
        int len = s.length();
        if (len < minLen || len > 4500) return false;
        if (s.indexOf(' ') < 0) return false;

        String lower = s.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("file://") || lower.startsWith("content://")
                || lower.startsWith("/") || lower.startsWith("c:\\") || lower.startsWith("d:\\")
                || lower.startsWith("{") || lower.startsWith("[") || lower.startsWith("<?")
                || lower.startsWith("import ") || lower.startsWith("package ")
                || lower.startsWith("public class ") || lower.startsWith("private ")
                || lower.startsWith("def ") || lower.startsWith("function ")
                || lower.startsWith("const ") || lower.startsWith("let ")
                || lower.startsWith("adb ") || lower.startsWith("git ")
                || lower.startsWith("npm ") || lower.startsWith("python ")
                || lower.startsWith("select ") || lower.startsWith("from ")) {
            return false;
        }

        int asciiLetters = 0;
        int cjkChars = 0;
        int codeSymbols = 0;
        int spaces = 0;
        for (int i = 0; i < len; i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) {
                asciiLetters++;
            } else if (c >= 0x4E00 && c <= 0x9FFF) {
                cjkChars++;
            } else if (c == ' ') {
                spaces++;
            } else if (c == '{' || c == '}' || c == ';' || c == '=' || c == '<' || c == '>' || c == '|') {
                codeSymbols++;
            }
        }

        if (asciiLetters < Math.min(10, Math.max(4, minLen - 2))) return false;
        if (spaces < 1) return false;
        if (cjkChars > 0 && cjkChars * 3 > asciiLetters) return false;
        if (codeSymbols > 6 && codeSymbols * 12 > len) return false;
        if (s.contains(" --") && !s.contains(". ")) return false;

        return true;
    }

    private void doTranslate(String text, Prefs.Config cfg) {
        try {
            String translated = translateLongText(text, cfg);
            if (translated != null && !translated.isEmpty() && !translated.equals(text)) {
                cache.put(text, translated);
                failedUntil.remove(text);
                scheduleSave();
                TranslationListener l = this.listener;
                if (l != null) {
                    l.onTranslated(text, translated);
                }
            } else {
                failedUntil.put(text, System.currentTimeMillis() + FAIL_COOLDOWN_MS);
            }
        } catch (Throwable t) {
            failedUntil.put(text, System.currentTimeMillis() + FAIL_COOLDOWN_MS);
        } finally {
            inFlight.remove(text);
        }
    }

    private static String translateLongText(String text, Prefs.Config cfg) throws Exception {
        if (text.length() <= MAX_CHUNK_LEN) {
            return dispatchEngine(text, cfg);
        }
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        StringBuilder chunk = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (chunk.length() + line.length() + 1 > MAX_CHUNK_LEN && chunk.length() > 0) {
                String res = dispatchEngine(chunk.toString(), cfg);
                if (res == null) return null;
                if (sb.length() > 0) sb.append('\n');
                sb.append(res);
                chunk.setLength(0);
            }
            if (chunk.length() > 0) chunk.append('\n');
            chunk.append(line);
        }
        if (chunk.length() > 0) {
            String res = dispatchEngine(chunk.toString(), cfg);
            if (res == null) return null;
            if (sb.length() > 0) sb.append('\n');
            sb.append(res);
        }
        return sb.toString();
    }

    private static String dispatchEngine(String query, Prefs.Config cfg) throws Exception {
        String eng = cfg.engine == null ? Prefs.ENGINE_GOOGLE : cfg.engine;
        switch (eng) {
            case Prefs.ENGINE_OPENAI:
                return callOpenAiCompatible(query, cfg);
            case Prefs.ENGINE_DEEPLX:
                return callDeepLX(query, cfg);
            case Prefs.ENGINE_DEEPL:
                return callDeepL(query, cfg);
            case Prefs.ENGINE_GOOGLE:
            default:
                return callGoogleTranslate(query, cfg);
        }
    }

    static String resolveEndpointPreview(Prefs.Config cfg) {
        String eng = cfg.engine == null ? Prefs.ENGINE_GOOGLE : cfg.engine;
        String custom = cfg.apiUrl == null ? "" : cfg.apiUrl.trim();
        switch (eng) {
            case Prefs.ENGINE_OPENAI:
                return normalizeOpenAiUrl(custom);
            case Prefs.ENGINE_DEEPLX:
                return custom.isEmpty() ? Prefs.DEFAULT_DEEPLX_URL : custom;
            case Prefs.ENGINE_DEEPL:
                if (!custom.isEmpty()) return custom;
                boolean isFree = cfg.apiKey != null && cfg.apiKey.trim().endsWith(":fx");
                return isFree ? "https://api-free.deepl.com/v2/translate" : "https://api.deepl.com/v2/translate";
            case Prefs.ENGINE_GOOGLE:
            default:
                return normalizeGoogleUrl(custom);
        }
    }

    static String normalizeGoogleUrl(String custom) {
        if (custom == null || custom.isEmpty()) return Prefs.DEFAULT_GOOGLE_URL;
        String u = custom.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (!u.contains("translate_a/single")) {
            u = u + "/translate_a/single";
        }
        return u;
    }

    static String normalizeOpenAiUrl(String custom) {
        if (custom == null || custom.isEmpty()) return Prefs.DEFAULT_OPENAI_URL;
        String u = custom.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith("/chat/completions")) return u;
        if (u.endsWith("/v1")) return u + "/chat/completions";
        return u + "/v1/chat/completions";
    }

    private static String callGoogleTranslate(String query, Prefs.Config cfg) throws Exception {
        String encoded = URLEncoder.encode(query, "UTF-8").replace("+", "%20");
        String base = normalizeGoogleUrl(cfg.apiUrl);
        String sep = base.contains("?") ? "&" : "?";
        String urlStr = base + sep + "client=gtx&sl=auto&tl=zh-CN&dt=t&q=" + encoded;
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(10000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)");
        String body = readHttpBody(conn);
        JSONArray root = new JSONArray(body);
        JSONArray sentences = root.optJSONArray(0);
        if (sentences == null) return null;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < sentences.length(); i++) {
            JSONArray seg = sentences.optJSONArray(i);
            if (seg != null && !seg.isNull(0)) {
                out.append(seg.optString(0, ""));
            }
        }
        return out.toString();
    }

    private static String callDeepLX(String query, Prefs.Config cfg) throws Exception {
        String urlStr = (cfg.apiUrl == null || cfg.apiUrl.trim().isEmpty())
                ? Prefs.DEFAULT_DEEPLX_URL : cfg.apiUrl.trim();
        JSONObject payload = new JSONObject();
        payload.put("text", query);
        payload.put("source_lang", "auto");
        payload.put("target_lang", "ZH");

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (cfg.apiKey != null && !cfg.apiKey.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey.trim());
        }
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
        String body = readHttpBody(conn);
        JSONObject resp = new JSONObject(body);
        String data = resp.optString("data", "");
        if (!data.isEmpty()) return data;
        JSONArray trans = resp.optJSONArray("translations");
        if (trans != null && trans.length() > 0) {
            return trans.getJSONObject(0).optString("text", null);
        }
        return null;
    }

    private static String callDeepL(String query, Prefs.Config cfg) throws Exception {
        String key = cfg.apiKey == null ? "" : cfg.apiKey.trim();
        if (key.isEmpty()) throw new IllegalArgumentException("请先填写 DeepL API Key");
        String urlStr = resolveEndpointPreview(cfg);

        JSONObject payload = new JSONObject();
        JSONArray texts = new JSONArray();
        texts.put(query);
        payload.put("text", texts);
        payload.put("target_lang", "ZH");

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(7000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        conn.setRequestProperty("Authorization", "DeepL-Auth-Key " + key);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
        String body = readHttpBody(conn);
        JSONObject resp = new JSONObject(body);
        JSONArray trans = resp.optJSONArray("translations");
        if (trans != null && trans.length() > 0) {
            return trans.getJSONObject(0).optString("text", null);
        }
        return null;
    }

    private static String callOpenAiCompatible(String query, Prefs.Config cfg) throws Exception {
        String urlStr = normalizeOpenAiUrl(cfg.apiUrl);
        String model = (cfg.apiModel == null || cfg.apiModel.trim().isEmpty())
                ? Prefs.DEFAULT_OPENAI_MODEL : cfg.apiModel.trim();
        String prompt = (cfg.apiPrompt == null || cfg.apiPrompt.trim().isEmpty())
                ? Prefs.DEFAULT_OPENAI_PROMPT : cfg.apiPrompt.trim();

        JSONObject payload = new JSONObject();
        payload.put("model", model);
        payload.put("temperature", 0.2);
        JSONArray messages = new JSONArray();
        JSONObject sysMsg = new JSONObject();
        sysMsg.put("role", "system");
        sysMsg.put("content", prompt);
        messages.put(sysMsg);
        JSONObject userMsg = new JSONObject();
        userMsg.put("role", "user");
        userMsg.put("content", query);
        messages.put(userMsg);
        payload.put("messages", messages);

        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(25000);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        if (cfg.apiKey != null && !cfg.apiKey.trim().isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + cfg.apiKey.trim());
        }
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
        }
        String body = readHttpBody(conn);
        JSONObject resp = new JSONObject(body);
        JSONArray choices = resp.optJSONArray("choices");
        if (choices != null && choices.length() > 0) {
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg != null) {
                String content = msg.optString("content", "");
                return content.trim();
            }
        }
        return null;
    }

    private static String readHttpBody(HttpURLConnection conn) throws Exception {
        try {
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line);
                    }
                }
            }
            if (code < 200 || code >= 300) {
                String snippet = sb.length() > 220 ? sb.substring(0, 220) + "..." : sb.toString();
                throw new RuntimeException("HTTP " + code + (snippet.isEmpty() ? "" : ": " + snippet));
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }
}
