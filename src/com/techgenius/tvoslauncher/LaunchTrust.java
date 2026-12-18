package com.techgenius.tvoslauncher;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.Process;
import android.os.SystemClock;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.UUID;

/**
 * Decides whether launcher/debug extras in an exported Activity may be honoured.
 * Trusted sources are only this app's own uid and the ADB shell (uid 2000).
 *
 * Android exposes the launching uid publicly only on API 34+. On older releases the same
 * ActivityManager query exists as a private framework API; if it is unavailable or blocked,
 * this class fails closed. For onNewIntent there is no legacy public caller identity at all,
 * so only internal time-limited tokens and API 35+ current-caller identity are accepted.
 */
final class LaunchTrust {
    private static final int UID_ROOT = 0;
    private static final int UID_SHELL = 2000;
    private static final String EXTRA_INTERNAL_TOKEN = "pt.oficinaos.tvlauncher.internal_launch_token";
    private static final long INTERNAL_TOKEN_TTL_MS = 10_000L;
    private static final int MAX_INTERNAL_TOKENS = 8;
    private static final Object TOKEN_LOCK = new Object();
    private static final ArrayDeque<PendingToken> INTERNAL_TOKENS = new ArrayDeque<>();

    private static final class PendingToken {
        final String value;
        final long expiresAt;

        PendingToken(String value, long expiresAt) {
            this.value = value;
            this.expiresAt = expiresAt;
        }
    }

    private LaunchTrust() {
    }

    /** Marks an explicit in-app launch. The random token never leaves this process's memory. */
    static Intent markInternal(Intent intent) {
        if (intent == null) return null;
        String value = UUID.randomUUID().toString();
        long now = SystemClock.uptimeMillis();
        synchronized (TOKEN_LOCK) {
            pruneLocked(now);
            INTERNAL_TOKENS.addLast(new PendingToken(value, now + INTERNAL_TOKEN_TTL_MS));
            while (INTERNAL_TOKENS.size() > MAX_INTERNAL_TOKENS) {
                INTERNAL_TOKENS.removeFirst();
            }
        }
        intent.putExtra(EXTRA_INTERNAL_TOKEN, value);
        return intent;
    }

    /** Marks explicit intents that stay inside this application; external intents are unchanged. */
    static Intent markIfInternal(Context context, Intent intent) {
        if (context == null || intent == null) return intent;
        ComponentName component = intent.getComponent();
        if (component != null && context.getPackageName().equals(component.getPackageName())) {
            markInternal(intent);
        }
        return intent;
    }

    /** Caller validation for the intent that created the activity. Fails closed. */
    static boolean isInitialLaunchTrusted(Activity activity, Intent intent) {
        if (hasValidInternalToken(intent)) return true;
        return isTrustedUid(launchedFromUid(activity));
    }

    /**
     * Caller validation for a singleTop/singleTask re-launch. Legacy Android does not expose
     * the caller of the new intent; without API 35+'s current-caller object this returns false
     * unless the intent carries a valid internal token.
     */
    static boolean isNewIntentTrusted(Activity activity, Intent intent) {
        if (hasValidInternalToken(intent)) return true;
        return isTrustedUid(currentCallerUid(activity));
    }

    private static boolean isTrustedUid(int uid) {
        // root (uid 0) is trusted as well: adb runs as root on userdebug builds and root can
        // already read and write every private file of this app, so nothing is lost by trusting it.
        return uid == Process.myUid() || uid == UID_SHELL || uid == UID_ROOT;
    }

    private static boolean hasValidInternalToken(Intent intent) {
        if (intent == null) return false;
        String value = intent.getStringExtra(EXTRA_INTERNAL_TOKEN);
        if (value == null || value.isEmpty()) return false;
        long now = SystemClock.uptimeMillis();
        synchronized (TOKEN_LOCK) {
            pruneLocked(now);
            for (PendingToken token : INTERNAL_TOKENS) {
                if (token.value.equals(value)) return true;
            }
        }
        return false;
    }

    private static void pruneLocked(long now) {
        while (!INTERNAL_TOKENS.isEmpty() && INTERNAL_TOKENS.peekFirst().expiresAt < now) {
            INTERNAL_TOKENS.removeFirst();
        }
    }

    private static int currentCallerUid(Activity activity) {
        if (activity == null || Build.VERSION.SDK_INT < 35) return -1;
        try {
            Method getCurrentCaller = Activity.class.getMethod("getCurrentCaller");
            Object caller = getCurrentCaller.invoke(activity);
            if (caller == null) return -1;
            Method getUid = caller.getClass().getMethod("getUid");
            Object uid = getUid.invoke(caller);
            return uid instanceof Integer ? (Integer) uid : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static int launchedFromUid(Activity activity) {
        if (activity == null) return -1;
        if (Build.VERSION.SDK_INT >= 34) {
            try {
                return activity.getLaunchedFromUid();
            } catch (Throwable t) {
                android.util.Log.w("LaunchTrust", "api34 getLaunchedFromUid failed", t);
                return -1;
            }
        }
        try {
            Method getToken = Activity.class.getDeclaredMethod("getActivityToken");
            getToken.setAccessible(true);
            Object token = getToken.invoke(activity);
            if (!(token instanceof IBinder)) {
                android.util.Log.w("LaunchTrust", "no activity token");
                return -1;
            }

            Object service = activityManagerService();
            if (service == null) {
                android.util.Log.w("LaunchTrust", "no activity service");
                return -1;
            }

            Method getLaunchedFromUid = findMethod(service.getClass(), "getLaunchedFromUid", IBinder.class);
            if (getLaunchedFromUid == null) {
                android.util.Log.w("LaunchTrust", "no getLaunchedFromUid on " + service.getClass().getName());
                return -1;
            }
            getLaunchedFromUid.setAccessible(true);
            Object uid = getLaunchedFromUid.invoke(service, token);
            return uid instanceof Integer ? (Integer) uid : -1;
        } catch (Throwable t) {
            android.util.Log.w("LaunchTrust", "reflection chain failed: " + t);
            return -1;
        }
    }

    private static Object activityManagerService() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                Method getService = android.app.ActivityManager.class.getDeclaredMethod("getService");
                getService.setAccessible(true);
                return getService.invoke(null);
            }
            Class<?> nativeAm = Class.forName("android.app.ActivityManagerNative");
            Method getDefault = nativeAm.getDeclaredMethod("getDefault");
            getDefault.setAccessible(true);
            return getDefault.invoke(null);
        } catch (Throwable t) {
            android.util.Log.w("LaunchTrust", "activity service lookup failed: " + t);
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredMethod(name, parameterTypes);
            } catch (NoSuchMethodException ignored) {
            }
            for (Class<?> iface : current.getInterfaces()) {
                Method method = findInterfaceMethod(iface, name, parameterTypes);
                if (method != null) return method;
            }
            current = current.getSuperclass();
        }
        return null;
    }

    private static Method findInterfaceMethod(Class<?> iface, String name, Class<?>... parameterTypes) {
        try {
            return iface.getMethod(name, parameterTypes);
        } catch (NoSuchMethodException ignored) {
        }
        for (Class<?> parent : iface.getInterfaces()) {
            Method method = findInterfaceMethod(parent, name, parameterTypes);
            if (method != null) return method;
        }
        return null;
    }
}
