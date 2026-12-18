package com.techgenius.tvoslauncher;

import android.app.Application;

public final class LauncherApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        CrashGuard.install(this);
    }
}
