package com.techgenius.tvoslauncher;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/**
 * Permissions, asked for on screen wherever the TV allows it; adb is only the last resort.
 * - Location (Wi-Fi name): the normal runtime prompt.
 * - Notification access (Continue Watching, Do Not Disturb): the system's notification-access
 *   screen (Android 11+ opens tvOS Launcher's own switch directly).
 */
final class Perms {
    static final int REQ_LOCATION = 41;

    private Perms() {
    }

    static ComponentName listener(Activity a) {
        return new ComponentName(a, MediaWatchService.class);
    }

    static boolean hasLocation(Activity a) {
        try {
            return a != null && a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    static Intent accessibilityScreen(Activity a) {
        if (a == null) return null;
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            ComponentName cn = i.resolveActivity(a.getPackageManager());
            if (cn == null || cn.getClassName() == null || cn.getClassName().contains("Stub")) {
                return null;
            }
            return i;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Checks whether Notification / MediaSession listener can be enabled on this TV.
     * Even on low-RAM Android TVs (where ro.config.low_ram=true), MediaSessionManager.getActiveSessions()
     * works when enabled_notification_listeners is set via WRITE_SECURE_SETTINGS or ADB.
     */
    static boolean listenerSupported(Activity a) {
        return a != null;
    }

    static boolean hasListener(Activity a) {
        try {
            return MediaWatchService.granted(a);
        } catch (Throwable t) {
            return false;
        }
    }

    static void requestLocation(Activity a) {
        if (!hasLocation(a)) a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, REQ_LOCATION);
    }

    static void requestListener(Activity a) {
        if (hasListener(a)) {
            MediaWatchService.ensureSessionTracking(a);
            return;
        }
        if (LocalAdb.hasWriteSecureSettings(a) && LocalAdb.repairPermissionsViaSecureSettings(a) && hasListener(a)) {
            MediaWatchService.ensureSessionTracking(a);
            return;
        }
        if (Build.VERSION.SDK_INT >= 30) {
            Intent detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener(a).flattenToString());
            if (tryStart(a, detail)) return;
        }
        if (tryStart(a, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) return;
        if (tryStart(a, new Intent("android.settings.NOTIFICATION_POLICY_ACCESS_SETTINGS"))) return;
        lastResort(a, I18n.resourceString(a, R.string.text_continue_watching_do_not_disturb),
                "adb shell cmd notification allow_listener " + a.getPackageName() + "/" + MediaWatchService.class.getName());
    }

    /** Starts a system screen if the TV really has it (many TVs map settings actions to empty stubs). */
    private static boolean tryStart(Activity a, Intent i) {
        if (a == null || i == null) return false;
        try {
            ComponentName cn = i.resolveActivity(a.getPackageManager());
            if (cn == null || cn.getClassName() == null || cn.getClassName().contains("Stub")) return false;
            a.startActivity(i);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    // ---------------------------------------------------------------- default home screen

    private static final String[] STOCK_TV_HOME_PACKAGES = {
        "com.google.android.tvlauncher",
        "com.google.android.apps.tv.launcherx",
        "com.google.android.leanbacklauncher",
        "org.droidtv.ui.home",
        "org.droidtv.home",
        "com.tpvision.home",
        "com.tcl.cyberui",
        "com.tcl.tv.launcher",
        "com.tcl.launcher",
        "com.falcon.launcher",
        "com.ffalcon.launcher",
        "com.hisense.tv.launcher",
        "com.mi.tv.launcher",
        "com.mitv.tvhome",
        "com.sony.dtv.homemenu",
        "com.skyworth.tvos.launcher",
        "com.coocaa.tv.launcher",
        "com.haier.tv.launcher",
        "com.homwee.launcher",
        "com.zeasn.whaleos.launcher",
        "com.sdmc.launcher",
        "com.droidlogic.mboxlauncher",
        "com.amazon.tv.launcher",
        "com.amazon.firehomestarter"
    };

    static String[] getStockTvHomePackages() {
        return STOCK_TV_HOME_PACKAGES;
    }

    private static volatile java.util.Set<String> cachedHomePackages;
    private static volatile long cachedHomePackagesTimeMs = 0L;

    public static boolean isAnySystemLauncherPackage(android.content.Context c, String pkg) {
        if (c == null || pkg == null || pkg.isEmpty()) return false;
        if (pkg.equals(c.getPackageName()) || pkg.contains("settings")) return false;
        for (String stock : STOCK_TV_HOME_PACKAGES) {
            if (stock.equals(pkg)) return true;
        }
        long now = android.os.SystemClock.uptimeMillis();
        java.util.Set<String> set = cachedHomePackages;
        if (set == null || (now - cachedHomePackagesTimeMs) > 60_000L) {
            java.util.Set<String> fresh = new java.util.HashSet<>();
            try {
                PackageManager pm = c.getPackageManager();
                Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
                java.util.List<android.content.pm.ResolveInfo> list = pm.queryIntentActivities(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
                if (list != null) {
                    for (android.content.pm.ResolveInfo ri : list) {
                        if (ri != null && ri.activityInfo != null && ri.activityInfo.packageName != null) {
                            String p = ri.activityInfo.packageName;
                            if (!p.equals(c.getPackageName()) && !p.contains("settings")) {
                                fresh.add(p);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            cachedHomePackages = fresh;
            cachedHomePackagesTimeMs = now;
            set = fresh;
        }
        return set.contains(pkg);
    }

    /**
     * Returns true when Android has no active user Home (or resolves to FallbackHome / ResolverActivity),
     * such as on Xiaomi MIUI TV after disabling com.mitv.tvhome.
     */
    public static boolean isFallbackHomeActive(android.content.Context c) {
        if (c == null) return false;
        try {
            PackageManager pm = c.getPackageManager();
            Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = pm.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri == null || ri.activityInfo == null) return true;
            String pkg = ri.activityInfo.packageName;
            String cls = ri.activityInfo.name != null ? ri.activityInfo.name.toLowerCase(java.util.Locale.US) : "";
            return "android".equals(pkg)
                    || cls.contains("fallbackhome")
                    || cls.contains("resolveractivity");
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean hasEnabledStockLauncher(android.content.Context c) {
        if (c == null) return false;
        PackageManager pm = c.getPackageManager();
        for (String pkg : STOCK_TV_HOME_PACKAGES) {
            try {
                android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                if (ai != null && ai.enabled) {
                    int state = pm.getApplicationEnabledSetting(pkg);
                    if (state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            && state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static boolean isOemLockedHomeTv(android.content.Context c) {
        String brand = (Build.BRAND != null ? Build.BRAND : "").toLowerCase(java.util.Locale.US);
        String manuf = (Build.MANUFACTURER != null ? Build.MANUFACTURER : "").toLowerCase(java.util.Locale.US);
        String model = (Build.MODEL != null ? Build.MODEL : "").toLowerCase(java.util.Locale.US);
        if (brand.contains("philips") || manuf.contains("philips")
                || brand.contains("tpvision") || manuf.contains("tpvision")
                || brand.contains("tpv") || manuf.contains("tpv")
                || brand.contains("tcl") || manuf.contains("tcl") || model.contains("tcl")) {
            return true;
        }
        if (c != null) {
            PackageManager pm = c.getPackageManager();
            String[] oemPkgs = {
                "org.droidtv.ui.home", "org.droidtv.home", "org.droidtv.settings",
                "com.tpvision.home", "com.tcl.cyberui", "com.tcl.tv.launcher"
            };
            for (String p : oemPkgs) {
                try {
                    if (pm.getApplicationInfo(p, 0) != null) return true;
                } catch (Throwable ignored) { }
            }
        }
        return false;
    }

    static boolean isDefaultHome(Activity a) {
        return isDefaultHome((android.content.Context) a);
    }

    static boolean isDefaultHome(android.content.Context c) {
        if (c == null) return false;
        try {
            // If Home Button Fix is enabled in Button Mapper and Accessibility is active, Home opens tvOS Launcher.
            if (ButtonMapper.isHomeFixEnabled(c) && ButtonMapper.isServiceEnabled(c)) {
                return true;
            }
            PackageManager pm = c.getPackageManager();
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            boolean resolvedToUs = ri != null && ri.activityInfo != null
                    && c.getPackageName().equals(ri.activityInfo.packageName);
            if (!resolvedToUs) {
                return false;
            }
            // On Android 10+ (API 29+), also verify RoleManager.ROLE_HOME
            if (Build.VERSION.SDK_INT >= 29) {
                android.app.role.RoleManager rm = c.getSystemService(android.app.role.RoleManager.class);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)) {
                    if (!rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)) {
                        return false;
                    }
                }
            }
            // On TCL and Philips Android 11/12 TVs, the firmware intercepts HOME and launches the stock
            // Android TV / Google TV / OEM launcher as long as that stock launcher package remains enabled.
            if (Build.VERSION.SDK_INT >= 30 && isOemLockedHomeTv(c) && hasEnabledStockLauncher(c)) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Become the home screen: offers reliable methods for all Android TVs including TCL & Philips
     * Android 11/12 TVs where standard RoleManager / Home Settings UI is stripped or ignored.
     */
    static void requestDefaultHome(Activity a) {
        if (a == null) return;
        // If inside SettingsActivity or SetupActivity, open the native Default Home setup sub-menu
        if (a instanceof SettingsActivity) {
            ((SettingsActivity) a).openDefaultHomeSubMenu();
            return;
        }
        if (a instanceof SetupActivity) {
            ((SetupActivity) a).openDefaultHomeSubMenu();
            return;
        }

        String[] items = {
            I18n.resourceString(a, R.string.text_set_default_via_local_adb_recommended),
            I18n.resourceString(a, R.string.text_disable_stock_tv_launchers_tcl_philips_g),
            I18n.resourceString(a, R.string.text_enable_home_button_fix_accessibility_rem),
            I18n.resourceString(a, R.string.text_open_android_default_home_settings)
        };

        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(I18n.resourceString(a, R.string.text_set_default_home_launcher))
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            LocalAdb.setDefaultLauncherViaAdb(a, (ok, msg) -> a.runOnUiThread(() -> {
                                if (a.isFinishing()) return;
                                if (ok) {
                                    android.widget.Toast.makeText(a,
                                            I18n.resourceString(a, R.string.text_default_home_launcher_set_via_adb),
                                            android.widget.Toast.LENGTH_SHORT).show();
                                    if (hasEnabledStockLauncher(a)) {
                                        CleanYourTv.showDisableSystemLaunchersDialog(a, null);
                                    }
                                } else {
                                    lastResort(a, I18n.resourceString(a, R.string.text_home_screen),
                                            "adb shell cmd role add-role-holder --user 0 android.app.role.HOME " + a.getPackageName() + "\n"
                                            + "adb shell cmd package set-home-activity " + a.getPackageName() + "/" + MainActivity.class.getName() + "\n"
                                            + "adb shell pm disable-user --user 0 com.google.android.tvlauncher");
                                }
                            }));
                            break;
                        case 1:
                            CleanYourTv.showDisableSystemLaunchersDialog(a, null);
                            break;
                        case 2:
                            ButtonMapper.setHomeFixEnabled(a, true);
                            if (!ButtonMapper.isServiceEnabled(a)) {
                                if (LocalAdb.hasWriteSecureSettings(a) && LocalAdb.repairPermissionsViaSecureSettings(a)) {
                                    android.widget.Toast.makeText(a,
                                            I18n.resourceString(a, R.string.text_home_button_fix_accessibility_enabled),
                                            android.widget.Toast.LENGTH_SHORT).show();
                                    return;
                                }
                                Intent acc = accessibilityScreen(a);
                                if (acc != null && tryStart(a, acc)) {
                                    return;
                                }
                                LocalAdb.grantAllPermissions(a, null);
                            }
                            android.widget.Toast.makeText(a,
                                    I18n.resourceString(a, R.string.text_home_button_fix_enabled_d7a9be),
                                    android.widget.Toast.LENGTH_SHORT).show();
                            break;
                        case 3:
                            openSystemHomeSettingsUi(a);
                            break;
                    }
                })
                .setNegativeButton(I18n.resourceString(a, R.string.text_cancel), null)
                .show();
    }

    static void openSystemHomeSettingsUi(Activity a) {
        if (a == null) return;
        if (tryStart(a, new Intent(Settings.ACTION_HOME_SETTINGS))) return;
        if (Build.VERSION.SDK_INT >= 24 && tryStart(a, new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))) return;
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                android.app.role.RoleManager rm = a.getSystemService(android.app.role.RoleManager.class);
                if (rm != null && rm.isRoleAvailable(android.app.role.RoleManager.ROLE_HOME)
                        && !rm.isRoleHeld(android.app.role.RoleManager.ROLE_HOME)) {
                    Intent roleIntent = rm.createRequestRoleIntent(android.app.role.RoleManager.ROLE_HOME);
                    if (roleIntent != null) {
                        a.startActivityForResult(roleIntent, 42);
                        return;
                    }
                }
            } catch (Throwable ignored) { }
        }
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        if (tryStart(a, Intent.createChooser(home, I18n.resourceString(a, R.string.text_select_home_app)))) return;
        tryStart(a, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.getPackageName())));
    }

    /** Only when the TV has no screen for it: explain plainly, with the command for whoever installs the TV. */
    private static void lastResort(Activity a, String what, String cmd) {
        new AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle(what)
                .setMessage(I18n.resourceString(a, R.string.text_this_tv_s_settings_have_no_switch_for_th) + cmd)
                .setPositiveButton(I18n.resourceString(a, R.string.text_ok), null)
                .setNeutralButton(I18n.resourceString(a, R.string.text_app_info_3cd62b), (d, w) -> tryStart(a, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.getPackageName()))))
                .show();
    }
}
