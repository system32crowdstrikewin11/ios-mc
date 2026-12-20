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
import net.minecraft.util.math.RotationAxis;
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
    private int lastNatW, lastNatH;
    private boolean pointerDown;
    private float lastVisualX = 0.5f, lastVisualY = 0.5f;

    // Smooth virtual cursor for pure Minecraft keyboard navigation (WASD/Arrows + Space/Enter)
    private boolean virtualCursorActive;
    private float cursorX = 0.5f, cursorY = 0.5f;
    private boolean keyTouching;
    private boolean holdUp, holdDown, holdLeft, holdRight, holdSlow;
    private long lastFrameNs;
    private long lastCursorDragNs;

    private ButtonWidget colorBtn;
    private ButtonWidget audioBtn;
    private ButtonWidget rotateBtn;
    private ButtonWidget padBtn;

    // Virtual Gamepad Play Mode for Minecraft Bedrock inside iOS
    private boolean padMode;
    private int gpButtons;
    private float gpRx, gpRy, gpLt, gpRt;
    private double lastDragX, lastDragY;
    private boolean lookDragging;

    public IosFullscreenScreen(BridgeClient bridge, IosScreenTexture texture, IosMcConfig config) {
        super(Text.literal("iOS-MC Fullscreen"));
        this.bridge = bridge;
        this.texture = texture;
        this.config = config;
    }

    @Override
    protected void init() {
        lastFrameNs = System.nanoTime();
        int btnW = 92;
        int btnH = 18;
        int gap = 21;
        int sideMargin = btnW + 20;
        int availW = Math.max(110, this.width - sideMargin * 2);
        int availH = Math.max(100, this.height - 28);

        int nw = bridge.nativeWidth();
        int nh = bridge.nativeHeight();
        lastNatW = nw;
        lastNatH = nh;
        float nativeAspect = (nw > 0 && nh > 0) ? ((float) nw / (float) nh) : ASPECT;
        float targetAspect = config.isLandscape() ? (1f / nativeAspect) : nativeAspect;
        scrH = availH;
        scrW = Math.round(scrH * targetAspect);
        if (scrW > availW) {
            scrW = availW;
            scrH = Math.max(76, Math.round(scrW / targetAspect));
        }
        scrX = (this.width - scrW) / 2;
        scrY = (this.height - scrH) / 2;

        int rightX = Math.min(this.width - btnW - 6, Math.max(scrX + scrW + 14, this.width - btnW - 8));
        int rightStackH = gap * 9 + 3;
        int y = Math.max(8, (this.height - rightStackH) / 2);

        addDrawableChild(ButtonWidget.builder(Text.literal("Home"), b -> bridge.tapHome())
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Swipe Home"), b ->
                performVisualSwipe(0.5f, 0.99f, 0.5f, 0.55f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Switcher"), b ->
                performVisualSwipe(0.5f, 0.99f, 0.5f, 0.65f, 8, 14, 180))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b ->
                performVisualSwipe(0.01f, 0.5f, 0.65f, 0.5f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Ctrl Center"), b ->
                performVisualSwipe(0.86f, 0.02f, 0.86f, 0.42f, 8, 12, 0))
                .dimensions(rightX, y, btnW, btnH).build());
        y += gap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Notifs"), b ->
                performVisualSwipe(0.18f, 0.02f, 0.18f, 0.48f, 8, 12, 0))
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

        // Left-side compact quick settings kept clear of MojoLauncher's bottom-left GUI button
        int leftX = 8;
        int lBtnH = 17;
        int lGap = 19;
        int ly = Math.max(66, this.height - (lGap * 7) - 26);
        padBtn = addDrawableChild(ButtonWidget.builder(
                Text.literal(padMode ? "Play: Pad ON" : "Play: Touch"), b -> togglePadMode())
                .dimensions(leftX, ly, btnW, lBtnH).build());
        ly += lGap;
        colorBtn = addDrawableChild(ButtonWidget.builder(
                Text.literal("Finish: " + config.resolvedColor().displayName), b -> {
                    IosPhoneColor next = config.resolvedColor().next();
                    config.phoneColor = next.id;
                    config.save();
                    b.setMessage(Text.literal("Finish: " + next.displayName));
                }).dimensions(leftX, ly, btnW, lBtnH).build());
        ly += lGap;
        audioBtn = addDrawableChild(ButtonWidget.builder(
                Text.literal("Spkr: " + (config.bridgeAudio ? "On" : "Mute")), b -> {
                    config.bridgeAudio = !config.bridgeAudio;
                    config.save();
                    b.setMessage(Text.literal("Spkr: " + (config.bridgeAudio ? "On" : "Mute")));
                }).dimensions(leftX, ly, btnW, lBtnH).build());
        ly += lGap;
        addDrawableChild(ButtonWidget.builder(
                Text.literal("Mic: " + (config.micReal ? "On" : "Mute")), b -> {
                    config.micReal = !config.micReal;
                    config.save();
                    b.setMessage(Text.literal("Mic: " + (config.micReal ? "On" : "Mute")));
                }).dimensions(leftX, ly, btnW, lBtnH).build());
        ly += lGap;
        addDrawableChild(ButtonWidget.builder(
                Text.literal("GameMic: " + (config.micGameAudio ? "On" : "Off")), b -> {
                    config.micGameAudio = !config.micGameAudio;
                    config.save();
                    b.setMessage(Text.literal("GameMic: " + (config.micGameAudio ? "On" : "Off")));
                }).dimensions(leftX, ly, btnW, lBtnH).build());
        ly += lGap;
        rotateBtn = addDrawableChild(ButtonWidget.builder(
                Text.literal("Orient: " + config.orientationShortLabel()), b -> toggleLandscape())
                .dimensions(leftX, ly, btnW, lBtnH).build());
        ly += lGap;
        addDrawableChild(ButtonWidget.builder(Text.literal("Paste"), b -> {
            if (client != null) {
                String clip = client.keyboard.getClipboard();
                if (clip != null && !clip.trim().isEmpty()) {
                    config.token = clip.trim();
                    config.save();
                    bridge.reconnect();
                }
            }
        }).dimensions(leftX, ly, halfW, lBtnH).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("Flip Y"), b -> {
            config.flipY = !config.flipY;
            config.save();
        }).dimensions(leftX + halfW + 4, ly, halfW, lBtnH).build());
    }

    private void toggleLandscape() {
        config.cycleOrientation();
        config.save();
        this.clearAndInit();
    }

    private void togglePadMode() {
        padMode = !padMode;
        gpButtons = 0;
        gpRx = gpRy = gpLt = gpRt = 0f;
        lookDragging = false;
        bridge.setVirtualGamepadAttached(padMode);
        if (padMode) {
            bridge.sendGamepadState(0, 0f, 0f, 0f, 0f, 0f, 0f);
        }
        if (padBtn != null) {
            padBtn.setMessage(Text.literal(padMode ? "Play: Pad ON" : "Play: Touch"));
        }
    }

    private void pushGamepadState() {
        if (!padMode) return;
        float lx = (holdRight ? 1f : 0f) - (holdLeft ? 1f : 0f);
        float ly = (holdUp ? 1f : 0f) - (holdDown ? 1f : 0f);
        bridge.sendGamepadState(gpButtons, lx, ly, gpRx, gpRy, gpLt, gpRt);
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
        if (bridge.nativeWidth() != lastNatW || bridge.nativeHeight() != lastNatH) { this.clearAndInit(); }
        updateSmoothCursor();
        super.render(context, mouseX, mouseY, delta);

        IosPhoneColor color = config.resolvedColor();
        int shortSide = Math.min(scrW, scrH);
        int railPad = Math.max(5, Math.round(shortSide * 0.042f));
        int bezelPad = Math.max(3, railPad - 2);
        int outerR = Math.max(9, Math.round((shortSide + railPad * 2) * 0.142f));
        int innerR = Math.max(7, outerR - 2);

        // Tactile side button nubs outside the aluminum rails
        int btnT = 2;
        int btnColor = color.buttonArgb();
        if (config.orientation == BridgeProtocol.ORIENT_PORTRAIT) {
            int leftEdge = scrX - railPad - btnT;
            int rightEdge = scrX + scrW + railPad;
            context.fill(leftEdge, scrY + Math.round(scrH * 0.17f), leftEdge + btnT, scrY + Math.round(scrH * 0.21f), btnColor);
            context.fill(leftEdge, scrY + Math.round(scrH * 0.25f), leftEdge + btnT, scrY + Math.round(scrH * 0.33f), btnColor);
            context.fill(leftEdge, scrY + Math.round(scrH * 0.35f), leftEdge + btnT, scrY + Math.round(scrH * 0.43f), btnColor);
            context.fill(rightEdge, scrY + Math.round(scrH * 0.27f), rightEdge + btnT, scrY + Math.round(scrH * 0.39f), btnColor);
        } else if (config.orientation == BridgeProtocol.ORIENT_LANDSCAPE_LEFT) {
            // Landscape Left (notch on left): volume/mute on bottom rail, power on top rail
            int botEdge = scrY + scrH + railPad;
            int topEdge = scrY - railPad - btnT;
            context.fill(scrX + Math.round(scrW * 0.17f), botEdge, scrX + Math.round(scrW * 0.21f), botEdge + btnT, btnColor);
            context.fill(scrX + Math.round(scrW * 0.25f), botEdge, scrX + Math.round(scrW * 0.33f), botEdge + btnT, btnColor);
            context.fill(scrX + Math.round(scrW * 0.35f), botEdge, scrX + Math.round(scrW * 0.43f), botEdge + btnT, btnColor);
            context.fill(scrX + Math.round(scrW * 0.27f), topEdge, scrX + Math.round(scrW * 0.39f), topEdge + btnT, btnColor);
        } else {
            // Landscape Right (notch on right): volume/mute on top rail, power on bottom rail
            int botEdge = scrY + scrH + railPad;
            int topEdge = scrY - railPad - btnT;
            context.fill(scrX + Math.round(scrW * 0.79f), topEdge, scrX + Math.round(scrW * 0.83f), topEdge + btnT, btnColor);
            context.fill(scrX + Math.round(scrW * 0.67f), topEdge, scrX + Math.round(scrW * 0.75f), topEdge + btnT, btnColor);
            context.fill(scrX + Math.round(scrW * 0.57f), topEdge, scrX + Math.round(scrW * 0.65f), topEdge + btnT, btnColor);
            context.fill(scrX + Math.round(scrW * 0.61f), botEdge, scrX + Math.round(scrW * 0.73f), botEdge + btnT, btnColor);
        }

        // Outer anodized aluminum chassis + inner black OLED glass bezel (rounded iPhone 14 profile)
        fillRoundedRect(context, scrX - railPad, scrY - railPad, scrW + railPad * 2, scrH + railPad * 2,
                outerR, color.railArgb());
        fillRoundedRect(context, scrX - bezelPad, scrY - bezelPad, scrW + bezelPad * 2, scrH + bezelPad * 2,
                innerR, 0xFF0A0A0C);

        // Live alpha-blended rounded iOS display + iPhone 14 notch
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        if (!config.isLandscape()) {
            context.drawTexture(texture.id(), scrX, scrY, 0f, 0f, scrW, scrH, scrW, scrH);
        } else {
            context.getMatrices().push();
            context.getMatrices().translate(scrX + scrW * 0.5f, scrY + scrH * 0.5f, 0f);
            context.getMatrices().multiply(config.isLandscapeRight()
                    ? RotationAxis.POSITIVE_Z.rotationDegrees(90f)
                    : RotationAxis.NEGATIVE_Z.rotationDegrees(90f));
            context.drawTexture(texture.id(), -scrH / 2, -scrW / 2, 0f, 0f, scrH, scrW, scrH, scrW);
            context.getMatrices().pop();
        }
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
        context.drawTextWithShadow(textRenderer, Text.literal("WASD:Move · R:Rot"), leftX, ty, 0xFF9CA3AF);
        ty += 10;
        context.drawTextWithShadow(textRenderer, Text.literal("Space:Tap · H:Home"), leftX, ty, 0xFF9CA3AF);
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
            sendVisualTouch(BridgeProtocol.TOUCH_MOVE, cursorX, cursorY);
        }
    }

    private float visualToIosX(float vx, float vy) {
        if (config.orientation == BridgeProtocol.ORIENT_LANDSCAPE_LEFT) return BridgeProtocol.clamp01(1f - vy);
        if (config.orientation == BridgeProtocol.ORIENT_LANDSCAPE_RIGHT) return BridgeProtocol.clamp01(vy);
        return BridgeProtocol.clamp01(vx);
    }

    private float visualToIosY(float vx, float vy) {
        if (config.orientation == BridgeProtocol.ORIENT_LANDSCAPE_LEFT) return BridgeProtocol.clamp01(vx);
        if (config.orientation == BridgeProtocol.ORIENT_LANDSCAPE_RIGHT) return BridgeProtocol.clamp01(1f - vx);
        return BridgeProtocol.clamp01(vy);
    }

    private void sendVisualTouch(int action, float vx, float vy) {
        bridge.sendTouch(0, action, visualToIosX(vx, vy), visualToIosY(vx, vy));
    }

    private void performVisualSwipe(float vx0, float vy0, float vx1, float vy1, int steps, int stepMs, int holdMs) {
        bridge.performSwipe(
                visualToIosX(vx0, vy0), visualToIosY(vx0, vy0),
                visualToIosX(vx1, vy1), visualToIosY(vx1, vy1),
                steps, stepMs, holdMs);
    }

    private static void fillRoundedRect(DrawContext ctx, int x, int y, int w, int h, int radius, int argb) {
        int r = Math.min(radius, Math.min(w / 2, h / 2));
        if (r <= 1) {
            ctx.fill(x, y, x + w, y + h, argb);
            return;
        }
        ctx.fill(x, y + r, x + w, y + h - r, argb);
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
        if (padMode && insideScreen(mouseX, mouseY)) {
            if (button == 0) {
                gpRt = 1f;
                lookDragging = true;
                lastDragX = mouseX;
                lastDragY = mouseY;
                pushGamepadState();
                return true;
            }
            if (button == 1) {
                gpLt = 1f;
                pushGamepadState();
                return true;
            }
        }
        if (button == 0 && insideScreen(mouseX, mouseY)) {
            virtualCursorActive = false;
            pointerDown = true;
            lastVisualX = normX(mouseX);
            lastVisualY = normY(mouseY);
            sendVisualTouch(BridgeProtocol.TOUCH_DOWN, lastVisualX, lastVisualY);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (padMode && lookDragging && button == 0) {
            float dx = (float) (mouseX - lastDragX);
            float dy = (float) (mouseY - lastDragY);
            lastDragX = mouseX;
            lastDragY = mouseY;
            gpRx = BridgeProtocol.clampAxis(dx * 0.08f);
            gpRy = BridgeProtocol.clampAxis(-dy * 0.08f);
            pushGamepadState();
            return true;
        }
        if (pointerDown && button == 0) {
            lastVisualX = normX(mouseX);
            lastVisualY = normY(mouseY);
            sendVisualTouch(BridgeProtocol.TOUCH_MOVE, lastVisualX, lastVisualY);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (padMode) {
            if (button == 0) {
                gpRt = 0f;
                lookDragging = false;
                gpRx = 0f;
                gpRy = 0f;
                pushGamepadState();
                return true;
            }
            if (button == 1) {
                gpLt = 0f;
                pushGamepadState();
                return true;
            }
        }
        if (pointerDown && button == 0) {
            pointerDown = false;
            lastVisualX = normX(mouseX);
            lastVisualY = normY(mouseY);
            sendVisualTouch(BridgeProtocol.TOUCH_UP, lastVisualX, lastVisualY);
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (padMode && Math.abs(verticalAmount) > 0.01) {
            int btn = verticalAmount > 0 ? BridgeProtocol.GP_LB : BridgeProtocol.GP_RB;
            gpButtons |= btn;
            pushGamepadState();
            gpButtons &= ~btn;
            pushGamepadState();
            return true;
        }
        if (insideScreen(mouseX, mouseY) && Math.abs(verticalAmount) > 0.01) {
            float vx = normX(mouseX);
            float vy = normY(mouseY);
            float dy = verticalAmount > 0 ? 0.16f : -0.16f;
            performVisualSwipe(vx, vy, vx, BridgeProtocol.clamp01(vy + dy), 5, 10, 0);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_P) {
            togglePadMode();
            return true;
        }
        if (padMode) {
            if (keyCode == GLFW.GLFW_KEY_W) { holdUp = true; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_S) { holdDown = true; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_A) { holdLeft = true; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_D) { holdRight = true; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_UP) { gpRy = 0.75f; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_DOWN) { gpRy = -0.75f; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_LEFT) { gpRx = -0.75f; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_RIGHT) { gpRx = 0.75f; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_SPACE) { gpButtons |= BridgeProtocol.GP_A; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_LEFT_SHIFT || keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT) { gpButtons |= BridgeProtocol.GP_B; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_E) { gpButtons |= BridgeProtocol.GP_Y; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_Q) { gpButtons |= BridgeProtocol.GP_X; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_M) { gpButtons |= BridgeProtocol.GP_MENU; pushGamepadState(); return true; }
        }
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
                sendVisualTouch(BridgeProtocol.TOUCH_DOWN, cursorX, cursorY);
            }
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_H) {
            bridge.tapHome();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_R) {
            toggleLandscape();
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
        if (padMode) {
            if (keyCode == GLFW.GLFW_KEY_W) { holdUp = false; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_S) { holdDown = false; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_A) { holdLeft = false; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_D) { holdRight = false; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_DOWN) { gpRy = 0f; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_LEFT || keyCode == GLFW.GLFW_KEY_RIGHT) { gpRx = 0f; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_SPACE) { gpButtons &= ~BridgeProtocol.GP_A; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_LEFT_SHIFT || keyCode == GLFW.GLFW_KEY_RIGHT_SHIFT) { gpButtons &= ~BridgeProtocol.GP_B; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_E) { gpButtons &= ~BridgeProtocol.GP_Y; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_Q) { gpButtons &= ~BridgeProtocol.GP_X; pushGamepadState(); return true; }
            if (keyCode == GLFW.GLFW_KEY_M) { gpButtons &= ~BridgeProtocol.GP_MENU; pushGamepadState(); return true; }
        }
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
            sendVisualTouch(BridgeProtocol.TOUCH_UP, cursorX, cursorY);
            return true;
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public void removed() {
        if (padMode) {
            padMode = false;
            bridge.sendGamepadState(0, 0f, 0f, 0f, 0f, 0f, 0f);
            bridge.setVirtualGamepadAttached(false);
        }
        holdUp = holdDown = holdLeft = holdRight = holdSlow = false;
        if (pointerDown) {
            pointerDown = false;
            sendVisualTouch(BridgeProtocol.TOUCH_CANCEL, lastVisualX, lastVisualY);
        }
        if (keyTouching) {
            keyTouching = false;
            sendVisualTouch(BridgeProtocol.TOUCH_CANCEL, cursorX, cursorY);
        }
        super.removed();
    }
}
