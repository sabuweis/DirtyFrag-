package com.li.df;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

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
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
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

    /** CoreSU, stock KernelSU, then every other KSU derivative by package name. */
    private static String chooseSuManager(Context context) {
        PackageManager pm = context.getPackageManager();
        List<ApplicationInfo> candidates = new ArrayList<>();
        for (ApplicationInfo app : pm.getInstalledApplications(0)) {
            if (app.nativeLibraryDir != null
                    && new File(app.nativeLibraryDir, "libksud.so").isFile()) {
                candidates.add(app);
            }
        }
        String fallback = null;
        for (ApplicationInfo app : candidates) {
            if ("me.li.coresu".equals(app.packageName)) return app.packageName;
            if ("me.weishu.kernelsu".equals(app.packageName)) fallback = app.packageName;
        }
        if (fallback != null) return fallback;
        String best = null;
        for (ApplicationInfo app : candidates) {
            if (best == null || app.packageName.compareTo(best) < 0) best = app.packageName;
        }
        return best;
    }
}
