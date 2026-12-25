package com.hzflow.coloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Ensures the user's normal display settings are always restored cleanly after a reboot
 * or app update if an override snapshot was left active.
 */
public class BootRestoreReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        HzFlowApp app = HzFlowApp.get();
        if (app != null && app.getSnapshotStore().hasActiveSnapshot()) {
            app.getController().forceRestoreDefaults();
        }
    }
}
