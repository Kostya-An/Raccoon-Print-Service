package com.raccoon.printservice;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Handles the "Продолжить" / "Отмена" actions of the manual duplex notification.
 */
public class ManualDuplexActionReceiver extends BroadcastReceiver {

    public static final String ACTION_CONTINUE =
            "com.raccoon.printservice.action.MANUAL_DUPLEX_CONTINUE";
    public static final String ACTION_CANCEL =
            "com.raccoon.printservice.action.MANUAL_DUPLEX_CANCEL";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        String token = intent.getStringExtra(ManualDuplexNotification.EXTRA_TOKEN);
        String action = intent.getAction();
        if (ACTION_CONTINUE.equals(action)) {
            ManualDuplexGate.confirm(token);
            ManualDuplexNotification.cancel(context, token);
        } else if (ACTION_CANCEL.equals(action)) {
            ManualDuplexGate.cancel(token);
            ManualDuplexNotification.cancel(context, token);
        }
    }
}
