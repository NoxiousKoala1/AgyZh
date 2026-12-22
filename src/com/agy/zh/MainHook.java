package com.agy.zh;

import android.app.Activity;
import android.app.Application;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.BoringLayout;
import android.text.Editable;
import android.text.Selection;
import android.text.Spannable;
import android.text.StaticLayout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MainHook implements IXposedHookZygoteInit, IXposedHookLoadPackage {
    private static final String TARGET_PKG = "com.google.android.apps.antigravity";

    private static volatile String modulePath;
    private static final Translator translator = new Translator();
    private static final AtomicBoolean hooked = new AtomicBoolean(false);
    private static final AtomicBoolean appInited = new AtomicBoolean(false);
    private static final AtomicBoolean refreshPending = new AtomicBoolean(false);
    private static volatile WeakReference<Activity> currentActivityRef = new WeakReference<>(null);
    private static volatile Handler mainHandler;
    private static volatile XSharedPreferences xPrefs;
    private static volatile File cachedExtDir;
    private static final Map<TextView, String> pendingTextViews =
            Collections.synchronizedMap(new WeakHashMap<>());

    @Override
    public void initZygote(StartupParam startupParam) {
        modulePath = startupParam.modulePath;
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        // 1. 模块自检 Hook：让设置页准确显示 "LSPosed 已激活"
        if (Prefs.MODULE_PKG.equals(lpparam.packageName)) {
            try {
                XposedHelpers.findAndHookMethod(
                        "com.agy.zh.SettingsActivity",
                        lpparam.classLoader,
                        "isModuleActive",
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                param.setResult(true);
                            }
                        }
                );
            } catch (Throwable ignored) {}
            return;
        }

        // 2. 目标应用 Hook
        if (!TARGET_PKG.equals(lpparam.packageName)) return;
        if (!hooked.compareAndSet(false, true)) return;

        Log.i("注入 v" + Prefs.VERSION_NAME + " -> " + lpparam.packageName);
        int builtIn = translator.loadFromApk(modulePath);
        Log.i("内置词典已加载：" + builtIn + " 条");

        initXPrefs();

        translator.autoTranslator.setListener((srcText, translatedText) -> {
            updateMatchingTextViews(srcText, translatedText);
            scheduleUiRefresh();
        });

        hookApplication();
        hookResources();
        hookTextView();
        hookLayouts();
    }

    private static void initXPrefs() {
        try {
            XSharedPreferences p = new XSharedPreferences(Prefs.MODULE_PKG, Prefs.PREFS_NAME);
            try { p.makeWorldReadable(); } catch (Throwable ignored) {}
            p.reload();
            xPrefs = p;
            if (!p.getAll().isEmpty()) {
                Prefs.Config cfg = Prefs.fromSharedPreferences(p);
                translator.applyUserConfig(cfg, cachedExtDir);
                Log.i("设置页配置已加载：enabled=" + cfg.moduleEnabled
                        + " engine=" + cfg.engine
                        + " layoutHook=" + cfg.layoutHook
                        + " autoTranslate=" + cfg.autoTranslate
                        + " customDict=" + translator.getCustomCount());
            }
        } catch (Throwable t) {
            Log.w("读取 XSharedPreferences 失败（将使用默认配置）：" + t.getMessage());
        }
    }

    private static void reloadXPrefsIfChanged() {
        XSharedPreferences p = xPrefs;
        if (p == null) return;
        try {
            if (p.hasFileChanged()) {
                p.reload();
                Prefs.Config cfg = Prefs.fromSharedPreferences(p);
                translator.applyUserConfig(cfg, cachedExtDir);
                Log.i("已热更新设置：enabled=" + cfg.moduleEnabled
                        + " engine=" + cfg.engine
                        + " autoTranslate=" + cfg.autoTranslate
                        + " customDict=" + translator.getCustomCount());
            }
        } catch (Throwable ignored) {}
    }

    private static Handler getMainHandler() {
        Handler h = mainHandler;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper == null) return null;
            h = new Handler(looper);
            mainHandler = h;
        }
        return h;
    }

    private static void updateMatchingTextViews(String srcText, String translatedText) {
        Handler h = getMainHandler();
        if (h == null) return;
        List<TextView> matched = new ArrayList<>();
        synchronized (pendingTextViews) {
            for (Map.Entry<TextView, String> e : pendingTextViews.entrySet()) {
                if (srcText.equals(e.getValue())) {
                    matched.add(e.getKey());
                }
            }
        }
        if (matched.isEmpty()) return;
        h.post(() -> {
            for (TextView tv : matched) {
                try {
                    CharSequence cur = tv.getText();
                    if (cur != null && srcText.equals(cur.toString().trim())) {
                        pendingTextViews.remove(tv);
                        tv.setText(translatedText);
                    }
                } catch (Throwable ignored) {}
            }
        });
    }

    private static void scheduleUiRefresh() {
        Handler h = getMainHandler();
        if (h == null) return;
        if (!refreshPending.compareAndSet(false, true)) return;
        h.postDelayed(() -> {
            refreshPending.set(false);
            try {
                Activity act = currentActivityRef.get();
                if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                    View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                    if (decor != null) {
                        decor.requestLayout();
                        invalidateTree(decor);
                    }
                }
            } catch (Throwable ignored) {}
        }, 280);
    }

    private static void invalidateTree(View v) {
        v.invalidate();
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                invalidateTree(vg.getChildAt(i));
            }
        }
    }

    private void hookApplication() {
        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Application app = (Application) param.thisObject;
                    onAppReady(app);
                }
            });
            Log.i("hook 成功：Application");
        } catch (Throwable t) {
            Log.e("hook Application 失败", t);
        }
    }

    private static void onAppReady(Application app) {
        if (!appInited.compareAndSet(false, true)) return;
        try {
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle b) { currentActivityRef = new WeakReference<>(a); }
                @Override public void onActivityStarted(Activity a) { currentActivityRef = new WeakReference<>(a); }
                @Override public void onActivityResumed(Activity a) {
                    currentActivityRef = new WeakReference<>(a);
                    reloadXPrefsIfChanged();
                }
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            });

            File extDir = app.getExternalFilesDir(null);
            cachedExtDir = extDir;
            if (extDir != null) {
                if (!extDir.exists()) extDir.mkdirs();
                File extDict = new File(extDir, "zh_CN.json");
                if (extDict.isFile()) {
                    int loaded = translator.loadFromFile(extDict);
                    Log.i("外部词典已加载：" + loaded + " 条（" + extDict.getAbsolutePath() + "）");
                }
                // 重新叠加一次 XSharedPreferences（确保设置页配置优先级高于外部 zh_CN.json）
                if (xPrefs != null) {
                    try { xPrefs.reload(); } catch (Throwable ignored) {}
                    if (!xPrefs.getAll().isEmpty()) {
                        translator.applyUserConfig(Prefs.fromSharedPreferences(xPrefs), extDir);
                    } else {
                        File dumpFlag = new File(extDir, "agy_zh_dump");
                        if (dumpFlag.exists()) {
                            File out = new File(extDir, "untranslated.txt");
                            translator.enableDump(out);
                            Log.i("已开启未翻译文本收集：" + out.getAbsolutePath());
                        }
                    }
                } else {
                    File dumpFlag = new File(extDir, "agy_zh_dump");
                    if (dumpFlag.exists()) {
                        File out = new File(extDir, "untranslated.txt");
                        translator.enableDump(out);
                        Log.i("已开启未翻译文本收集：" + out.getAbsolutePath());
                    }
                }
                translator.autoTranslator.initCacheFile(extDir);
                Log.i("外部目录：" + extDir.getAbsolutePath()
                        + "  layoutHook=" + translator.layoutHookEnabled
                        + "  autoTranslate=" + translator.autoTranslateEnabled);
            }
        } catch (Throwable t) {
            Log.e("初始化外部目录失败", t);
        }
    }

    private void hookResources() {
        try {
            XC_MethodHook strHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!translator.moduleEnabled) return;
                    Object res = param.getResult();
                    if (res instanceof CharSequence) {
                        CharSequence src = (CharSequence) res;
                        String zh = translator.translate(src, Translator.SRC_RES);
                        if (zh != null && !zh.equals(src.toString())) {
                            param.setResult(zh);
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(Resources.class, "getString", strHook);
            XposedBridge.hookAllMethods(Resources.class, "getText", strHook);
            XposedBridge.hookAllMethods(Resources.class, "getQuantityText", strHook);

            XC_MethodHook arrHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!translator.moduleEnabled) return;
                    Object res = param.getResult();
                    if (res instanceof String[]) {
                        String[] arr = (String[]) res;
                        for (int i = 0; i < arr.length; i++) {
                            String zh = translator.translate(arr[i], Translator.SRC_RES);
                            if (zh != null && !zh.equals(arr[i])) arr[i] = zh;
                        }
                    } else if (res instanceof CharSequence[]) {
                        CharSequence[] arr = (CharSequence[]) res;
                        for (int i = 0; i < arr.length; i++) {
                            String zh = translator.translate(arr[i], Translator.SRC_RES);
                            if (zh != null && !zh.equals(arr[i].toString())) arr[i] = zh;
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(Resources.class, "getStringArray", arrHook);
            XposedBridge.hookAllMethods(Resources.class, "getTextArray", arrHook);
            Log.i("hook 成功：Resources");
        } catch (Throwable t) {
            Log.e("hook Resources 失败", t);
        }
    }

    private void hookTextView() {
        try {
            XposedBridge.hookAllMethods(TextView.class, "setText", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!translator.moduleEnabled || !translator.viewHookEnabled) return;
                    if (param.thisObject instanceof EditText) return;
                    if (param.args.length > 0 && param.args[0] instanceof CharSequence) {
                        CharSequence src = (CharSequence) param.args[0];
                        String zh = translator.translate(src, Translator.SRC_VIEW);
                        if (zh != null) {
                            if (!zh.equals(src.toString())) {
                                param.args[0] = zh;
                            }
                        } else if (translator.autoTranslateEnabled && param.thisObject instanceof TextView) {
                            String trimmed = src.toString().trim();
                            if (translator.autoTranslator.shouldConsider(trimmed)) {
                                pendingTextViews.put((TextView) param.thisObject, trimmed);
                            }
                        }
                    }
                }
            });
            Log.i("hook 成功：TextView");
        } catch (Throwable t) {
            Log.e("hook TextView 失败", t);
        }
    }

    /**
     * 精准识别可编辑输入框文本，防止开启 layoutHook 后用户输入英文时光标错位或被强行改写。
     */
    private static boolean isEditableInput(CharSequence src) {
        if (src instanceof Editable) return true;
        if (src instanceof Spannable) {
            if (Selection.getSelectionStart(src) >= 0 || Selection.getSelectionEnd(src) >= 0) {
                return true;
            }
        }
        return false;
    }

    private void hookLayouts() {
        try {
            XposedBridge.hookAllMethods(StaticLayout.Builder.class, "obtain", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!translator.moduleEnabled || !translator.layoutHookEnabled) return;
                    if (param.args.length >= 3 && param.args[0] instanceof CharSequence
                            && param.args[1] instanceof Integer && param.args[2] instanceof Integer) {
                        CharSequence src = (CharSequence) param.args[0];
                        if (isEditableInput(src)) return;
                        int start = (Integer) param.args[1];
                        int end = (Integer) param.args[2];
                        if (start == 0 && end == src.length() && end > 0) {
                            String zh = translator.translate(src, Translator.SRC_LAYOUT);
                            if (zh != null && !zh.equals(src.toString())) {
                                param.args[0] = zh;
                                param.args[2] = zh.length();
                            }
                        }
                    }
                }
            });

            XC_MethodHook boringHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!translator.moduleEnabled || !translator.layoutHookEnabled) return;
                    if (param.args.length > 0 && param.args[0] instanceof CharSequence) {
                        CharSequence src = (CharSequence) param.args[0];
                        if (src.length() == 0 || isEditableInput(src)) return;
                        String zh = translator.translate(src, Translator.SRC_LAYOUT);
                        if (zh != null && !zh.equals(src.toString())) {
                            param.args[0] = zh;
                        }
                    }
                }
            };
            XposedBridge.hookAllMethods(BoringLayout.class, "make", boringHook);
            XposedBridge.hookAllConstructors(BoringLayout.class, boringHook);
            Log.i("hook 成功：Layout");
        } catch (Throwable t) {
            Log.e("hook Layout 失败", t);
        }
    }
}
