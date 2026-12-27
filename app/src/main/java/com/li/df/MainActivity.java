package com.li.df;

import android.app.Activity;
import android.os.Bundle;

/**
 * Invisible first-launch activity. Starting it once with ADB leaves Android's
 * stopped state so BOOT_COMPLETED can reach BootReceiver; no UI is created.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        finish();
    }
}
