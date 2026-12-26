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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Lightweight foreground monitor using UsageStatsManager (PACKAGE_USAGE_STATS) instead of
 * AccessibilityService so Google Play Protect Enhanced Fraud Protection allows sideloading.
 *
 * Tracks visible vs. resumed activities so ColorOS / Realme UI floating (ZoomWindow) apps
 * cleanly fall back to the underlying visible app when closed, and re-applies the override
 * after the ZoomWindow exit transition.
 *
 * Polls only once every 250ms while the screen is ON and pauses completely on screen off
 * or Battery Saver for minimal battery impact.
 */
public class RefreshMonitorService extends Service {
    private static final String CHANNEL_ID = "hzflow_monitor";
    private static final int NOTIF_ID = 1001;
    private static final long POLL_INTERVAL_MS = 250L;
    private static final long INITIAL_LOOKBACK_MS = 6000L;
    private static final long EVENT_OVERLAP_MS = 500L;
    private static final long OVERLAY_RECOVER_DELAY_MS = 450L;
    private static final int MAX_VISIBLE_PACKAGES = 16;

    private static volatile boolean running = false;
    private static volatile String lastForegroundPkg = null;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> imePackages = new HashSet<>();
    private final Set<String> ignoredTransientPackages = new HashSet<>();
    private final Set<String> seenAtLastTs = new HashSet<>();
    private final Map<String, Set<String>> visibleActivities = new HashMap<>();
    private final List<String> recentVisiblePackages = new ArrayList<>();
    private final Set<String> floatingSessionPackages = new HashSet<>();

    private UsageStatsManager usageStatsManager;
    private PowerManager powerManager;
    private BroadcastReceiver systemReceiver;
    private long lastQueryTimeMs = 0L;
    private long lastProcessedEventTs = 0L;
    private long lastImeRefreshMs = 0L;
    private boolean screenOn = true;
    private boolean pollingScheduled = false;
    private String pendingRecoverPkg = null;

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            pollingScheduled = false;
            if (!running) return;
            checkForegroundApp();
            scheduleNextPoll();
        }
    };

    private final Runnable delayedRecoverTask = new Runnable() {
        @Override
        public void run() {
            String targetPkg = pendingRecoverPkg;
            pendingRecoverPkg = null;
            if (!running || !screenOn || targetPkg == null) return;
            if (!targetPkg.equals(lastForegroundPkg)) return;
            HzFlowApp app = HzFlowApp.get();
            if (app == null || isPowerSaveOn() || !app.getRuleStore().isGlobalEnabled()) return;
            RuleStore.AppRule rule = app.getRuleStore().getRule(targetPkg);
            if (rule != null && rule.hz > 0) {
                app.getController().applyForPackage(targetPkg, rule, true, false);
            }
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
        ignoredTransientPackages.add("com.coloros.smartsidebar");
        ignoredTransientPackages.add("com.oplus.floatassistant");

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

    private void cancelDelayedRecover() {
        pendingRecoverPkg = null;
        handler.removeCallbacks(delayedRecoverTask);
    }

    private void scheduleDelayedRecover(String pkg) {
        handler.removeCallbacks(delayedRecoverTask);
        pendingRecoverPkg = pkg;
        handler.postDelayed(delayedRecoverTask, OVERLAY_RECOVER_DELAY_MS);
    }

    private void resetWindowState() {
        cancelDelayedRecover();
        visibleActivities.clear();
        recentVisiblePackages.clear();
        floatingSessionPackages.clear();
        seenAtLastTs.clear();
        lastProcessedEventTs = 0L;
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
            cancelDelayedRecover();
            controller.restoreDefault("paused");
            lastForegroundPkg = null;
            return;
        }
        if (isPowerSaveOn()) {
            cancelDelayedRecover();
            controller.restoreDefault("battery saver");
            lastForegroundPkg = null;
            return;
        }

        long now = System.currentTimeMillis();
        long start = Math.max(0L, lastQueryTimeMs - EVENT_OVERLAP_MS);
        boolean stateChanged = false;
        boolean overlayClosedWhileActive = false;

        try {
            UsageEvents events = usageStatsManager.queryEvents(start, now);
            if (events != null) {
                UsageEvents.Event ev = new UsageEvents.Event();
                while (events.hasNextEvent()) {
                    events.getNextEvent(ev);
                    long ts = ev.getTimeStamp();
                    String pkg = ev.getPackageName();
                    if (pkg == null || pkg.isEmpty()) continue;
                    int type = ev.getEventType();
                    if (type != UsageEvents.Event.ACTIVITY_RESUMED
                            && type != UsageEvents.Event.ACTIVITY_STOPPED) {
                        continue;
                    }
                    String cls = ev.getClassName();
                    String activityKey = (cls != null && !cls.isEmpty()) ? cls : "__default__";

                    // Exact timestamp deduplication so the overlap window never replays stale events.
                    if (ts < lastProcessedEventTs) continue;
                    String sig = type + "|" + pkg + "/" + activityKey;
                    if (ts == lastProcessedEventTs) {
                        if (seenAtLastTs.contains(sig)) continue;
                    } else {
                        lastProcessedEventTs = ts;
                        seenAtLastTs.clear();
                    }
                    seenAtLastTs.add(sig);

                    if (shouldIgnorePackage(pkg)) continue;

                    if (type == UsageEvents.Event.ACTIVITY_RESUMED) {
                        // Record packages opened while another app remains visible (floating/ZoomWindow).
                        if (!visibleActivities.isEmpty() && !visibleActivities.containsKey(pkg)) {
                            floatingSessionPackages.add(pkg);
                        }
                        addVisibleActivity(pkg, activityKey);
                        stateChanged = true;
                    } else {
                        // ACTIVITY_STOPPED: only remove when the activity is truly hidden (not on PAUSED,
                        // because an app underneath a ColorOS floating window stays visible).
                        boolean pkgBecameHidden = removeVisibleActivity(pkg, activityKey);
                        if (pkgBecameHidden) {
                            boolean wasFloatingSession = floatingSessionPackages.remove(pkg);
                            boolean wasCurrentTop = pkg.equals(lastForegroundPkg);
                            controller.clearPackageIfPinned(pkg);
                            if (wasCurrentTop || wasFloatingSession) {
                                overlayClosedWhileActive = true;
                            }
                            stateChanged = true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        lastQueryTimeMs = now;

        if (!stateChanged) {
            return;
        }

        String targetPkg = getTopVisiblePackage();
        if (targetPkg == null) {
            return;
        }

        boolean pkgChanged = !targetPkg.equals(lastForegroundPkg);
        boolean shouldForceReapply = overlayClosedWhileActive;

        if (!pkgChanged && !shouldForceReapply) {
            return;
        }

        String prevPkg = lastForegroundPkg;
        lastForegroundPkg = targetPkg;

        RuleStore.AppRule rule = rules.getRule(targetPkg);
        if (rule != null && rule.hz > 0) {
            // Keep the previous app's native override pinned if it is still visible underneath.
            boolean keepPreviousNative = prevPkg != null
                    && !prevPkg.equals(targetPkg)
                    && visibleActivities.containsKey(prevPkg);
            controller.applyForPackage(targetPkg, rule, shouldForceReapply, keepPreviousNative);

            // ColorOS ZoomWindow exit animations can reset oplusscreenmode shortly after STOPPED.
            // Schedule a single-shot recovery check only when returning from a floating window close.
            if (shouldForceReapply) {
                scheduleDelayedRecover(targetPkg);
            } else {
                cancelDelayedRecover();
            }
        } else {
            cancelDelayedRecover();
            if (pkgChanged) {
                controller.restoreDefault("left to " + shortName(targetPkg));
            }
        }
    }

    private void addVisibleActivity(String pkg, String activityKey) {
        Set<String> activities = visibleActivities.get(pkg);
        if (activities == null) {
            activities = new HashSet<>();
            visibleActivities.put(pkg, activities);
        }
        activities.add(activityKey);
        recentVisiblePackages.remove(pkg);
        recentVisiblePackages.add(pkg);

        // Bound memory if an app crashed or omitted ACTIVITY_STOPPED.
        while (recentVisiblePackages.size() > MAX_VISIBLE_PACKAGES) {
            String evicted = recentVisiblePackages.remove(0);
            visibleActivities.remove(evicted);
            floatingSessionPackages.remove(evicted);
        }
    }

    private boolean removeVisibleActivity(String pkg, String activityKey) {
        Set<String> activities = visibleActivities.get(pkg);
        if (activities == null) {
            return false;
        }
        activities.remove(activityKey);
        if (activities.isEmpty()) {
            visibleActivities.remove(pkg);
            recentVisiblePackages.remove(pkg);
            return true;
        }
        return false;
    }

    private String getTopVisiblePackage() {
        for (int i = recentVisiblePackages.size() - 1; i >= 0; i--) {
            String pkg = recentVisiblePackages.get(i);
            if (visibleActivities.containsKey(pkg)) {
                return pkg;
            }
        }
        // Fallback cleanup if maps ever drifted
        Iterator<String> it = visibleActivities.keySet().iterator();
        return it.hasNext() ? it.next() : null;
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
                    resetWindowState();
                    lastForegroundPkg = null;
                    app.getController().restoreDefault("screen off");
                } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                    screenOn = true;
                    lastQueryTimeMs = System.currentTimeMillis() - INITIAL_LOOKBACK_MS;
                    scheduleNextPoll();
                } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                    screenOn = true;
                    if (!pollingScheduled) {
                        lastQueryTimeMs = System.currentTimeMillis() - INITIAL_LOOKBACK_MS;
                        scheduleNextPoll();
                    }
                } else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
                    if (isPowerSaveOn()) {
                        cancelPoll();
                        cancelDelayedRecover();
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
        resetWindowState();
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
