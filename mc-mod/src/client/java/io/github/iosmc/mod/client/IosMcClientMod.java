// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.iosmc.mod.BridgeProtocol;
import io.github.iosmc.mod.IosMcMod;
import io.github.iosmc.mod.IosPhoneColor;
import io.github.iosmc.mod.IosPhoneItem;
import io.github.iosmc.mod.client.texture.IosScreenTexture;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.BuiltinItemRendererRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

public final class IosMcClientMod implements ClientModInitializer {
    private static IosMcConfig config;
    private static BridgeClient bridge;
    private static IosScreenTexture screenTexture;
    private static McVirtualCamera virtualCamera;
    private static IosAudioPlayer audioPlayer;
    private static McGameAudioCapturer gameAudioCapturer;

    private static KeyBinding openFullscreenKey;
    private static KeyBinding homeKey;

    @Override
    public void onInitializeClient() {
        config = IosMcConfig.load();
        bridge = new BridgeClient(config);
        screenTexture = new IosScreenTexture();
        virtualCamera = new McVirtualCamera(bridge, config);
        virtualCamera.register();
        audioPlayer = new IosAudioPlayer();
        gameAudioCapturer = new McGameAudioCapturer(bridge, config);
        gameAudioCapturer.start();

        IosPhoneItem.clientOpenScreenHook = IosMcClientMod::openFullscreen;
        BuiltinItemRendererRegistry.INSTANCE.register(
                IosMcMod.IPHONE_ITEM, new IosPhoneItemRenderer(screenTexture, config));

        openFullscreenKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.iosmc.fullscreen", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_I, "key.categories.iosmc"));
        homeKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.iosmc.home", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "key.categories.iosmc"));

        bridge.start();

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (openFullscreenKey.wasPressed()) {
                openFullscreen();
            }
            while (homeKey.wasPressed()) {
                if (holdingPhone(client)) bridge.tapHome();
            }

            // Adaptive streaming profile: fullscreen -> 640x1384@60; handheld -> 320x692@30; holstered -> paused
            boolean fullscreen = client.currentScreen instanceof IosFullscreenScreen;
            boolean handheld = !fullscreen && holdingPhone(client);
            int natW = bridge.nativeWidth();
            int natH = bridge.nativeHeight();
            if (fullscreen) {
                int reqW = config.fullscreenWidth;
                int reqH = (natW > 0 && natH > 0)
                        ? (Math.max(160, Math.round(reqW * (float) natH / (float) natW) + 1) & ~1)
                        : config.fullscreenHeight;
                bridge.requestStream(reqW, reqH, config.fullscreenFps, config.bridgeAudio,
                        config.orientation, config.mcCamera, config.micReal, config.micGameAudio);
            } else if (handheld) {
                int reqW = config.handheldWidth;
                int reqH = (natW > 0 && natH > 0)
                        ? (Math.max(128, Math.round(reqW * (float) natH / (float) natW) + 1) & ~1)
                        : config.handheldHeight;
                bridge.requestStream(reqW, reqH, config.handheldFps, config.bridgeAudio,
                        config.orientation, config.mcCamera, config.micReal, config.micGameAudio);
            } else {
                bridge.requestStream(0, 0, 0, false,
                        config.orientation, config.mcCamera, config.micReal, config.micGameAudio);
            }
            audioPlayer.tick(bridge, config.bridgeAudio);

            BridgeClient.FrameSnapshot snap = bridge.pollNewFrame();
            if (snap != null) {
                screenTexture.updateFrom(snap, config.flipY);
            } else {
                screenTexture.ensurePlaceholder();
            }
        });

        registerCommands();
    }

    private static boolean holdingPhone(MinecraftClient client) {
        if (client.player == null) return false;
        return client.player.getMainHandStack().isOf(IosMcMod.IPHONE_ITEM)
                || client.player.getOffHandStack().isOf(IosMcMod.IPHONE_ITEM);
    }

    public static void openFullscreen() {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> client.setScreen(new IosFullscreenScreen(bridge, screenTexture, config)));
    }

    private static void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("iosmc")
                        .then(ClientCommandManager.literal("token")
                                .then(ClientCommandManager.argument("value", StringArgumentType.word())
                                        .executes(ctx -> {
                                            config.token = StringArgumentType.getString(ctx, "value").trim();
                                            config.save();
                                            bridge.reconnect();
                                            ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Pairing token saved; reconnecting..."));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("paste").executes(ctx -> {
                            String clip = MinecraftClient.getInstance().keyboard.getClipboard();
                            if (clip == null || clip.trim().isEmpty()) {
                                ctx.getSource().sendError(Text.literal("[iOS-MC] Clipboard is empty."));
                                return 0;
                            }
                            config.token = clip.trim();
                            config.save();
                            bridge.reconnect();
                            ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Token pasted from clipboard; connecting..."));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("open").executes(ctx -> {
                            openFullscreen();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("home").executes(ctx -> {
                            bridge.tapHome();
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("color")
                                .executes(ctx -> {
                                    ctx.getSource().sendFeedback(Text.literal(
                                            "[iOS-MC] Current finish: " + config.resolvedColor().displayName
                                                    + " | Presets: " + IosPhoneColor.allIds()));
                                    return 1;
                                })
                                .then(ClientCommandManager.argument("preset", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String raw = StringArgumentType.getString(ctx, "preset").trim().toLowerCase();
                                            IosPhoneColor chosen = IosPhoneColor.byId(raw);
                                            if (!chosen.id.equals(raw)) {
                                                ctx.getSource().sendError(Text.literal(
                                                        "[iOS-MC] Unknown color '" + raw + "'. Presets: " + IosPhoneColor.allIds()));
                                                return 0;
                                            }
                                            config.phoneColor = chosen.id;
                                            config.save();
                                            ctx.getSource().sendFeedback(Text.literal(
                                                    "[iOS-MC] iPhone 14 finish set to " + chosen.displayName));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("audio")
                                .executes(ctx -> {
                                    config.bridgeAudio = !config.bridgeAudio;
                                    config.save();
                                    ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Background iOS audio: " + (config.bridgeAudio ? "ON" : "MUTED")));
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("camera")
                                .executes(ctx -> {
                                    config.mcCamera = !config.mcCamera;
                                    config.save();
                                    ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Virtual Minecraft Camera: " + (config.mcCamera ? "ON (In-Game World)" : "OFF (Hardware)")));
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("mic")
                                .executes(ctx -> {
                                    config.micReal = !config.micReal;
                                    config.save();
                                    ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Mic input -> " + config.micModeSummary()));
                                    return 1;
                                })
                                .then(ClientCommandManager.argument("mode", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String m = StringArgumentType.getString(ctx, "mode").trim().toLowerCase();
                                            switch (m) {
                                                case "real" -> { config.micReal = true; config.micGameAudio = false; }
                                                case "game" -> { config.micReal = false; config.micGameAudio = true; }
                                                case "both" -> { config.micReal = true; config.micGameAudio = true; }
                                                case "mute", "off" -> { config.micReal = false; config.micGameAudio = false; }
                                                default -> {
                                                    ctx.getSource().sendError(Text.literal("[iOS-MC] Modes: real | game | both | mute"));
                                                    return 0;
                                                }
                                            }
                                            config.save();
                                            ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Mic input -> " + config.micModeSummary()));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("gamemic")
                                .executes(ctx -> {
                                    config.micGameAudio = !config.micGameAudio;
                                    config.save();
                                    ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Minecraft game audio -> mic: "
                                            + (config.micGameAudio ? "ON" : "OFF") + " (" + config.micModeSummary() + ")"));
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("rotate")
                                .executes(ctx -> {
                                    config.cycleOrientation();
                                    config.save();
                                    ctx.getSource().sendFeedback(Text.literal("[iOS-MC] iPhone orientation: " + config.orientationLongName()));
                                    return 1;
                                })
                                .then(ClientCommandManager.argument("side", StringArgumentType.word())
                                        .executes(ctx -> {
                                            String s = StringArgumentType.getString(ctx, "side").trim().toLowerCase();
                                            switch (s) {
                                                case "portrait", "port" -> config.orientation = BridgeProtocol.ORIENT_PORTRAIT;
                                                case "left", "l", "landl" -> config.orientation = BridgeProtocol.ORIENT_LANDSCAPE_LEFT;
                                                case "right", "r", "landr" -> config.orientation = BridgeProtocol.ORIENT_LANDSCAPE_RIGHT;
                                                default -> {
                                                    ctx.getSource().sendError(Text.literal("[iOS-MC] Sides: portrait | left | right"));
                                                    return 0;
                                                }
                                            }
                                            config.save();
                                            ctx.getSource().sendFeedback(Text.literal("[iOS-MC] iPhone orientation: " + config.orientationLongName()));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("fps")
                                .then(ClientCommandManager.argument("handheld", IntegerArgumentType.integer(5, 60))
                                        .then(ClientCommandManager.argument("fullscreen", IntegerArgumentType.integer(10, 60))
                                                .executes(ctx -> {
                                                    config.handheldFps = IntegerArgumentType.getInteger(ctx, "handheld");
                                                    config.fullscreenFps = IntegerArgumentType.getInteger(ctx, "fullscreen");
                                                    config.save();
                                                    ctx.getSource().sendFeedback(Text.literal(
                                                            "[iOS-MC] Target FPS set: handheld=" + config.handheldFps
                                                                    + " fullscreen=" + config.fullscreenFps));
                                                    return 1;
                                                }))))
                        .then(ClientCommandManager.literal("flipy").executes(ctx -> {
                            config.flipY = !config.flipY;
                            config.save();
                            ctx.getSource().sendFeedback(Text.literal("[iOS-MC] flipY=" + config.flipY));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("reconnect").executes(ctx -> {
                            bridge.reconnect();
                            ctx.getSource().sendFeedback(Text.literal("[iOS-MC] Reconnecting..."));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("status").executes(ctx -> {
                            ctx.getSource().sendFeedback(Text.literal(
                                    "[iOS-MC] " + bridge.status()
                                            + " | finish=" + config.resolvedColor().displayName
                                            + " | audio=" + (config.bridgeAudio ? "on" : "mute")
                                            + " | mic=" + config.micModeSummary()
                                            + " | orient=" + config.orientationShortLabel()
                                            + " | frames=" + bridge.rxFrames()
                                            + " | fps=" + bridge.rxFps()
                                            + " | rtt=" + (bridge.rttMs() >= 0 ? bridge.rttMs() + "ms" : "n/a")
                                            + " | reconnects=" + bridge.reconnectCount()
                                            + " | native=" + bridge.nativeWidth() + "x" + bridge.nativeHeight()));
                            return 1;
                        }))));
    }
}
