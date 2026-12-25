package com.hzflow.coloros;

import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Lightweight foreground monitor using UsageStatsManager (PACKAGE_USAGE_STATS) instead of
 * AccessibilityService so Google Play Protect Enhanced Fraud Protection allows sideloading.
 *
 * Polls only once every 250ms while the screen is ON and pauses completely on screen off
 * or Battery Saver for minimal battery impact.
 */
public class RefreshMonitorService extends Service {
    private static final String CHANNEL_ID = "hzflow_monitor";
    private static final int NOTIF_ID = 1001;
    private static final long POLL_INTERVAL_MS = 250L;
    private static final long INITIAL_LOOKBACK_MS = 6000L;

    private static volatile boolean running = false;
    private static volatile String lastForegroundPkg = null;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> imePackages = new HashSet<>();
    private final Set<String> ignoredTransientPackages = new HashSet<>();

    private UsageStatsManager usageStatsManager;
    private PowerManager powerManager;
    private BroadcastReceiver systemReceiver;
    private long lastQueryTimeMs = 0L;
    private long lastImeRefreshMs = 0L;
    private boolean screenOn = true;
    private boolean pollingScheduled = false;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            pollingScheduled = false;
            if (!running) return;
            checkForegroundApp();
            scheduleNextPoll();
        }
    };

    public static boolean isRunning() {
        return running;
    }

    public static String getLastForegroundPkg() {
        return lastForegroundPkg;
    }

    public static boolean hasUsageAccess(Context context) {
        try {
            AppOpsManager appOps = (AppOpsManager) context.getSystemService(Context.APP_OPS_SERVICE);
            if (appOps == null) return false;
            int mode;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                mode = appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.getPackageName());
            } else {
                mode = appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.getPackageName());
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void startIfReady(Context context) {
        if (context == null) return;
        HzFlowApp app = HzFlowApp.get();
        if (app == null || !app.getRuleStore().isGlobalEnabled()) return;
        if (!hasUsageAccess(context)) return;

        Intent i = new Intent(context, RefreshMonitorService.class);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(i);
            } else {
                context.startService(i);
            }
        } catch (Throwable ignored) {}
    }

    public static void stopService(Context context) {
        if (context == null) return;
        try {
            context.stopService(new Intent(context, RefreshMonitorService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;

        usageStatsManager = (UsageStatsManager) getSystemService(Context.USAGE_STATS_SERVICE);
        powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        screenOn = powerManager == null || powerManager.isInteractive();
        lastQueryTimeMs = System.currentTimeMillis() - INITIAL_LOOKBACK_MS;

        ignoredTransientPackages.add("com.android.permissioncontroller");
        ignoredTransientPackages.add("com.google.android.permissioncontroller");
        ignoredTransientPackages.add("com.oplus.securitypermission");
        ignoredTransientPackages.add("com.coloros.safecenter");
        ignoredTransientPackages.add("com.android.intentresolver");

        refreshImePackages();
        createNotificationChannel();
        startAsForeground();
        registerSystemReceiver();

        HzFlowApp app = HzFlowApp.get();
        if (app != null) {
            app.getController().log("UsageStats monitor started (Play Protect safe)");
        }
        scheduleNextPoll();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (!hasUsageAccess(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        scheduleNextPoll();
        return START_STICKY;
    }

    private void startAsForeground() {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, piFlags);

        HzFlowApp app = HzFlowApp.get();
        int count = app != null ? app.getRuleStore().getRuleCount() : 0;

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tile_hz)
                .setContentTitle("HzFlow Active")
                .setContentText("Monitoring " + count + " app rule" + (count == 1 ? "" : "s"))
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false);

        Notification notification = b.build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_MIN);
        ch.setDescription(getString(R.string.notif_channel_desc));
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private void scheduleNextPoll() {
        if (!running || !screenOn || pollingScheduled) return;
        HzFlowApp app = HzFlowApp.get();
        if (app != null && !app.getRuleStore().isGlobalEnabled()) return;
        if (isPowerSaveOn()) return;

        pollingScheduled = true;
        handler.postDelayed(pollTask, POLL_INTERVAL_MS);
    }

    private void cancelPoll() {
        pollingScheduled = false;
        handler.removeCallbacks(pollTask);
    }

    private void checkForegroundApp() {
        if (!hasUsageAccess(this) || usageStatsManager == null) {
            stopSelf();
            return;
        }
        HzFlowApp app = HzFlowApp.get();
        if (app == null) return;

        RuleStore rules = app.getRuleStore();
        RefreshController controller = app.getController();

        if (!rules.isGlobalEnabled()) {
            controller.restoreDefault("paused");
            lastForegroundPkg = null;
            return;
        }
        if (isPowerSaveOn()) {
            controller.restoreDefault("battery saver");
            lastForegroundPkg = null;
            return;
        }

        long now = System.currentTimeMillis();
        long start = Math.max(0L, lastQueryTimeMs - 500L);
        String latestPkg = null;

        try {
            UsageEvents events = usageStatsManager.queryEvents(start, now);
            if (events != null) {
                UsageEvents.Event ev = new UsageEvents.Event();
                while (events.hasNextEvent()) {
                    events.getNextEvent(ev);
                    int type = ev.getEventType();
                    if (type == UsageEvents.Event.ACTIVITY_RESUMED
                            || type == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                        String pkg = ev.getPackageName();
                        if (pkg != null && !pkg.isEmpty() && !shouldIgnorePackage(pkg)) {
                            latestPkg = pkg;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        lastQueryTimeMs = now;

        if (latestPkg == null || latestPkg.equals(lastForegroundPkg)) {
            return;
        }

        lastForegroundPkg = latestPkg;
        RuleStore.AppRule rule = rules.getRule(latestPkg);
        if (rule != null && rule.hz > 0) {
            controller.applyForPackage(latestPkg, rule);
        } else {
            controller.restoreDefault("left to " + shortName(latestPkg));
        }
    }

    private boolean shouldIgnorePackage(String pkg) {
        long now = System.currentTimeMillis();
        if (now - lastImeRefreshMs > 30_000L) {
            refreshImePackages();
            lastImeRefreshMs = now;
        }
        if (imePackages.contains(pkg)) return true;
        if (ignoredTransientPackages.contains(pkg)) return true;
        if ("android".equals(pkg)) return true;
        return false;
    }

    private void refreshImePackages() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm == null) return;
            List<InputMethodInfo> list = imm.getEnabledInputMethodList();
            imePackages.clear();
            for (InputMethodInfo info : list) {
                if (info.getPackageName() != null) {
                    imePackages.add(info.getPackageName());
                }
            }
        } catch (Throwable ignored) {}
    }

    private boolean isPowerSaveOn() {
        return powerManager != null && powerManager.isPowerSaveMode();
    }

    private void registerSystemReceiver() {
        if (systemReceiver != null) return;
        systemReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null || intent.getAction() == null) return;
                HzFlowApp app = HzFlowApp.get();
                if (app == null) return;
                String action = intent.getAction();

                if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                    screenOn = false;
                    cancelPoll();
                    lastForegroundPkg = null;
                    app.getController().restoreDefault("screen off");
                } else if (Intent.ACTION_SCREEN_ON.equals(action)
                        || Intent.ACTION_USER_PRESENT.equals(action)) {
                    screenOn = true;
                    lastQueryTimeMs = System.currentTimeMillis() - INITIAL_LOOKBACK_MS;
                    scheduleNextPoll();
                } else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
                    if (isPowerSaveOn()) {
                        cancelPoll();
                        lastForegroundPkg = null;
                        app.getController().restoreDefault("battery saver on");
                    } else if (screenOn) {
                        scheduleNextPoll();
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(systemReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(systemReceiver, filter);
        }
    }

    private String shortName(String pkg) {
        int i = pkg.lastIndexOf('.');
        return (i >= 0 && i < pkg.length() - 1) ? pkg.substring(i + 1) : pkg;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        cancelPoll();
        if (systemReceiver != null) {
            try {
                unregisterReceiver(systemReceiver);
            } catch (Throwable ignored) {}
            systemReceiver = null;
        }
        HzFlowApp app = HzFlowApp.get();
        if (app != null) {
            app.getController().restoreDefault("service stopped");
        }
        super.onDestroy();
    }
}
