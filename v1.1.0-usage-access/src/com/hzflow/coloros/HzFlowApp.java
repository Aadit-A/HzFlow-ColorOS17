package com.hzflow.coloros;

import android.app.Application;

public class HzFlowApp extends Application {
    private static HzFlowApp instance;
    private RuleStore ruleStore;
    private SettingsSnapshotStore snapshotStore;
    private OplusScreenModeBridge oplusBridge;
    private RefreshController controller;

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        ruleStore = new RuleStore(this);
        snapshotStore = new SettingsSnapshotStore(this);
        oplusBridge = new OplusScreenModeBridge(this);
        controller = new RefreshController(this, ruleStore, snapshotStore, oplusBridge);
    }

    public static HzFlowApp get() {
        return instance;
    }

    public RuleStore getRuleStore() {
        return ruleStore;
    }

    public SettingsSnapshotStore getSnapshotStore() {
        return snapshotStore;
    }

    public OplusScreenModeBridge getOplusBridge() {
        return oplusBridge;
    }

    public RefreshController getController() {
        return controller;
    }
}
