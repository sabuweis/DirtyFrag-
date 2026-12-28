package com.li.df;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;

/** Silent auto-root after every boot. There is deliberately no user interface. */
public class BootReceiver extends BroadcastReceiver implements IReporter {
    private static final String TAG = "df";
    private static final String PREFS = "dfroot";

    @Override
    public void report(String msg) {
        Log.i(TAG, msg.trim());
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) return;
        if (new File("/dev/df").exists()) return;

        // Keep the broadcast alive while the exploit runs. Without goAsync() the
        // boot receiver returns immediately and aggressive OEM freezers (Vivo
        // scene_freezer) freeze the process before its worker thread can run.
        final PendingResult pending = goAsync();
        final Context de = context.createDeviceProtectedStorageContext();
        final String manager = chooseSuManager(de);
        if (manager == null) {
            Log.i(TAG, "No SU manager with libksud.so; will retry next boot");
            pending.finish();
            return;
        }
        boolean saved = de.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("su_manager", manager).commit();
        if (!saved) {
            Log.i(TAG, "Could not save SU manager preference");
            pending.finish();
            return;
        }

        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "df:boot");
        wake.acquire(10 * 60 * 1000L);
        new Thread(() -> {
            try {
                Log.i(TAG, "Autorun using " + manager);
                Log.i(TAG, "Exploit exit=" + ExploitRunner.run(de, this));
            } catch (Exception e) {
                Log.e(TAG, "Autorun failed", e);
            } finally {
                wake.release();
                pending.finish();
            }
        }, "df-boot").start();
    }

    /**
     * CoreSU, stock KernelSU, then other KSU derivatives. The two preferred
     * packages are probed directly so this also works before the user unlocks
     * (LOCKED_BOOT_COMPLETED), where a full installed-application scan can be
     * unavailable.
     */
    static String chooseSuManager(Context context) {
        PackageManager pm = context.getPackageManager();
        for (String pkg : new String[]{"me.li.coresu", "me.weishu.kernelsu"}) {
            if (hasKsud(pm, pkg)) return pkg;
        }

        String best = null;
        String stockKsu = null;
        try {
            for (ApplicationInfo app : pm.getInstalledApplications(0)) {
                if (!hasKsud(app)) continue;
                if ("me.li.coresu".equals(app.packageName)) return app.packageName;
                if ("me.weishu.kernelsu".equals(app.packageName)) {
                    stockKsu = app.packageName;
                } else if (best == null || app.packageName.compareTo(best) < 0) {
                    best = app.packageName;
                }
            }
        } catch (Exception ignored) {
        }
        if (stockKsu != null) return stockKsu;
        if (best != null) return best;

        String saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("su_manager", null);
        return saved != null && hasKsud(pm, saved) ? saved : null;
    }

    private static boolean hasKsud(PackageManager pm, String pkg) {
        try {
            return hasKsud(pm.getApplicationInfo(pkg, 0));
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasKsud(ApplicationInfo app) {
        return app != null && app.nativeLibraryDir != null
                && new File(app.nativeLibraryDir, "libksud.so").isFile();
    }
}
