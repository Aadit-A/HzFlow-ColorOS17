package com.hzflow.coloros;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile for ColorOS Control Center to pause/resume HzFlow auto-switching.
 */
public class HzQuickTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        HzFlowApp app = HzFlowApp.get();
        if (app == null) return;
        RuleStore store = app.getRuleStore();
        boolean next = !store.isGlobalEnabled();
        store.setGlobalEnabled(next);
        if (!next) {
            RefreshMonitorService.stopService(this);
            app.getController().restoreDefault("QS tile paused");
        } else {
            RefreshMonitorService.startIfReady(this);
            app.getController().log("Auto-switching resumed from QS tile");
        }
        updateTile();
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        HzFlowApp app = HzFlowApp.get();
        boolean enabled = app != null && app.getRuleStore().isGlobalEnabled();
        boolean accessOk = RefreshMonitorService.hasUsageAccess(this);

        if (!accessOk) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            tile.setSubtitle("Grant Usage");
        } else if (enabled) {
            tile.setState(Tile.STATE_ACTIVE);
            int count = app.getRuleStore().getRuleCount();
            tile.setSubtitle(count + " apps");
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setSubtitle("Paused");
        }
        tile.updateTile();
    }
}
