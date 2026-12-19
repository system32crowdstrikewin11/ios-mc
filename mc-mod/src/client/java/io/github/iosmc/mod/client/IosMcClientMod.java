// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import io.github.iosmc.mod.IosMcMod;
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

    private static KeyBinding openFullscreenKey;
    private static KeyBinding homeKey;

    @Override
    public void onInitializeClient() {
        config = IosMcConfig.load();
        bridge = new BridgeClient(config);
        screenTexture = new IosScreenTexture();

        IosPhoneItem.clientOpenScreenHook = IosMcClientMod::openFullscreen;
        BuiltinItemRendererRegistry.INSTANCE.register(IosMcMod.IPHONE_ITEM, new IosPhoneItemRenderer(screenTexture));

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
            if (fullscreen) {
                bridge.requestStream(config.fullscreenWidth, config.fullscreenHeight, config.fullscreenFps);
            } else if (handheld) {
                bridge.requestStream(config.handheldWidth, config.handheldHeight, config.handheldFps);
            } else {
                bridge.requestStream(0, 0, 0);
            }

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
                                            + " | frames=" + bridge.rxFrames()
                                            + " | fps=" + bridge.rxFps()
                                            + " | native=" + bridge.nativeWidth() + "x" + bridge.nativeHeight()));
                            return 1;
                        }))));
    }
}
