// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.iosmc.companion;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

/**
 * Original geometric handheld-in-voxel boot animation for iOS-MC Companion.
 * Keeps the exact static API expected by PanelView.java without using iDroid's trademark artwork.
 */
final class BootAnimation {
    static final float INTRO = 2.0f;
    static final float WIDTH = 200f, TOP = -120f, BOTTOM = 90f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frame = new RectF();
    private final RectF screen = new RectF();

    BootAnimation() {
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(7f);
    }

    void draw(Canvas c, float cx, float cy, float unit, float t) {
        c.save();
        c.translate(cx, cy);
        c.scale(unit, unit);

        float alpha = Math.max(0f, Math.min(1f, t / 0.5f));
        float pulse = 0.5f + 0.5f * (float) Math.sin(t * 3.5f);

        // Voxel outer diamond-cube accent
        stroke.setColor(0xFF38BDF8);
        stroke.setAlpha((int) (180 * alpha));
        c.drawRoundRect(-82f, -96f, 82f, 68f, 22f, 22f, stroke);

        // Minimal handheld phone silhouette
        fill.setColor(0xFF1C1C1E);
        fill.setAlpha((int) (255 * alpha));
        frame.set(-42f, -72f, 42f, 52f);
        c.drawRoundRect(frame, 14f, 14f, fill);

        stroke.setColor(0xFFF5F5F7);
        stroke.setAlpha((int) (235 * alpha));
        stroke.setStrokeWidth(4.5f);
        c.drawRoundRect(frame, 14f, 14f, stroke);

        // Glowing screen area
        fill.setColor(0xFF0EA5E9);
        fill.setAlpha((int) ((90 + 95 * pulse) * alpha));
        screen.set(-34f, -60f, 34f, 40f);
        c.drawRoundRect(screen, 8f, 8f, fill);

        // Top pill speaker / island bar
        fill.setColor(0xFF0B0F19);
        fill.setAlpha((int) (240 * alpha));
        c.drawRoundRect(-12f, -54f, 12f, -47f, 3.5f, 3.5f, fill);

        stroke.setStrokeWidth(7f);
        c.restore();
    }
}
