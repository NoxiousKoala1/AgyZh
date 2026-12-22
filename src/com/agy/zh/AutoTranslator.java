package com.agy.zh;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 免费实时机翻引擎（基于 Google Translate 公开接口 + 本地持久化缓存）。
 * 永不阻塞 UI 主线程：命中缓存立即返回中文，未命中则后台异步翻译并在完成后触发界面刷新。
 */
public final class AutoTranslator {
    private static final int MAX_CACHE_ENTRIES = 4000;
    private static final int MAX_CHUNK_LEN = 1200;

    private final ConcurrentHashMap<String, String> cache = new ConcurrentHashMap<>();
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private final Set<String> failed = ConcurrentHashMap.newKeySet();
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    private final AtomicBoolean saveScheduled = new AtomicBoolean(false);

    private volatile File cacheFile;
    private volatile Runnable onTranslatedCallback;
    private volatile boolean enabled = true;

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setOnTranslatedCallback(Runnable callback) {
        this.onTranslatedCallback = callback;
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
            Iterator<String> keys = obj.keys();
            int count = 0;
            while (keys.hasNext()) {
                String k = keys.next();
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
                int count = 0;
                for (java.util.Map.Entry<String, String> e : cache.entrySet()) {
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
        if (!enabled || text == null) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return null;

        String hit = cache.get(trimmed);
        if (hit != null) {
            return hit;
        }
        if (failed.contains(trimmed) || !shouldTranslate(trimmed)) {
            return null;
        }
        if (inFlight.add(trimmed)) {
            pool.execute(() -> doTranslate(trimmed));
        }
        return null;
    }

    /**
     * 智能防误翻过滤器：只翻英文自然语言句子/思考过程/插件说明，跳过代码、路径、URL、邮箱与短品牌词。
     */
    static boolean shouldTranslate(String s) {
        int len = s.length();
        if (len < 12 || len > 4500) return false;

        // 必须包含空格（至少 2 个词，避免把单个标识符/品牌名翻乱）
        if (s.indexOf(' ') < 0) return false;

        // 跳过 URL、文件路径、邮箱、明显代码行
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

        if (asciiLetters < 10) return false;
        if (spaces < 1) return false;
        // 已经是中文为主的句子不再机翻（允许少量中文引用词如 The "思考过程" labels...）
        if (cjkChars > 0 && cjkChars * 3 > asciiLetters) return false;
        // 代码符号密度过高则跳过
        if (codeSymbols > 6 && codeSymbols * 12 > len) return false;
        // 含明显的命令行参数组合且几乎没有句读
        if (s.contains(" --") && !s.contains(". ")) return false;

        return true;
    }

    private void doTranslate(String text) {
        try {
            String translated = translateLongText(text);
            if (translated != null && !translated.isEmpty() && !translated.equals(text)) {
                cache.put(text, translated);
                scheduleSave();
                Runnable cb = this.onTranslatedCallback;
                if (cb != null) {
                    cb.run();
                }
            } else {
                failed.add(text);
            }
        } catch (Throwable t) {
            // 网络临时波动不永久拉黑，仅从 inFlight 移除
        } finally {
            inFlight.remove(text);
        }
    }

    private String translateLongText(String text) throws Exception {
        if (text.length() <= MAX_CHUNK_LEN) {
            return callGoogleTranslate(text);
        }
        // 按段落切分翻译，保持原有空行与换行结构
        String[] lines = text.split("\n", -1);
        StringBuilder sb = new StringBuilder();
        StringBuilder chunk = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (chunk.length() + line.length() + 1 > MAX_CHUNK_LEN && chunk.length() > 0) {
                String res = callGoogleTranslate(chunk.toString());
                if (res == null) return null;
                if (sb.length() > 0) sb.append('\n');
                sb.append(res);
                chunk.setLength(0);
            }
            if (chunk.length() > 0) chunk.append('\n');
            chunk.append(line);
        }
        if (chunk.length() > 0) {
            String res = callGoogleTranslate(chunk.toString());
            if (res == null) return null;
            if (sb.length() > 0) sb.append('\n');
            sb.append(res);
        }
        return sb.toString();
    }

    private String callGoogleTranslate(String query) throws Exception {
        String encoded = URLEncoder.encode(query, "UTF-8");
        String urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&q=" + encoded;
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)");
        int code = conn.getResponseCode();
        if (code != 200) {
            conn.disconnect();
            return null;
        }
        StringBuilder body = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                body.append(line);
            }
        } finally {
            conn.disconnect();
        }
        JSONArray root = new JSONArray(body.toString());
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
}
