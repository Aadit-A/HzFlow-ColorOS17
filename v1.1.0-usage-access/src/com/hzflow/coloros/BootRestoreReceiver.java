package com.hzflow.coloros;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Ensures the user's normal display settings are always restored cleanly after a reboot
 * or app update if an override snapshot was left active, and restarts the lightweight
 * UsageStats monitor if enabled.
 */
public class BootRestoreReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        HzFlowApp app = HzFlowApp.get();
        if (app == null) return;
        if (app.getSnapshotStore().hasActiveSnapshot()) {
            app.getController().forceRestoreDefaults();
        }
        if (app.getRuleStore().isGlobalEnabled() && RefreshMonitorService.hasUsageAccess(context)) {
            RefreshMonitorService.startIfReady(context);
        }
    }
}
