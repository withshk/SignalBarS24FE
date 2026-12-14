package com.s24fe.signalbar.tile;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

import com.s24fe.signalbar.model.SignalConfig;
import com.s24fe.signalbar.model.SignalPrefs;
import com.s24fe.signalbar.overlay.SignalOverlayService;

public class SignalBarTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        refreshTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (!SignalOverlayService.isEnabled(this)) {
            Toast.makeText(this, "접근성에서 '신호바 S24FE'를 먼저 켜주세요.", Toast.LENGTH_SHORT).show();
            refreshTileState();
            return;
        }
        SignalConfig cfg = SignalPrefs.load(this);
        cfg.active = !cfg.active;
        SignalPrefs.save(this, cfg);
        SignalOverlayService.requestRefresh(this);
        refreshTileState();
    }

    private void refreshTileState() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean enabled = SignalOverlayService.isEnabled(this);
        SignalConfig cfg = SignalPrefs.load(this);
        if (!enabled) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            tile.setLabel("신호바");
        } else if (cfg.active) {
            tile.setState(Tile.STATE_ACTIVE);
            String mode = cfg.signalMode == SignalConfig.SignalMode.AUTO
                    ? "자동"
                    : (cfg.fixedLevel + "칸");
            tile.setLabel(cfg.networkType.label + " " + mode);
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setLabel("신호바 꺼짐");
        }
        tile.updateTile();
    }
}
