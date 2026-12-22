package com.agy.zh;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 词典（用户自定义 > 外部 JSON > 内置词典）+ 正则模板 + 多引擎实时机翻统一调度器。
 */
public final class Translator {
    public static final String SRC_RES = "res";
    public static final String SRC_VIEW = "view";
    public static final String SRC_LAYOUT = "layout";

    private static final Pattern PLACEHOLDER_RE = Pattern.compile("%(?:\\d+\\$)?[sdfxXeEgGc]");

    private static final class Rule {
        final Pattern pattern;
        final String replacement;
        Rule(Pattern p, String r) {
            this.pattern = p;
            this.replacement = r;
        }
    }

    private final ConcurrentHashMap<String, String> exact = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> customExact = new ConcurrentHashMap<>();
    private volatile List<Rule> patterns = Collections.emptyList();
    private final Set<String> dumped = ConcurrentHashMap.newKeySet();

    public volatile boolean moduleEnabled = true;
    public volatile boolean layoutHookEnabled = true;
    public volatile boolean viewHookEnabled = true;
    public volatile boolean autoTranslateEnabled = true;

    private volatile File dumpFile;
    public final AutoTranslator autoTranslator = new AutoTranslator();

    public int loadFromApk(String modulePath) {
        if (modulePath == null) return 0;
        try (ZipFile zf = new ZipFile(modulePath)) {
            ZipEntry entry = zf.getEntry("assets/zh_CN.json");
            if (entry == null) return 0;
            try (InputStream is = zf.getInputStream(entry)) {
                return loadJsonStream(is, false);
            }
        } catch (Throwable t) {
            Log.e("加载内置 assets/zh_CN.json 失败", t);
            return 0;
        }
    }

    public int loadFromFile(File file) {
        if (file == null || !file.isFile()) return 0;
        try (FileInputStream fis = new FileInputStream(file)) {
            return loadJsonStream(fis, true);
        } catch (Throwable t) {
            Log.e("加载外部词典失败: " + file.getAbsolutePath(), t);
            return 0;
        }
    }

    public void applyUserConfig(Prefs.Config cfg, File extDir) {
        if (cfg == null) return;
        this.moduleEnabled = cfg.moduleEnabled;
        this.layoutHookEnabled = cfg.layoutHook;
        this.viewHookEnabled = cfg.viewHook;
        this.autoTranslateEnabled = cfg.autoTranslate;
        this.autoTranslator.applyConfig(cfg);

        // 热更新用户自定义词条（最高优先级）
        customExact.clear();
        Map<String, String> parsed = Prefs.parseCustomDict(cfg.customDict);
        for (Map.Entry<String, String> e : parsed.entrySet()) {
            if (placeholdersMatch(e.getKey(), e.getValue())) {
                customExact.put(e.getKey(), e.getValue());
            }
        }

        if (extDir != null) {
            File dumpFlag = new File(extDir, "agy_zh_dump");
            if (cfg.dumpUntranslated || dumpFlag.exists()) {
                this.dumpFile = new File(extDir, "untranslated.txt");
            } else {
                this.dumpFile = null;
            }
        }
    }

    public int getBuiltInCount() {
        return exact.size() + patterns.size();
    }

    public int getCustomCount() {
        return customExact.size();
    }

    private int loadJsonStream(InputStream is, boolean isOverride) throws Exception {
        byte[] data = readAllBytes(is);
        String jsonStr = new String(data, StandardCharsets.UTF_8);
        JSONObject root = new JSONObject(jsonStr);

        JSONObject opts = root.optJSONObject("options");
        if (opts != null) {
            if (opts.has("layoutHook")) layoutHookEnabled = opts.optBoolean("layoutHook", true);
            if (opts.has("viewHook")) viewHookEnabled = opts.optBoolean("viewHook", true);
            if (opts.has("autoTranslate")) autoTranslateEnabled = opts.optBoolean("autoTranslate", true);
            autoTranslator.setEnabled(autoTranslateEnabled);
        }

        int count = 0;
        JSONObject exObj = root.optJSONObject("exact");
        if (exObj != null) {
            Iterator<String> it = exObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                String v = exObj.optString(k, null);
                if (v != null && !v.isEmpty() && placeholdersMatch(k, v)) {
                    exact.put(k, v);
                    count++;
                }
            }
        }

        JSONArray patArr = root.optJSONArray("patterns");
        if (patArr != null) {
            List<Rule> list = new ArrayList<>();
            for (int i = 0; i < patArr.length(); i++) {
                JSONArray pair = patArr.optJSONArray(i);
                if (pair == null || pair.length() < 2) continue;
                String reg = pair.optString(0, null);
                String rep = pair.optString(1, null);
                if (reg != null && rep != null) {
                    try {
                        list.add(new Rule(Pattern.compile(reg), rep));
                        count++;
                    } catch (Throwable ignored) {}
                }
            }
            if (!list.isEmpty() || isOverride) {
                patterns = list;
            }
        }
        return count;
    }

    public void enableDump(File outFile) {
        this.dumpFile = outFile;
    }

    public String translate(CharSequence input, String src) {
        if (!moduleEnabled || input == null) return null;
        String s = input.toString();
        if (s.isEmpty()) return null;

        // 0. 用户自定义词条（最高优先级，支持覆盖或原样保留）
        String customHit = customExact.get(s);
        if (customHit != null) return customHit;

        // 1. 整句精确匹配
        String hit = exact.get(s);
        if (hit != null) return hit;

        // 2. 正则模板匹配
        List<Rule> rules = this.patterns;
        for (int i = 0; i < rules.size(); i++) {
            Rule r = rules.get(i);
            Matcher m = r.pattern.matcher(s);
            if (m.matches()) {
                try {
                    return m.replaceFirst(r.replacement);
                } catch (Throwable ignored) {}
            }
        }

        // 3. 多引擎实时机翻（仅对 View / Layout 渲染层触发，保护 Resources 内部数据）
        if (autoTranslateEnabled && (SRC_LAYOUT.equals(src) || SRC_VIEW.equals(src))) {
            String auto = autoTranslator.translateOrEnqueue(s);
            if (auto != null) return auto;
        }

        // 4. 可选未译文本收集
        if (dumpFile != null && hasAsciiLetter(s) && s.length() <= 300) {
            String key = src + "\t" + s.replace('\n', ' ');
            if (dumped.add(key)) {
                appendDump(key);
            }
        }
        return null;
    }

    private synchronized void appendDump(String line) {
        File f = this.dumpFile;
        if (f == null) return;
        try (FileOutputStream fos = new FileOutputStream(f, true)) {
            fos.write((line + "\n").getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    private static boolean hasAsciiLetter(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) return true;
        }
        return false;
    }

    private static boolean placeholdersMatch(String src, String dst) {
        List<String> a = extractPlaceholders(src);
        List<String> b = extractPlaceholders(dst);
        if (a.size() != b.size()) return false;
        Collections.sort(a);
        Collections.sort(b);
        return a.equals(b);
    }

    private static List<String> extractPlaceholders(String s) {
        List<String> list = new ArrayList<>();
        Matcher m = PLACEHOLDER_RE.matcher(s);
        while (m.find()) {
            list.add(m.group());
        }
        return list;
    }

    private static byte[] readAllBytes(InputStream is) throws Exception {
        byte[] buf = new byte[16384];
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        return baos.toByteArray();
    }
}
