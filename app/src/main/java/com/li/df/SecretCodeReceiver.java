package com.li.df;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Hidden entry point: dialing *#*#115115#*#* makes the phone app broadcast
 * Telephony.SECRET_CODE. The manifest filter matches host "115115" and this
 * receiver opens MainActivity. No launcher icon is involved.
 */
public class SecretCodeReceiver extends BroadcastReceiver {
    private static final String SECRET_CODE_ACTION =
            "android.provider.Telephony.SECRET_CODE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!SECRET_CODE_ACTION.equals(intent.getAction())) return;
        Intent open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        context.startActivity(open);
    }
}
