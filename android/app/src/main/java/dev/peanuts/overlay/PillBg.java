package dev.peanuts.overlay;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * PEANUTS: the overlay pill's background (Hud.margins sets it on the stats block's view), in the in-game menu's look (dev.peanuts.ingame.Look, as the side
 * panel and the bottom screen stats): a flat round-ended shape in the panel's grey with its hairline edge. No gradient or glow, so the game stays first.
 * The table has the same background with firmer corners ({@code radius} px; negative: round ends).
 */
final class PillBg extends Drawable {
    /** Look.SHEET at about 90 %, Look.HAIRLINE */
    private static final int FILL = (dev.peanuts.ingame.Look.SHEET & 0xFFFFFF) | 0xE6000000, EDGE = dev.peanuts.ingame.Look.HAIRLINE;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int alpha = 255;
    final float radius;

    PillBg(float radius) { this.radius = radius; line.setStyle(Paint.Style.STROKE); }

    /** zn51: MangoHud's background, #020202 at 50 % (background_color, background_alpha), square, no edge; the bar (radius &lt; 0) has none, its text is outlined */
    private static final int DECK = 0x80020202;

    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        if (b.isEmpty() || radius < 0) return;
        fill.setColor(DECK);
        fill.setAlpha(Math.round(((DECK >>> 24) & 255) * alpha / 255f));
        c.drawRoundRect(new RectF(b), radius, radius, fill);
    }

    @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter f) { fill.setColorFilter(f); line.setColorFilter(f); invalidateSelf(); }
    @SuppressWarnings("deprecation")
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
