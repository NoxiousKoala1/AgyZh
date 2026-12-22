package com.agy.zh;

import de.robv.android.xposed.XposedBridge;

public final class Log {
    private static final String PREFIX = "[AgyZh] ";

    public static void i(String msg) {
        XposedBridge.log(PREFIX + msg);
    }

    public static void w(String msg) {
        XposedBridge.log(PREFIX + "WARN " + msg);
    }

    public static void e(String msg, Throwable t) {
        XposedBridge.log(PREFIX + "ERROR " + msg + (t != null ? (": " + t) : ""));
    }
}
