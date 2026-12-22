package com.agy.zh;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.BoringLayout;
import android.text.Layout;
import android.text.StaticLayout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.IXposedHookZygoteInit;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

public final class MainHook implements IXposedHookZygoteInit, IXposedHookLoadPackage {
    private static final String TARGET_PKG = "com.google.android.apps.antigravity";

    private static volatile String modulePath;
    private static final Translator translator = new Translator();
    private static final AtomicBoolean hooked = new AtomicBoolean(false);
    private static final AtomicBoolean refreshPending = new AtomicBoolean(false);
    private static volatile WeakReference<Activity> currentActivityRef = new WeakReference<>(null);
    private static volatile Handler mainHandler;

    @Override
    public void initZygote(StartupParam startupParam) {
        modulePath = startupParam.modulePath;
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!TARGET_PKG.equals(lpparam.packageName)) return;
        if (!hooked.compareAndSet(false, true)) return;

        Log.i("注入 v1.1.1 -> " + lpparam.packageName);
        int builtIn = translator.loadFromApk(modulePath);
        Log.i("内置词典已加载：" + builtIn + " 条");

        translator.autoTranslator.setOnTranslatedCallback(MainHook::scheduleUiRefresh);

        hookApplication();
        hookResources();
        hookTextView();
        hookLayouts();
    }

    private static void scheduleUiRefresh() {
        Handler h = mainHandler;
        if (h == null) {
            Looper looper = Looper.getMainLooper();
            if (looper == null) return;
            h = new Handler(looper);
            mainHandler = h;
        }
        if (!refreshPending.compareAndSet(false, true)) return;
        h.postDelayed(() -> {
            refreshPending.set(false);
            try {
                Activity act = currentActivityRef.get();
                if (act != null && !act.isFinishing() && !act.isDestroyed()) {
                    View decor = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                    if (decor != null) {
                        invalidateTree(decor);
                    }
                }
            } catch (Throwable ignored) {}
        }, 300);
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

    private static final AtomicBoolean appInited = new AtomicBoolean(false);

    private static void onAppReady(Application app) {
        if (!appInited.compareAndSet(false, true)) return;
        try {
            app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle b) { currentActivityRef = new WeakReference<>(a); }
                @Override public void onActivityStarted(Activity a) { currentActivityRef = new WeakReference<>(a); }
                @Override public void onActivityResumed(Activity a) { currentActivityRef = new WeakReference<>(a); }
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            });

            File extDir = app.getExternalFilesDir(null);
            if (extDir != null) {
                if (!extDir.exists()) extDir.mkdirs();
                File extDict = new File(extDir, "zh_CN.json");
                if (extDict.isFile()) {
                    int loaded = translator.loadFromFile(extDict);
                    Log.i("外部词典已加载：" + loaded + " 条（" + extDict.getAbsolutePath() + "）");
                }
                File dumpFlag = new File(extDir, "agy_zh_dump");
                if (dumpFlag.exists()) {
                    File out = new File(extDir, "untranslated.txt");
                    translator.enableDump(out);
                    Log.i("已开启未翻译文本收集：" + out.getAbsolutePath());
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
                    Object res = param.getResult();
                    if (res instanceof String[]) {
                        String[] arr = (String[]) res;
                        for (int i = 0; i < arr.length; i++) {
                            String zh = translator.translate(arr[i], Translator.SRC_RES);
                            if (zh != null) arr[i] = zh;
                        }
                    } else if (res instanceof CharSequence[]) {
                        CharSequence[] arr = (CharSequence[]) res;
                        for (int i = 0; i < arr.length; i++) {
                            String zh = translator.translate(arr[i], Translator.SRC_RES);
                            if (zh != null) arr[i] = zh;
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
                    if (!translator.viewHookEnabled) return;
                    if (param.thisObject instanceof EditText) return;
                    if (param.args.length > 0 && param.args[0] instanceof CharSequence) {
                        CharSequence src = (CharSequence) param.args[0];
                        String zh = translator.translate(src, Translator.SRC_VIEW);
                        if (zh != null && !zh.equals(src.toString())) {
                            param.args[0] = zh;
                        }
                    }
                }
            });
            Log.i("hook 成功：TextView");
        } catch (Throwable t) {
            Log.e("hook TextView 失败", t);
        }
    }

    private void hookLayouts() {
        try {
            // StaticLayout.Builder.obtain(CharSequence source, int start, int end, TextPaint paint, int width)
            XposedBridge.hookAllMethods(StaticLayout.Builder.class, "obtain", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!translator.layoutHookEnabled) return;
                    if (param.args.length >= 3 && param.args[0] instanceof CharSequence
                            && param.args[1] instanceof Integer && param.args[2] instanceof Integer) {
                        CharSequence src = (CharSequence) param.args[0];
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

            // BoringLayout.make / constructors
            XC_MethodHook boringHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!translator.layoutHookEnabled) return;
                    if (param.args.length > 0 && param.args[0] instanceof CharSequence) {
                        CharSequence src = (CharSequence) param.args[0];
                        if (src.length() > 0) {
                            String zh = translator.translate(src, Translator.SRC_LAYOUT);
                            if (zh != null && !zh.equals(src.toString())) {
                                param.args[0] = zh;
                            }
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
