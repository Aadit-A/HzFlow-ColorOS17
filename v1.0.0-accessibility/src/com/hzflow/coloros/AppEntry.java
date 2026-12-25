package com.hzflow.coloros;

public final class AppEntry {
    public final String label;
    public final String packageName;
    public final boolean isGame;
    public final boolean isSystem;
    public final boolean launchable;

    public AppEntry(String label, String packageName, boolean isGame, boolean isSystem, boolean launchable) {
        this.label = label;
        this.packageName = packageName;
        this.isGame = isGame;
        this.isSystem = isSystem;
        this.launchable = launchable;
    }
}
