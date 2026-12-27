package com.li.df;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.provider.Telephony;

/**
 * Hidden entry point: dialing *#*#115115#*#* makes the phone app broadcast
 * Telephony.SECRET_CODE. The manifest filter matches host "115115" and this
 * receiver opens MainActivity. No launcher icon is involved.
 */
public class SecretCodeReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Telephony.SECRET_CODE.equals(intent.getAction())) return;
        Intent open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        context.startActivity(open);
    }
}
