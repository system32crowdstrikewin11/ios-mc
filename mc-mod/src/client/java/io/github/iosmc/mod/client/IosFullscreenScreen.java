// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.mod.client;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.iosmc.mod.BridgeProtocol;
import io.github.iosmc.mod.IosPhoneColor;
import io.github.iosmc.mod.client.texture.IosScreenTexture;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/**
 * Interactive fullscreen iPhone 14 screen with rounded chassis frame, alpha-blended rounded iOS
 * display + notch, direct touch/mouse tap & drag, Volume/Home/Switcher/Back/Control Center/Notifs,
 * live finish color switcher, and smooth continuous WASD/Arrow cursor navigation.
 */
public final class IosFullscreenScreen extends Screen {
    private static final float ASPECT = 640f / 1384f;

    private final BridgeClient bridge;
    private final IosScreenTexture texture;
    private final IosMcConfig config;

    private int scrX, scrY, scrW, scrH;
    private boolean pointerDown;
    private float lastNormX = 0.5f, lastNormY = 0.5f;

    // Smooth virtual cursor for pure Minecraft keyboard navigation (WASD/Arrows + Space/Enter)
    private boolean virtualCursorActive;
    private float cursorX = 0.5f, cursorY = 0.5f;
    private boolean keyTouching;
    private boolean holdUp, holdDown, holdLeft, holdRight, holdSlow;
    private long lastFrameNs;
    private long lastCursorDragNs;

    private ButtonWidget colorBtn;
    private ButtonWidget audioBtn;

    public IosFullscreenScreen(BridgeClient bridge, IosScreenTexture texture, IosMcConfig config) {
        super(Text.literal("iOS-MC Fullscreen"));
        this.bridge = bridge;
        this.texture = texture;
        this.config = config;
    }

    @Override
    protected void init() {
        lastFrameNs = System.nanoTime();
        int marginY = 14;
        scrH = Math.max(120, this.height - marginY * 2);
        scrW = Math.round(scrH * ASPECT);
        int maxW = this.width - 210;
        if (scrW > maxW && maxW > 80) {
            scrW = maxW;
            scrH = Math.round(scrW / ASPECT);
        }
        scrX = (this.width - scrW) / 2;
        scrY = (this.height - scrH) / 2;

        int btnW = 92;
        int btnH = 18;
        int gap = 21;
        int rightX = Math.min(this.width - btnW - 6, scrX + scrW + 14);
        int y = scrY;

        addDrawableChild(ButtonWidget.builder(Text.literal("Home"), b -> bridge.tapHome())
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Swipe Home"), b ->
                bridge.performSwipe(0.5f, 0.99f, 0.5f, 0.55f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Switcher"), b ->
                bridge.performSwipe(0.5f, 0.99f, 0.5f, 0.65f, 8, 14, 180))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b ->
                bridge.performSwipe(0.01f, 0.5f, 0.65f, 0.5f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Ctrl Center"), b ->
                bridge.performSwipe(0.86f, 0.02f, 0.86f, 0.42f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Notifs"), b ->
                bridge.performSwipe(0.18f, 0.02f, 0.18f, 0.48f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        int halfW = (btnW - 4) / 2;
        addDrawableChild(ButtonWidget.builder(Text.literal("Vol +"), b -> bridge.tapVolumeUp())
                .dimensions(rightX, y, halfW, btnH).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Vol -"), b -> bridge.tapVolumeDown())
                .dimensions(rightX + halfW + 4, y, halfW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Lock/Wake"), b -> bridge.tapPower())
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap + 3;
        addDrawableChild(ButtonWidget.builder(Text.literal("Close"), b -> close())
                .dimensions(rightX, y, btnW, btnH).build());

        // Left-side compact quick settings below status readout
        int leftX = 8;
        int ly = Math.max(82, scrY + scrH - 86);
        colorBtn = addDrawableChild(ButtonWidget.builder(
                Text.literal("Finish: " + config.resolvedColor().displayName), b -> {
                    IosPhoneColor next = config.resolvedColor().next();
                    config.phoneColor = next.id;
                    config.save();
                    b.setMessage(Text.literal("Finish: " + next.displayName));
                }).dimensions(leftX, ly, btnW, btnH).build());
        ly += gap;
        audioBtn = addDrawableChild(ButtonWidget.builder(
                Text.literal("Audio: " + (config.bridgeAudio ? "On" : "Mute")), b -> {
                    config.bridgeAudio = !config.bridgeAudio;
                    config.save();
                    b.setMessage(Text.literal("Audio: " + (config.bridgeAudio ? "On" : "Mute")));
                }).dimensions(leftX, ly, btnW, btnH).build());
        ly += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Paste Token"), b -> {
            if (client != null) {
                String clip = client.keyboard.getClipboard();
                if (clip != null && !clip.trim().isEmpty()) {
                    config.token = clip.trim();
                    config.save();
                    bridge.reconnect();
                }
            }
        }).dimensions(leftX, ly, btnW, btnH).build());
        ly += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Flip Y"), b -> {
            config.flipY = !config.flipY;
            config.save();
        }).dimensions(leftX, ly, btnW, btnH).build());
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
        updateSmoothCursor();
        super.render(context, mouseX, mouseY, delta);

        IosPhoneColor color = config.resolvedColor();
        int railPad = Math.max(6, Math.round(scrW * 0.042f));
        int bezelPad = Math.max(4, railPad - 2);
        int outerR = Math.max(10, Math.round((scrW + railPad * 2) * 0.142f));
        int innerR = Math.max(8, outerR - 2);

        // Tactile side button nubs outside the aluminum rails
        int btnT = 2;
        int btnColor = color.buttonArgb();
        int leftEdge = scrX - railPad - btnT;
        int rightEdge = scrX + scrW + railPad;
        context.fill(leftEdge, scrY + Math.round(scrH * 0.17f), leftEdge + btnT, scrY + Math.round(scrH * 0.21f), btnColor);
        context.fill(leftEdge, scrY + Math.round(scrH * 0.25f), leftEdge + btnT, scrY + Math.round(scrH * 0.33f), btnColor);
        context.fill(leftEdge, scrY + Math.round(scrH * 0.35f), leftEdge + btnT, scrY + Math.round(scrH * 0.43f), btnColor);
        context.fill(rightEdge, scrY + Math.round(scrH * 0.27f), rightEdge + btnT, scrY + Math.round(scrH * 0.39f), btnColor);

        // Outer anodized aluminum chassis + inner black OLED glass bezel (rounded iPhone 14 profile)
        fillRoundedRect(context, scrX - railPad, scrY - railPad, scrW + railPad * 2, scrH + railPad * 2,
                outerR, color.railArgb());
        fillRoundedRect(context, scrX - bezelPad, scrY - bezelPad, scrW + bezelPad * 2, scrH + bezelPad * 2,
                innerR, 0xFF0A0A0C);

        // Live alpha-blended rounded iOS display + iPhone 14 notch
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        context.drawTexture(texture.id(), scrX, scrY, 0f, 0f, scrW, scrH, scrW, scrH);
        RenderSystem.disableBlend();

        // Virtual cursor reticle if navigating with Minecraft WASD/arrow controls
        if (virtualCursorActive) {
            int cx = scrX + Math.round(cursorX * scrW);
            int cy = scrY + Math.round(cursorY * scrH);
            int col = keyTouching ? 0xFF38BDF8 : 0xFFFFFFFF;
            context.fill(cx - 5, cy - 1, cx + 6, cy + 2, col);
            context.fill(cx - 1, cy - 5, cx + 2, cy + 6, col);
        }

        // Compact status HUD on top-left
        int leftX = 8;
        int ty = 10;
        context.drawTextWithShadow(textRenderer, Text.literal("iOS-MC · iPhone 14"), leftX, ty, 0xFF38BDF8);
        ty += 12;
        context.drawTextWithShadow(textRenderer, Text.literal(bridge.status()), leftX, ty,
                bridge.isConnected() ? 0xFF4ADE80 : 0xFFFBBF24);
        ty += 12;
        String rtt = bridge.rttMs() >= 0 ? (" · " + bridge.rttMs() + "ms") : "";
        String stats = texture.width() + "x" + texture.height() + " · " + bridge.rxFps() + " fps" + rtt;
        context.drawTextWithShadow(textRenderer, Text.literal(stats), leftX, ty, 0xFFD1D5DB);
        ty += 13;
        context.drawTextWithShadow(textRenderer, Text.literal("WASD: Cursor · Shift: Slow"), leftX, ty, 0xFF9CA3AF);
        ty += 10;
        context.drawTextWithShadow(textRenderer, Text.literal("Space: Tap/Drag · H: Home"), leftX, ty, 0xFF9CA3AF);
    }

    private void updateSmoothCursor() {
        long now = System.nanoTime();
        float dt = Math.min(0.05f, Math.max(0f, (now - lastFrameNs) / 1_000_000_000f));
        lastFrameNs = now;

        float dx = (holdRight ? 1f : 0f) - (holdLeft ? 1f : 0f);
        float dy = (holdDown ? 1f : 0f) - (holdUp ? 1f : 0f);
        if (dx == 0f && dy == 0f) return;

        float len = (float) Math.hypot(dx, dy);
        float speed = holdSlow ? 0.22f : 0.68f;
        virtualCursorActive = true;
        cursorX = BridgeProtocol.clamp01(cursorX + (dx / len) * speed * dt);
        cursorY = BridgeProtocol.clamp01(cursorY + (dy / len) * speed * dt);
        if (keyTouching && (now - lastCursorDragNs) >= 16_000_000L) {
            lastCursorDragNs = now;
            bridge.sendTouch(0, BridgeProtocol.TOUCH_MOVE, cursorX, cursorY);
        }
    }

    private static void fillRoundedRect(DrawContext ctx, int x, int y, int w, int h, int radius, int argb) {
        int r = Math.min(radius, Math.min(w / 2, h / 2));
        if (r <= 1) {
            ctx.fill(x, y, x + w, y + h, argb);
            return;
        }
        // Center solid band
        ctx.fill(x, y + r, x + w, y + h - r, argb);
        // Rounded top and bottom caps (1px horizontal strips)
        for (int dy = 0; dy < r; dy++) {
            float cy = (r - 0.5f) - dy;
            int inset = r - (int) Math.round(Math.sqrt(Math.max(0.0, (double) r * r - cy * cy)));
            ctx.fill(x + inset, y + dy, x + w - inset, y + dy + 1, argb);
            ctx.fill(x + inset, y + h - 1 - dy, x + w - inset, y + h - dy, argb);
        }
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
        if (keyCode == GLFW.GLFW_KEY_LEFT_SHIFT || keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT) {
            holdSlow = true;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_W || keyCode == GLFW.GLFW_KEY_UP) {
            holdUp = true;
            virtualCursorActive = true;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_S || keyCode == GLFW.GLFW_KEY_DOWN) {
            holdDown = true;
            virtualCursorActive = true;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_A || keyCode == GLFW.GLFW_KEY_LEFT) {
            holdLeft = true;
            virtualCursorActive = true;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_D || keyCode == GLFW.GLFW_KEY_RIGHT) {
            holdRight = true;
            virtualCursorActive = true;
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
        if (keyCode == GLFW.GLFW_KEY_EQUAL || keyCode == GLFW.GLFW_KEY_KP_ADD) {
            bridge.tapVolumeUp();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_MINUS || keyCode == GLFW.GLFW_KEY_KP_SUBTRACT) {
            bridge.tapVolumeDown();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_LEFT_SHIFT || keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT) {
            holdSlow = false;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_W || keyCode == GLFW.GLFW_KEY_UP) {
            holdUp = false;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_S || keyCode == GLFW.GLFW_KEY_DOWN) {
            holdDown = false;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_A || keyCode == GLFW.GLFW_KEY_LEFT) {
            holdLeft = false;
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_D || keyCode == GLFW.GLFW_KEY_RIGHT) {
            holdRight = false;
            return true;
        }
        if ((keyCode == GLFW.GLFW_KEY_SPACE || keyCode == GLFW.GLFW_KEY_ENTER) && keyTouching) {
            keyTouching = false;
            bridge.sendTouch(0, BridgeProtocol.TOUCH_UP, cursorX, cursorY);
            return true;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public void removed() {
        holdUp = holdDown = holdLeft = holdRight = holdSlow = false;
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
