package dev.peanuts.overlay;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.style.ReplacementSpan;

/**
 * zn51: one piece of the overlay in the Steam Deck's look (MangoHud's defaults): a label in its category colour (GPU green, CPU blue, RAM pink, BATT orange, FPS
 * red), then cells of a white value and its unit, the unit small and raised as MangoHud's secondary font; everything in JetBrains Mono Bold (res/font, an open licence:
 * third_party/jetbrains-mono) with a black outline, so it reads over the game without a background (the bar) or on MangoHud's half-black (the table). The table's rows are {@code width}
 * ems wide with the label column {@code labelEm} and each cell's column {@code cellEm[i]}, values right-aligned in their columns, so the rows line up; the bar's
 * segments are as wide as their content ({@code width} 0). A caption row (small, no cells) is drawn at the small size. It replaces its placeholder, so Overlay.key
 * sees every change of a value or colour.
 */
final class DeckSpan extends ReplacementSpan {
    /** MangoHud's default colours (overlay_params.cpp) */
    static final int GPU = 0xFF2E9762, CPU = 0xFF2E97CB, VRAM = 0xFFAD64C1, RAM = 0xFFC26693, ENGINE = 0xFFEB5B5B, BATT = 0xFFFF9078, TEXT = 0xFFFFFFFF,
            SEPARATOR = 0xFFAD64C1, GREY = 0xFFB0B0B0;
    /** MangoHud's secondary font: 0.55 of the main size; the room at the table's sides and between cells, in ems */
    static final float SMALL = 0.55f, PAD = 0.5f, GAP = 0.6f;
    /** The outline's width against the text size (MangoHud's text_outline: 1.5 px at 24 px) */
    private static final float OUTLINE = 0.09f;

    private static Typeface face = Typeface.MONOSPACE;

    /** Loads JetBrains Mono Bold once (Hud.table); the system's monospace until then or when it cannot */
    static void load(Context c) {
        if (face != Typeface.MONOSPACE) return;
        try { face = c.getResources().getFont(dev.peanuts.app.R.font.jetbrains_mono_bold); } catch (RuntimeException e) { android.util.Log.w("peanuts", "[overlay] font: " + e); }
    }

    static final class Cell {
        final String value, unit; final int color;
        Cell(String value, String unit, int color) { this.value = value; this.unit = unit == null ? "" : unit; this.color = color; }
    }

    private final String label;
    private final int labelColor;
    private final Cell[] cells;
    private final boolean caption, first, last;
    private final float width, labelEm, lead;
    private final float[] cellEm;

    /** A table row (width &gt; 0) or a bar segment (width 0: labelEm and cellEm unused) */
    DeckSpan(String label, int labelColor, Cell[] cells, float width, float labelEm, float[] cellEm, boolean caption, float lead, boolean first, boolean last) {
        this.label = label; this.labelColor = labelColor; this.cells = cells; this.width = width; this.labelEm = labelEm; this.cellEm = cellEm;
        this.caption = caption; this.lead = lead; this.first = first; this.last = last;
    }

    private static Paint paint(Paint base, float size) {
        Paint p = new Paint(base);
        p.clearShadowLayer();
        p.setTypeface(face);
        p.setTextSize(size);
        p.setAntiAlias(true);
        return p;
    }

    /** A label's width in ems */
    static float labelNeed(String label, boolean caption) {
        Paint p = paint(new Paint(), 100f);
        return p.measureText(label) / 100f * (caption ? SMALL : 1f);
    }

    /** A cell's width in ems: its value at the full size and its unit at the small one */
    static float cellNeed(Cell c) {
        Paint p = paint(new Paint(), 100f);
        float w = p.measureText(c.value);
        if (!c.unit.isEmpty()) { p.setTextSize(100f * SMALL); w += p.measureText(c.unit) + 4f; }
        return w / 100f;
    }

    /** A bar segment's width in ems */
    private float segment() {
        float w = labelNeed(label, caption);
        for (Cell c : cells) w += (w > 0 ? GAP : 0) + cellNeed(c);
        return w;
    }

    private static int cap(Paint p) {
        android.graphics.Rect b = new android.graphics.Rect();
        p.getTextBounds("H", 0, 1, b);
        return b.height();
    }

    @Override public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
        float size = paint.getTextSize();
        if (fm != null) {
            Paint p = paint(paint, caption ? size * SMALL : size);
            Paint.FontMetricsInt f = p.getFontMetricsInt();
            int edge = Math.round(PAD * size * 0.8f), lift = Math.round(lead * size);
            fm.ascent = first ? -cap(p) - edge : f.ascent - lift; fm.top = fm.ascent;
            fm.descent = last ? edge : f.descent; fm.bottom = fm.descent;
        }
        return Math.round(size * (width > 0 ? width : segment()));
    }

    /** Text with MangoHud's black outline under it */
    private static void text(Canvas c, String s, float x, float y, Paint p, int color) {
        if (s.isEmpty()) return;
        Paint o = new Paint(p);
        o.setStyle(Paint.Style.STROKE);
        o.setStrokeJoin(Paint.Join.ROUND);
        o.setStrokeWidth(Math.max(1f, p.getTextSize() * OUTLINE * 2f));
        o.setColor(0xFF000000);
        o.setAlpha(Math.round(((color >>> 24) & 255) * 0.85f));
        c.drawText(s, x, y, o);
        p.setColor(color);
        c.drawText(s, x, y, p);
    }

    /** A cell whose right edge is at {@code right}: the value, then its unit small with its top at the value's capitals */
    private static void cell(Canvas c, Cell cell, float right, float y, Paint big, Paint small) {
        float uw = cell.unit.isEmpty() ? 0f : small.measureText(cell.unit) + big.getTextSize() * 0.04f;
        float vx = right - uw - big.measureText(cell.value);
        text(c, cell.value, vx, y, big, cell.color);
        if (uw > 0) text(c, cell.unit, right - small.measureText(cell.unit), y - cap(big) + cap(small), small, cell.color);
    }

    @Override public void draw(Canvas canvas, CharSequence t, int start, int end, float x, int top, int y, int bottom, Paint paint) {
        float size = paint.getTextSize();
        Paint big = paint(paint, caption ? size * SMALL : size), small = paint(paint, size * SMALL);
        if (width <= 0) {   // a bar segment: label, then its cells one after the other
            float at = x;
            if (!label.isEmpty()) { text(canvas, label, at, y, big, labelColor); at += big.measureText(label); }
            for (Cell c : cells) { at += (at > x ? GAP * size : 0f) + cellNeed(c) * size; cell(canvas, c, at, y, big, small); }
            return;
        }
        float left = x + PAD * size;
        text(canvas, label, left, y, big, labelColor);
        if (caption) {   // the caption's cells: one line at the small size, at the right
            StringBuilder s = new StringBuilder();
            for (Cell c : cells) { if (s.length() > 0) s.append("  "); s.append(c.value).append(c.unit); }
            String v = s.toString();
            text(canvas, v, x + (width - PAD) * size - big.measureText(v), y, big, cells.length > 0 ? cells[0].color : TEXT);
            return;
        }
        float at = left + labelEm * size;
        for (int i = 0; i < cells.length && i < cellEm.length; i++) {
            at += GAP * size + cellEm[i] * size;
            cell(canvas, cells[i], at, y, big, small);
        }
    }
}
