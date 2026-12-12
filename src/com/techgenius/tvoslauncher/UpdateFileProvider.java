package com.techgenius.tvoslauncher;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Minimal, zero-dependency, read-only ContentProvider that exposes only downloaded
 * tvOS-Launcher-*.apk update files to Android's system PackageInstaller via content:// URIs.
 */
public final class UpdateFileProvider extends ContentProvider {
    public static final String AUTHORITY = "com.techgenius.tvoslauncher.updateprovider";
    public static final String APK_MIME = "application/vnd.android.package-archive";

    public static Uri getUriForApk(File apkFile) {
        return new Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(apkFile.getName())
                .build();
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return resolveSafeApk(uri) != null ? APK_MIME : null;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File file = resolveSafeApk(uri);
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, file != null ? 1 : 0);
        if (file == null) {
            return cursor;
        }
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            String col = cols[i];
            if (OpenableColumns.DISPLAY_NAME.equals(col)) {
                row[i] = file.getName();
            } else if (OpenableColumns.SIZE.equals(col)) {
                row[i] = file.length();
            } else if ("mime_type".equals(col)) {
                row[i] = APK_MIME;
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (mode == null || !"r".equals(mode)) {
            throw new SecurityException("UpdateFileProvider is read-only");
        }
        File file = resolveSafeApk(uri);
        if (file == null || !file.isFile()) {
            throw new FileNotFoundException("Update APK not found for " + uri);
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    private File resolveSafeApk(Uri uri) {
        if (uri == null || !AUTHORITY.equals(uri.getAuthority())) {
            return null;
        }
        List<String> segs = uri.getPathSegments();
        if (segs == null || segs.size() != 1) {
            return null;
        }
        String name = segs.get(0);
        if (name == null || name.isEmpty() || name.contains("..") || name.contains("/") || name.contains("\\")) {
            return null;
        }
        if (!name.matches("tvOS-Launcher-[A-Za-z0-9._-]+\\.apk")) {
            return null;
        }
        Context ctx = getContext();
        if (ctx == null) {
            return null;
        }
        List<File> dirs = new ArrayList<>();
        try {
            dirs.add(AppUpdater.getUpdatesFolder(ctx));
        } catch (Throwable ignored) {
        }
        dirs.add(new File("/storage/emulated/0/Download/tvOSLauncherUpdates"));
        try {
            File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (dl != null) dirs.add(new File(dl, "tvOSLauncherUpdates"));
        } catch (Throwable ignored) {
        }
        try {
            File extCache = ctx.getExternalCacheDir();
            if (extCache != null) dirs.add(new File(extCache, "tvOSLauncherUpdates"));
        } catch (Throwable ignored) {
        }
        dirs.add(new File(ctx.getCacheDir(), "tvOSLauncherUpdates"));

        for (File dir : dirs) {
            if (dir == null || !dir.isDirectory()) continue;
            File candidate = new File(dir, name);
            if (!candidate.isFile()) continue;
            try {
                String dirCanon = dir.getCanonicalPath();
                String fileCanon = candidate.getCanonicalPath();
                if (fileCanon.startsWith(dirCanon + File.separator)) {
                    return candidate;
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }
}
