package com.techgenius.tvoslauncher;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Process;
import android.util.Log;

final class CrashGuard {
    private static final String PREFS = "crash_guard";
    private static final String KEY_COUNT = "crash_count";
    private static final String KEY_MINIMAL = "minimal_mode";
    private static final String KEY_MINIMAL_VERSION = "minimal_version";
    private static final String KEY_WINDOW_START = "window_start";
    private static final int CRASH_LIMIT = 3;
    private static final long WINDOW_MS = 10 * 60_000L;

    private CrashGuard() {
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static void install(Context context) {
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            noteCrash(app);
            if (previous != null) {
                previous.uncaughtException(thread, error);
            } else {
                Log.e("CrashGuard", "unrecoverable launcher crash", error);
                Process.killProcess(Process.myPid());
                System.exit(10);
            }
        });
    }

    private static void noteCrash(Context app) {
        try {
            SharedPreferences p = prefs(app);
            long now = System.currentTimeMillis();
            long windowStart = p.getLong(KEY_WINDOW_START, 0L);
            int count = windowStart > 0L && now - windowStart <= WINDOW_MS
                    ? p.getInt(KEY_COUNT, 0) + 1 : 1;
            SharedPreferences.Editor ed = p.edit().putInt(KEY_COUNT, count);
            if (count == 1) ed.putLong(KEY_WINDOW_START, now);
            if (count >= CRASH_LIMIT) {
                ed.putBoolean(KEY_MINIMAL, true);
                ed.putInt(KEY_MINIMAL_VERSION, versionCode(app));
            }
            ed.commit();
        } catch (Throwable ignored) {
        }
    }

    static boolean isMinimalMode(Context context) {
        if (context == null) return false;
        try {
            SharedPreferences p = prefs(context);
            if (!p.getBoolean(KEY_MINIMAL, false)) return false;
            int stored = p.getInt(KEY_MINIMAL_VERSION, 0);
            int current = versionCode(context);
            if (stored == current) return true;
            clearMinimalMode(context);
        } catch (Throwable ignored) {
        }
        return false;
    }

    static void clearMinimalMode(Context context) {
        if (context == null) return;
        try {
            prefs(context).edit()
                    .putInt(KEY_COUNT, 0)
                    .putBoolean(KEY_MINIMAL, false)
                    .remove(KEY_MINIMAL_VERSION)
                    .remove(KEY_WINDOW_START)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static int versionCode(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (android.os.Build.VERSION.SDK_INT >= 28) return (int) pi.getLongVersionCode();
            return pi.versionCode;
        } catch (Throwable ignored) {
            return 0;
        }
    }
}
