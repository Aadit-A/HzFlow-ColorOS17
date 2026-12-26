package com.hzflow.coloros;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Zero-polling AccessibilityService (canRetrieveWindowContent="false").
 * Only reacts to TYPE_WINDOW_STATE_CHANGED to detect app enter / exit / minimize instantaneously.
 */
public class RefreshMonitorService extends AccessibilityService {
    private static final long OVERLAY_RECOVER_DELAY_MS = 450L;

    private static volatile boolean running = false;
    private static volatile String lastForegroundPkg = null;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> imePackages = new HashSet<>();
    private final Set<String> ignoredTransientPackages = new HashSet<>();
    private long lastImeRefreshMs = 0L;
    private boolean sawFloatingWindow = false;
    private String pendingRecoverPkg = null;
    private BroadcastReceiver systemReceiver;

    private final Runnable delayedRecoverTask = new Runnable() {
        @Override
        public void run() {
            String targetPkg = pendingRecoverPkg;
            pendingRecoverPkg = null;
            if (!running || targetPkg == null || !targetPkg.equals(lastForegroundPkg)) return;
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

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = true;

        ignoredTransientPackages.add("com.android.permissioncontroller");
        ignoredTransientPackages.add("com.google.android.permissioncontroller");
        ignoredTransientPackages.add("com.oplus.securitypermission");
        ignoredTransientPackages.add("com.coloros.safecenter");
        ignoredTransientPackages.add("com.android.intentresolver");
        ignoredTransientPackages.add("com.coloros.smartsidebar");
        ignoredTransientPackages.add("com.oplus.floatassistant");

        refreshImePackages();
        registerSystemReceiver();

        HzFlowApp app = HzFlowApp.get();
        if (app != null) {
            app.getController().log("Monitor service connected (zero-polling)");
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            return;
        }
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null || pkgCs.length() == 0) return;
        String pkg = pkgCs.toString();

        if (shouldIgnorePackage(pkg, event)) {
            return;
        }

        HzFlowApp app = HzFlowApp.get();
        if (app == null) return;

        RuleStore rules = app.getRuleStore();
        RefreshController controller = app.getController();

        if (!rules.isGlobalEnabled()) {
            controller.restoreDefault("paused");
            lastForegroundPkg = pkg;
            return;
        }

        if (isPowerSaveOn()) {
            controller.restoreDefault("battery saver");
            lastForegroundPkg = pkg;
            return;
        }

        if (pkg.equals(lastForegroundPkg)) {
            // ColorOS ZoomWindow exit can reset oplusscreenmode before firing focus back to the base app.
            if (sawFloatingWindow) {
                sawFloatingWindow = false;
                RuleStore.AppRule rule = rules.getRule(pkg);
                if (rule != null && rule.hz > 0) {
                    controller.applyForPackage(pkg, rule, true, false);
                    scheduleDelayedRecover(pkg);
                }
            }
            return;
        }
        cancelDelayedRecover();
        sawFloatingWindow = false;
        lastForegroundPkg = pkg;

        RuleStore.AppRule rule = rules.getRule(pkg);
        if (rule != null && rule.hz > 0) {
            controller.applyForPackage(pkg, rule);
        } else {
            controller.restoreDefault("left to " + shortName(pkg));
        }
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

    private boolean shouldIgnorePackage(String pkg, AccessibilityEvent event) {
        long now = System.currentTimeMillis();
        if (now - lastImeRefreshMs > 30_000L) {
            refreshImePackages();
            lastImeRefreshMs = now;
        }

        if (imePackages.contains(pkg)) return true;
        if (ignoredTransientPackages.contains(pkg)) return true;

        // Ignore transient SystemUI overlays (volume slider, toast, notification shade, quick peek)
        // while immediately restoring on Keyguard / Lockscreen / Recents / Overview.
        if ("com.android.systemui".equals(pkg)) {
            CharSequence cls = event.getClassName();
            String c = cls != null ? cls.toString().toLowerCase() : "";
            if (c.contains("recents") || c.contains("overview")
                    || c.contains("keyguard") || c.contains("lock") || c.contains("bouncer")) {
                return false;
            }
            if (c.contains("volume") || c.contains("toast") || c.contains("heads")
                    || c.contains("power") || c.contains("screenshot") || c.contains("capsule")
                    || c.contains("shade") || c.contains("notification") || c.contains("status")
                    || c.contains("panel") || c.contains("control")) {
                return true;
            }
            return false;
        }

        if ("android".equals(pkg)) return true;

        if (!event.isFullScreen() && !isLauncherPackage(pkg)) {
            // ColorOS Flexible/ZoomWindow floating apps emit non-fullscreen window events
            // with normal activity class names. Keep the underlying fullscreen app's override
            // active and mark recovery in case ColorOS resets oplusscreenmode when it closes.
            if (lastForegroundPkg != null && !pkg.equals(lastForegroundPkg)) {
                sawFloatingWindow = true;
                HzFlowApp app = HzFlowApp.get();
                if (app != null && app.getRuleStore().isGlobalEnabled() && !isPowerSaveOn()) {
                    RuleStore.AppRule baseRule = app.getRuleStore().getRule(lastForegroundPkg);
                    if (baseRule != null && baseRule.hz > 0) {
                        scheduleDelayedRecover(lastForegroundPkg);
                    }
                }
                return true;
            }
            CharSequence cls = event.getClassName();
            String c = cls != null ? cls.toString().toLowerCase() : "";
            if (c.contains("dialog") || c.contains("popup") || c.contains("float")
                    || c.contains("overlay") || c.contains("sidebar") || c.contains("panel")) {
                return true;
            }
        }

        return false;
    }

    private boolean isLauncherPackage(String pkg) {
        return pkg.contains("launcher") || pkg.equals("com.android.systemui");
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
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isPowerSaveMode();
        } catch (Throwable t) {
            return false;
        }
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
                    cancelDelayedRecover();
                    sawFloatingWindow = false;
                    app.getController().restoreDefault("screen off");
                    lastForegroundPkg = null;
                } else if (PowerManager.ACTION_POWER_SAVE_MODE_CHANGED.equals(action)) {
                    if (isPowerSaveOn()) {
                        cancelDelayedRecover();
                        app.getController().restoreDefault("battery saver on");
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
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
    public void onInterrupt() {
        HzFlowApp app = HzFlowApp.get();
        if (app != null) {
            app.getController().restoreDefault("interrupted");
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        cancelDelayedRecover();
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
