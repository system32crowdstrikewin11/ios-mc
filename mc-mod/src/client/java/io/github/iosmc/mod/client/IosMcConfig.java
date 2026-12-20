// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import io.github.iosmc.mod.BridgeProtocol;
import io.github.iosmc.mod.IosPhoneColor;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

public final class IosMcConfig {
    public String host = "127.0.0.1";
    public int port = BridgeProtocol.DEFAULT_PORT;
    public String token = "";
    public int handheldWidth = 320;
    public int handheldHeight = 692;
    public int handheldFps = 30;
    public int fullscreenWidth = 640;
    public int fullscreenHeight = 1384;
    public int fullscreenFps = 60;
    public boolean flipY = false;
    public String phoneColor = IosPhoneColor.PURPLE.id;
    public boolean bridgeAudio = true;
    public int orientation = BridgeProtocol.ORIENT_PORTRAIT;
    public boolean mcCamera = true;
    public boolean micReal = true;
    public boolean micGameAudio = false;

    public boolean isLandscape() {
        return orientation == BridgeProtocol.ORIENT_LANDSCAPE_LEFT
                || orientation == BridgeProtocol.ORIENT_LANDSCAPE_RIGHT;
    }

    public boolean isLandscapeRight() {
        return orientation == BridgeProtocol.ORIENT_LANDSCAPE_RIGHT;
    }

    public void cycleOrientation() {
        orientation = (orientation + 1) % 3;
    }

    public String orientationShortLabel() {
        if (orientation == BridgeProtocol.ORIENT_LANDSCAPE_LEFT) return "Land L";
        if (orientation == BridgeProtocol.ORIENT_LANDSCAPE_RIGHT) return "Land R";
        return "Port";
    }

    public String orientationLongName() {
        if (orientation == BridgeProtocol.ORIENT_LANDSCAPE_LEFT) return "Landscape Left";
        if (orientation == BridgeProtocol.ORIENT_LANDSCAPE_RIGHT) return "Landscape Right";
        return "Portrait";
    }

    public String micModeSummary() {
        if (micReal && micGameAudio) return "Real+Game";
        if (micReal) return "Real";
        if (micGameAudio) return "Game";
        return "Muted";
    }

    public IosPhoneColor resolvedColor() {
        return IosPhoneColor.byId(phoneColor);
    }

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("iosmc.properties");
    }

    public static IosMcConfig load() {
        IosMcConfig cfg = new IosMcConfig();
        Path p = path();
        if (!Files.exists(p)) {
            cfg.save();
            return cfg;
        }
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(p)) {
            props.load(in);
            cfg.host = props.getProperty("host", cfg.host).trim();
            cfg.port = parseInt(props.getProperty("port"), cfg.port, 1024, 65535);
            cfg.token = props.getProperty("token", "").trim();
            cfg.handheldWidth = parseInt(props.getProperty("handheldWidth"), cfg.handheldWidth, 128, 1280);
            cfg.handheldHeight = parseInt(props.getProperty("handheldHeight"), cfg.handheldHeight, 128, 2560);
            cfg.handheldFps = parseInt(props.getProperty("handheldFps"), cfg.handheldFps, 5, 60);
            cfg.fullscreenWidth = parseInt(props.getProperty("fullscreenWidth"), cfg.fullscreenWidth, 160, 1280);
            cfg.fullscreenHeight = parseInt(props.getProperty("fullscreenHeight"), cfg.fullscreenHeight, 160, 2560);
            cfg.fullscreenFps = parseInt(props.getProperty("fullscreenFps"), cfg.fullscreenFps, 10, 60);
            cfg.flipY = Boolean.parseBoolean(props.getProperty("flipY", "false"));
            cfg.phoneColor = IosPhoneColor.byId(props.getProperty("phoneColor", IosPhoneColor.PURPLE.id)).id;
            cfg.bridgeAudio = Boolean.parseBoolean(props.getProperty("bridgeAudio", "true"));
            if (props.containsKey("orientation")) {
                cfg.orientation = parseInt(props.getProperty("orientation"), BridgeProtocol.ORIENT_PORTRAIT, 0, 2);
            } else {
                cfg.orientation = Boolean.parseBoolean(props.getProperty("landscape", "false"))
                        ? BridgeProtocol.ORIENT_LANDSCAPE_LEFT : BridgeProtocol.ORIENT_PORTRAIT;
            }
            cfg.mcCamera = Boolean.parseBoolean(props.getProperty("mcCamera", "true"));
            cfg.micReal = Boolean.parseBoolean(props.getProperty("micReal", "true"));
            cfg.micGameAudio = Boolean.parseBoolean(props.getProperty("micGameAudio", "false"));
        } catch (IOException ignored) {
        }
        return cfg;
    }

    public void save() {
        Properties props = new Properties();
        props.setProperty("host", host);
        props.setProperty("port", Integer.toString(port));
        props.setProperty("token", token == null ? "" : token.trim());
        props.setProperty("handheldWidth", Integer.toString(handheldWidth));
        props.setProperty("handheldHeight", Integer.toString(handheldHeight));
        props.setProperty("handheldFps", Integer.toString(handheldFps));
        props.setProperty("fullscreenWidth", Integer.toString(fullscreenWidth));
        props.setProperty("fullscreenHeight", Integer.toString(fullscreenHeight));
        props.setProperty("fullscreenFps", Integer.toString(fullscreenFps));
        props.setProperty("flipY", Boolean.toString(flipY));
        props.setProperty("phoneColor", resolvedColor().id);
        props.setProperty("bridgeAudio", Boolean.toString(bridgeAudio));
        props.setProperty("orientation", Integer.toString(orientation));
        props.setProperty("mcCamera", Boolean.toString(mcCamera));
        props.setProperty("micReal", Boolean.toString(micReal));
        props.setProperty("micGameAudio", Boolean.toString(micGameAudio));
        try {
            Path p = path();
            Files.createDirectories(p.getParent());
            try (OutputStream out = Files.newOutputStream(p)) {
                props.store(out, "iOS-MC Bridge Configuration (127.0.0.1 loopback only)");
            }
        } catch (IOException ignored) {
        }
    }

    private static int parseInt(String s, int def, int min, int max) {
        if (s == null) return def;
        try {
            int v = Integer.parseInt(s.trim());
            return Math.max(min, Math.min(max, v));
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
