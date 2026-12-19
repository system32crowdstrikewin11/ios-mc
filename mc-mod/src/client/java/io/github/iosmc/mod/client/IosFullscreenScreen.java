// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import io.github.iosmc.mod.BridgeProtocol;
import io.github.iosmc.mod.client.texture.IosScreenTexture;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/**
 * Interactive fullscreen iOS screen supporting direct touch/mouse tap & drag,
 * swipe gestures, Home/Back/Switcher/Power controls, and WASD/keyboard cursor navigation.
 */
public final class IosFullscreenScreen extends Screen {
    private static final float ASPECT = 640f / 1384f;

    private final BridgeClient bridge;
    private final IosScreenTexture texture;
    private final IosMcConfig config;

    private int scrX, scrY, scrW, scrH;
    private boolean pointerDown;
    private float lastNormX = 0.5f, lastNormY = 0.5f;

    // Virtual cursor for pure Minecraft keyboard navigation (WASD + Space/Enter)
    private boolean virtualCursorActive;
    private float cursorX = 0.5f, cursorY = 0.5f;
    private boolean keyTouching;

    public IosFullscreenScreen(BridgeClient bridge, IosScreenTexture texture, IosMcConfig config) {
        super(Text.literal("iOS-MC Fullscreen"));
        this.bridge = bridge;
        this.texture = texture;
        this.config = config;
    }

    @Override
    protected void init() {
        int marginY = 14;
        scrH = Math.max(120, this.height - marginY * 2);
        scrW = Math.round(scrH * ASPECT);
        int maxW = this.width - 130;
        if (scrW > maxW && maxW > 80) {
            scrW = maxW;
            scrH = Math.round(scrW / ASPECT);
        }
        scrX = (this.width - scrW) / 2;
        scrY = (this.height - scrH) / 2;

        int btnW = 92;
        int btnH = 20;
        int rightX = Math.min(this.width - btnW - 6, scrX + scrW + 12);
        int y = scrY;

        addDrawableChild(ButtonWidget.builder(Text.literal("Home"), b -> bridge.tapHome())
                .dimensions(rightX, y, btnW, btnH).build());
        y += 24;
        addDrawableChild(ButtonWidget.builder(Text.literal("Swipe Home"), b ->
                bridge.performSwipe(0.5f, 0.99f, 0.5f, 0.55f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += 24;
        addDrawableChild(ButtonWidget.builder(Text.literal("Switcher"), b ->
                bridge.performSwipe(0.5f, 0.99f, 0.5f, 0.65f, 8, 14, 180))
                .dimensions(rightX, y, btnW, btnH).build());
        y += 24;
        addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b ->
                bridge.performSwipe(0.01f, 0.5f, 0.65f, 0.5f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += 24;
        addDrawableChild(ButtonWidget.builder(Text.literal("Lock/Wake"), b -> bridge.tapPower())
                .dimensions(rightX, y, btnW, btnH).build());
        y += 28;
        addDrawableChild(ButtonWidget.builder(Text.literal("Paste Token"), b -> {
            if (client != null) {
                String clip = client.keyboard.getClipboard();
                if (clip != null && !clip.trim().isEmpty()) {
                    config.token = clip.trim();
                    config.save();
                    bridge.reconnect();
                }
            }
        }).dimensions(rightX, y, btnW, btnH).build());
        y += 24;
        addDrawableChild(ButtonWidget.builder(Text.literal("Flip Y"), b -> {
            config.flipY = !config.flipY;
            config.save();
        }).dimensions(rightX, y, btnW, btnH).build());
        y += 24;
        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
                .dimensions(rightX, y, btnW, btnH).build());
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        // Override 1.21.1's default Menu Background Blur so the live iOS texture stays sharp.
        context.fill(0, 0, this.width, this.height, 0xB8000000);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);

        // Phone bezel around screen
        int pad = 5;
        context.fill(scrX - pad, scrY - pad, scrX + scrW + pad, scrY + scrH + pad, 0xFF1A1C22);
        context.drawBorder(scrX - pad, scrY - pad, scrW + pad * 2, scrH + pad * 2, 0xFF525866);

        // Live iOS texture
        context.drawTexture(texture.id(), scrX, scrY, 0f, 0f, scrW, scrH, scrW, scrH);

        // Virtual cursor reticle if navigating with Minecraft WASD/arrow controls
        if (virtualCursorActive) {
            int cx = scrX + Math.round(cursorX * scrW);
            int cy = scrY + Math.round(cursorY * scrH);
            int col = keyTouching ? 0xFF38BDF8 : 0xFFFFFFFF;
            context.fill(cx - 5, cy - 1, cx + 6, cy + 2, col);
            context.fill(cx - 1, cy - 5, cx + 2, cy + 6, col);
        }

        // Compact status line on left
        int leftX = 8;
        int ty = 10;
        context.drawTextWithShadow(textRenderer, Text.literal("iOS-MC Bridge"), leftX, ty, 0xFF38BDF8);
        ty += 12;
        context.drawTextWithShadow(textRenderer, Text.literal(bridge.status()), leftX, ty,
                bridge.isConnected() ? 0xFF4ADE80 : 0xFFFBBF24);
        ty += 12;
        String stats = texture.width() + "x" + texture.height() + " · " + bridge.rxFps() + " fps";
        context.drawTextWithShadow(textRenderer, Text.literal(stats), leftX, ty, 0xFFD1D5DB);
        ty += 14;
        context.drawTextWithShadow(textRenderer, Text.literal("WASD: Cursor · Space: Tap"), leftX, ty, 0xFF9CA3AF);
        ty += 10;
        context.drawTextWithShadow(textRenderer, Text.literal("H: Home · Esc: Close"), leftX, ty, 0xFF9CA3AF);
    }

    private boolean insideScreen(double mx, double my) {
        return mx >= scrX && mx <= scrX + scrW && my >= scrY && my <= scrY + scrH;
    }

    private float normX(double mx) {
        return BridgeProtocol.clamp01((float) ((mx - scrX) / (double) scrW));
    }

    private float normY(double my) {
        return BridgeProtocol.clamp01((float) ((my - scrY) / (double) scrH));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && insideScreen(mouseX, mouseY)) {
            virtualCursorActive = false;
            pointerDown = true;
            lastNormX = normX(mouseX);
            lastNormY = normY(mouseY);
            bridge.sendTouch(0, BridgeProtocol.TOUCH_DOWN, lastNormX, lastNormY);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (pointerDown && button == 0) {
            lastNormX = normX(mouseX);
            lastNormY = normY(mouseY);
            bridge.sendTouch(0, BridgeProtocol.TOUCH_MOVE, lastNormX, lastNormY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (pointerDown && button == 0) {
            pointerDown = false;
            lastNormX = normX(mouseX);
            lastNormY = normY(mouseY);
            bridge.sendTouch(0, BridgeProtocol.TOUCH_UP, lastNormX, lastNormY);
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (insideScreen(mouseX, mouseY) && Math.abs(verticalAmount) > 0.01) {
            float x = normX(mouseX);
            float y = normY(mouseY);
            float dy = verticalAmount > 0 ? 0.16f : -0.16f;
            bridge.performSwipe(x, y, x, BridgeProtocol.clamp01(y + dy), 5, 10, 0);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        float step = 0.04f;
        if (keyCode == GLFW.GLFW_KEY_W || keyCode == GLFW.GLFW_KEY_UP) {
            moveCursor(0f, -step);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_S || keyCode == GLFW.GLFW_KEY_DOWN) {
            moveCursor(0f, step);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_A || keyCode == GLFW.GLFW_KEY_LEFT) {
            moveCursor(-step, 0f);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_D || keyCode == GLFW.GLFW_KEY_RIGHT) {
            moveCursor(step, 0f);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_SPACE || keyCode == GLFW.GLFW_KEY_ENTER) {
            virtualCursorActive = true;
            if (!keyTouching) {
                keyTouching = true;
                bridge.sendTouch(0, BridgeProtocol.TOUCH_DOWN, cursorX, cursorY);
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_H) {
            bridge.tapHome();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == GLFW.GLFW_KEY_SPACE || keyCode == GLFW.GLFW_KEY_ENTER) && keyTouching) {
            keyTouching = false;
            bridge.sendTouch(0, BridgeProtocol.TOUCH_UP, cursorX, cursorY);
            return true;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    private void moveCursor(float dx, float dy) {
        virtualCursorActive = true;
        cursorX = BridgeProtocol.clamp01(cursorX + dx);
        cursorY = BridgeProtocol.clamp01(cursorY + dy);
        if (keyTouching) {
            bridge.sendTouch(0, BridgeProtocol.TOUCH_MOVE, cursorX, cursorY);
        }
    }

    @Override
    public void removed() {
        if (pointerDown) {
            pointerDown = false;
            bridge.sendTouch(0, BridgeProtocol.TOUCH_CANCEL, lastNormX, lastNormY);
        }
        if (keyTouching) {
            keyTouching = false;
            bridge.sendTouch(0, BridgeProtocol.TOUCH_CANCEL, cursorX, cursorY);
        }
        super.removed();
    }
}
