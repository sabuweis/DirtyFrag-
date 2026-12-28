package com.li.df;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;

/**
 * Invisible first-launch activity. Starting it once with ADB leaves Android's
 * stopped state so BOOT_COMPLETED can reach BootReceiver; it also saves the
 * automatic SU-manager choice while unlocked. No UI is created.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Context de = createDeviceProtectedStorageContext();
        String manager = BootReceiver.chooseSuManager(de);
        if (manager != null) {
            de.getSharedPreferences("dfroot", MODE_PRIVATE).edit()
                    .putString("su_manager", manager).commit();
        }
        finish();
    }
}
