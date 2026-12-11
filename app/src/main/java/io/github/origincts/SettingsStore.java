package io.github.origincts;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.provider.Settings;
import android.util.Log;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Feature flags live in Settings.Global so every hooked process can read them without depending on
 * the OriginCTS process staying unfrozen. SharedPreferences remains the pre-grant fallback.
 */
final class SettingsStore {
    static final Uri URI = Uri.parse("content://io.github.origincts.settings/features");
    static final String COLUMN = "features";
    static final String GLOBAL_KEY = "origincts_features";
    private static final String GLOBAL_SYNCED = "global_synced";
    private static final String TAG = "OriginCTS";
    private static final int UNSET = -1;
    private static final ExecutorService ROOT_FALLBACK = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OriginCTS-global-sync");
        thread.setDaemon(true);
        return thread;
    });

    private static SharedPreferences prefs(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences("features", Context.MODE_PRIVATE);
    }

    /** Global settings resolver; the system context keeps this usable from system_server too. */
    private static ContentResolver resolver() {
        try {
            Class<?> threadClass = Class.forName("android.app.ActivityThread");
            Object thread = threadClass.getMethod("currentActivityThread").invoke(null);
            if (thread == null) return null;
            Context system = (Context) threadClass.getMethod("getSystemContext").invoke(thread);
            return system == null ? null : system.getContentResolver();
        } catch (Throwable failure) {
            return null;
        }
    }
    static Integer readGlobal() {
        return readGlobal(null);
    }
    static Integer readGlobal(Context context) {
        ContentResolver cr = context != null ? context.getContentResolver() : null;
        if (cr == null) cr = resolver();
        if (cr == null) return null;
        try {
            int value = Settings.Global.getInt(cr, GLOBAL_KEY, UNSET);
            return value == UNSET ? null : FeatureState.sanitize(value);
        } catch (Throwable failure) {
            return null;
        }
    }
    static int read(Context context) {
        SharedPreferences local = prefs(context);
        if (!local.getBoolean(GLOBAL_SYNCED, true) && local.contains(COLUMN)) {
            return FeatureState.sanitize(local.getInt(COLUMN, FeatureState.DEFAULT));
        }
        Integer global = readGlobal(context);
        return global != null ? global
                : FeatureState.sanitize(local.getInt(COLUMN, FeatureState.DEFAULT));
    }
    static boolean write(Context context, int state) {
        int value = FeatureState.sanitize(state);
        ContentResolver resolver = context.getContentResolver();
        boolean saved = false;
        try {
            // Granted by the installer (WRITE_SECURE_SETTINGS), so no shell is needed at runtime.
            saved = Settings.Global.putInt(resolver, GLOBAL_KEY, value);
        } catch (Throwable denied) {
            Log.w(TAG, "Global feature settings write denied: " + denied);
        }
        // Mirror into prefs so a revoked permission degrades to the provider instead of losing the choice.
        boolean stored = prefs(context).edit()
                .putInt(COLUMN, value)
                .putBoolean(GLOBAL_SYNCED, saved)
                .commit();
        if (!saved && stored) {
            syncGlobalWithRootAsync(context.getApplicationContext(), value);
        }
        if (!saved && !stored) return false;
        resolver.notifyChange(URI, null);
        return true;
    }

    private static void syncGlobalWithRootAsync(Context app, int value) {
        if (app == null) return;
        String pkg = app.getPackageName();
        ROOT_FALLBACK.execute(() -> {
            try {
                SharedPreferences local = prefs(app);
                if (local.getInt(COLUMN, UNSET) != value) return;
                String cmd = "pm grant " + pkg + " android.permission.WRITE_SECURE_SETTINGS; "
                        + "settings put global " + GLOBAL_KEY + " " + value;
                Process process = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
                if (process.waitFor() == 0) {
                    Integer synced = readGlobal(app);
                    if (synced != null && synced == value) {
                        local.edit().putBoolean(GLOBAL_SYNCED, true).apply();
                    }
                }
            } catch (Throwable ignored) {
            }
        });
    }
}
