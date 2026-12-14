package com.rg8.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Piecewise-linear section plot; every gap in either source remains a gap. */
public final class SectionProfileView extends View {
    private static final int BACKGROUND = 0xff0d1721;
    private static final int TEXT = 0xffd8e7f0;
    private static final int MUTED = 0xff91a9bb;
    private static final int GRID = 0xff26384a;
    private static final int DESIGN = 0xff58d4ff;
    private static final int TOPO = 0xffe9edf2;
    private static final int GPS = 0xff71f0e2;
    private static final int ABOVE = 0xffffbd5b;
    private static final int BELOW = 0xffff7389;
    private static final int ABOVE_FILL = 0x45ffbd5b;
    private static final int BELOW_FILL = 0x45ff7389;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private DashPathEffect gpsDash;
    private GeometryEngine.SectionPair profiles;
    private List<DifferenceBand> bands = Collections.emptyList();
    private double halfLength = 50.0;
    private double horizontalScale = 1.0;
    private double verticalScale = 1.0;
    private double midZ, rangeZ = 1.0;
    private String emptyMessage = "Section belum tersedia";
    private String sectionLabel = "A";
    private GeometryEngine.Mode workMode = GeometryEngine.Mode.UNSET;

    public void setWorkMode(GeometryEngine.Mode mode) {
        workMode = mode == null ? GeometryEngine.Mode.UNSET : mode;
        if (profiles != null) updateAccessibility();
        invalidate();
    }

    public void setSectionLabel(String label) {
        if (label == null || !label.matches("[A-Z]")) throw new IllegalArgumentException("Label section tidak valid");
        sectionLabel = label;
        if (profiles != null) updateAccessibility();
        invalidate();
    }

    /** An exact overlap interval; crossings are split before painting. */
    static final class DifferenceBand {
        final double start, end, designStart, designEnd, topoStart, topoEnd;
        final boolean above;
        DifferenceBand(double start, double end, double designStart, double designEnd,
                       double topoStart, double topoEnd, boolean above) {
            this.start = start; this.end = end;
            this.designStart = designStart; this.designEnd = designEnd;
            this.topoStart = topoStart; this.topoEnd = topoEnd; this.above = above;
        }
    }

    private static final class Edge {
        final SectionGeometry.Point first, last;
        Edge(SectionGeometry.Point first, SectionGeometry.Point last) {
            this.first = first; this.last = last;
        }
        double at(double station) {
            double fraction = (station - first.stationMeters) / (last.stationMeters - first.stationMeters);
            return first.elevationMeters + fraction * (last.elevationMeters - first.elevationMeters);
        }
    }

    public SectionProfileView(Context context) { super(context); init(); }
    public SectionProfileView(Context context, AttributeSet attrs) { super(context, attrs); init(); }
    public SectionProfileView(Context context, AttributeSet attrs, int style) { super(context, attrs, style); init(); }

    private void init() {
        setBackgroundColor(BACKGROUND);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        gpsDash = new DashPathEffect(new float[] {dp(5), dp(4)}, 0);
        setContentDescription(emptyMessage);
    }

    public void setEmptyMessage(String message) {
        profiles = null;
        bands = Collections.emptyList();
        emptyMessage = message == null ? "Section belum tersedia" : message;
        setContentDescription(emptyMessage);
        invalidate();
    }

    public void setProfiles(GeometryEngine.SectionPair profiles, double halfLength,
                            double horizontalScale, double verticalScale) {
        boolean changed = this.profiles != profiles;
        this.profiles = profiles;
        this.halfLength = halfLength;
        this.horizontalScale = horizontalScale;
        this.verticalScale = verticalScale;
        if (profiles == null) {
            setEmptyMessage(null);
            return;
        }
        if (changed) {
            bands = differenceBands(profiles.design.segments, profiles.topo.segments);
            double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
            for (List<SectionGeometry.Point> segment : profiles.design.segments)
                for (SectionGeometry.Point point : segment) {
                    min = Math.min(min, point.elevationMeters); max = Math.max(max, point.elevationMeters);
                }
            for (List<SectionGeometry.Point> segment : profiles.topo.segments)
                for (SectionGeometry.Point point : segment) {
                    min = Math.min(min, point.elevationMeters); max = Math.max(max, point.elevationMeters);
                }
            if (!Double.isFinite(min) || !Double.isFinite(max)) { min = -0.5; max = 0.5; }
            if (max - min < 1e-9) { min -= 0.5; max += 0.5; }
            midZ = (min + max) / 2.0;
            rangeZ = max - min;
        }
        updateAccessibility();
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (profiles == null) { drawEmpty(canvas, emptyMessage); return; }
        if (!positiveFinite(halfLength) || !positiveFinite(horizontalScale) || !positiveFinite(verticalScale)) {
            drawEmpty(canvas, "Rentang dan skala penampang harus positif dan terbatas.");
            return;
        }
        if (pointCount(profiles.design.segments) == 0 && pointCount(profiles.topo.segments) == 0) {
            drawEmpty(canvas, "Tidak ada data permukaan\npada rentang section ini.");
            return;
        }

        float width = getWidth(), height = getHeight();
        float left = dp(55), right = width - dp(17), top = dp(65);
        setText(9, MUTED, Paint.Align.LEFT, false);
        float legendWidth = dp(30) + paint.measureText(FieldComparison.labelAbove(workMode))
                + dp(24) + paint.measureText(FieldComparison.labelBelow(workMode));
        boolean wrapLegend = legendWidth > right - left;
        float bottom = height - dp(wrapLegend ? 67 : 51);
        if (right <= left || bottom <= top) return;

        drawHeader(canvas, left, right);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(GRID);
        for (int i = 0; i <= 4; i++) {
            float y = top + (bottom - top) * i / 4f;
            float x = left + (right - left) * i / 4f;
            canvas.drawLine(left, y, right, y, paint);
            canvas.drawLine(x, top, x, bottom, paint);
        }

        int save = canvas.save();
        canvas.clipRect(left, top, right, bottom);
        drawDifferences(canvas, left, right, top, bottom);
        drawProfiles(canvas, profiles.design.segments, DESIGN, left, right, top, bottom);
        drawProfiles(canvas, profiles.topo.segments, TOPO, left, right, top, bottom);
        drawGpsMarker(canvas, left, right, top, bottom);
        drawEndpoint(canvas, -profiles.design.halfLengthMeters, left, right, top, bottom);
        drawEndpoint(canvas, profiles.design.halfLengthMeters, left, right, top, bottom);
        canvas.restoreToCount(save);

        paint.setPathEffect(null);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(0xff3b5366);
        canvas.drawRect(left, top, right, bottom, paint);
        drawAxes(canvas, left, right, top, bottom);
        // Direction labels sit above the two vertical plot boundaries, outside clipping.
        setText(11, TEXT, Paint.Align.CENTER, true);
        canvas.drawText(sectionLabel, left, top - dp(8), paint);
        canvas.drawText(sectionLabel + "′", right, top - dp(8), paint);
        setText(10, GPS, Paint.Align.CENTER, true);
        canvas.drawText("ANDA · 0 m", (left + right) / 2f, top - dp(8), paint);
        drawDifferenceLegend(canvas, left, bottom + dp(37), wrapLegend);
    }

    private void drawHeader(Canvas canvas, float left, float right) {
        setText(11, TEXT, Paint.Align.LEFT, true);
        canvas.drawText("PENAMPANG " + sectionLabel + " → " + sectionLabel + "′", dp(14), dp(19), paint);
        setText(9, MUTED, Paint.Align.RIGHT, false);
        canvas.drawText(String.format(Locale.ROOT, "H × %.2f   V × %.2f", horizontalScale, verticalScale),
                right, dp(19), paint);
        drawLineLegend(canvas, left, dp(36), DESIGN, "Desain");
        drawLineLegend(canvas, left + dp(82), dp(36), TOPO, "Topo");
        if (profiles.design.halfLengthMeters > halfLength / horizontalScale) {
            setText(8, MUTED, Paint.Align.RIGHT, false);
            canvas.drawText("Ujung " + sectionLabel + " / " + sectionLabel + "′ di luar tampilan", right, dp(36), paint);
        }
    }

    private void drawLineLegend(Canvas canvas, float x, float baseline, int color, String label) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2));
        paint.setColor(color);
        canvas.drawLine(x, baseline - dp(3), x + dp(16), baseline - dp(3), paint);
        setText(10, color, Paint.Align.LEFT, false);
        canvas.drawText(label, x + dp(22), baseline, paint);
    }

    private void drawAxes(Canvas canvas, float left, float right, float top, float bottom) {
        setText(9, MUTED, Paint.Align.RIGHT, false);
        for (int i = 0; i <= 4; i++) {
            double elevation = midZ + (0.5 - i / 4.0) * rangeZ / (0.9 * verticalScale);
            float y = top + (bottom - top) * i / 4f;
            canvas.drawText(String.format(Locale.ROOT, "%.1f", elevation), left - dp(6), y + dp(3), paint);
        }
        setText(8, MUTED, Paint.Align.LEFT, false);
        canvas.drawText("Z (m)", dp(8), top - dp(8), paint);
        setText(9, MUTED, Paint.Align.LEFT, false);
        canvas.drawText(String.format(Locale.ROOT, "−%.1f m", halfLength / horizontalScale),
                left, bottom + dp(17), paint);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText("0 m", (left + right) / 2f, bottom + dp(17), paint);
        paint.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(String.format(Locale.ROOT, "+%.1f m", halfLength / horizontalScale),
                right, bottom + dp(17), paint);
    }

    private void drawDifferenceLegend(Canvas canvas, float left, float baseline, boolean wrap) {
        setText(9, MUTED, Paint.Align.LEFT, false);
        float firstWidth = paint.measureText(FieldComparison.labelAbove(workMode));
        drawFillLegend(canvas, left, baseline, ABOVE, FieldComparison.labelAbove(workMode));
        drawFillLegend(canvas, wrap ? left : left + firstWidth + dp(30),
                baseline + (wrap ? dp(16) : 0), BELOW, FieldComparison.labelBelow(workMode));
    }

    private void drawFillLegend(Canvas canvas, float x, float baseline, int color, String label) {
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(color);
        canvas.drawRoundRect(x, baseline - dp(7), x + dp(7), baseline, dp(2), dp(2), paint);
        setText(9, MUTED, Paint.Align.LEFT, false);
        canvas.drawText(label, x + dp(12), baseline, paint);
    }

    private void drawProfiles(Canvas canvas, List<List<SectionGeometry.Point>> segments, int color,
                              float left, float right, float top, float bottom) {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(2));
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.MITER);
        paint.setColor(color);
        for (List<SectionGeometry.Point> segment : segments) {
            if (segment.isEmpty()) continue;
            path.reset();
            for (int i = 0; i < segment.size(); i++) {
                SectionGeometry.Point point = segment.get(i);
                float x = screenX(point.stationMeters, left, right);
                float y = screenY(point.elevationMeters, top, bottom);
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            if (segment.size() == 1) {
                SectionGeometry.Point point = segment.get(0);
                canvas.drawPoint(screenX(point.stationMeters, left, right),
                        screenY(point.elevationMeters, top, bottom), paint);
            } else canvas.drawPath(path, paint);
        }
    }

    private void drawDifferences(Canvas canvas, float left, float right, float top, float bottom) {
        paint.setStyle(Paint.Style.FILL);
        for (DifferenceBand band : bands) {
            paint.setColor(band.above ? ABOVE_FILL : BELOW_FILL);
            path.reset();
            path.moveTo(screenX(band.start, left, right), screenY(band.designStart, top, bottom));
            path.lineTo(screenX(band.end, left, right), screenY(band.designEnd, top, bottom));
            path.lineTo(screenX(band.end, left, right), screenY(band.topoEnd, top, bottom));
            path.lineTo(screenX(band.start, left, right), screenY(band.topoStart, top, bottom));
            path.close();
            canvas.drawPath(path, paint);
        }
    }

    private void drawGpsMarker(Canvas canvas, float left, float right, float top, float bottom) {
        float center = (left + right) / 2f;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(GPS);
        paint.setPathEffect(gpsDash);
        canvas.drawLine(center, top, center, bottom, paint);
        paint.setPathEffect(null);
        drawSurfaceDot(canvas, profiles.design.segments, 0.0, DESIGN, left, right, top, bottom);
        drawSurfaceDot(canvas, profiles.topo.segments, 0.0, TOPO, left, right, top, bottom);
    }

    private void drawEndpoint(Canvas canvas, double station,
                              float left, float right, float top, float bottom) {
        // These are model endpoints, never the edges of a zoomed viewport.
        double visibleHalf = halfLength / horizontalScale;
        if (station < -visibleHalf || station > visibleHalf) return;
        float x = screenX(station, left, right);
        drawSurfaceDot(canvas, profiles.design.segments, station, DESIGN, left, right, top, bottom);
        drawSurfaceDot(canvas, profiles.topo.segments, station, TOPO, left, right, top, bottom);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1));
        paint.setColor(TEXT);
        canvas.drawLine(x, bottom - dp(5), x, bottom, paint);
    }

    private void drawSurfaceDot(Canvas canvas, List<List<SectionGeometry.Point>> segments, double station,
                                int color, float left, float right, float top, float bottom) {
        double elevation = elevationAt(segments, station);
        if (!Double.isFinite(elevation)) return;
        float x = screenX(station, left, right), y = screenY(elevation, top, bottom);
        if (y < top || y > bottom) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(BACKGROUND);
        canvas.drawCircle(x, y, dp(4), paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(dp(1.5f));
        paint.setColor(color);
        canvas.drawCircle(x, y, dp(3), paint);
    }

    private float screenX(double station, float left, float right) {
        return (float) ((left + right) / 2.0
                + station / halfLength * ((right - left) / 2.0) * horizontalScale);
    }

    private float screenY(double elevation, float top, float bottom) {
        return (float) ((top + bottom) / 2.0
                - (elevation - midZ) / rangeZ * ((bottom - top) * 0.9) * verticalScale);
    }

    /** Linear merge of the sorted, disjoint profile edges; no resampling or gap bridging. */
    static List<DifferenceBand> differenceBands(List<List<SectionGeometry.Point>> design,
                                               List<List<SectionGeometry.Point>> topo) {
        List<Edge> a = edges(design), b = edges(topo);
        List<DifferenceBand> result = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.size() && j < b.size()) {
            Edge d = a.get(i), t = b.get(j);
            double start = Math.max(d.first.stationMeters, t.first.stationMeters);
            double end = Math.min(d.last.stationMeters, t.last.stationMeters);
            if (end > start) {
                double d0 = d.at(start), d1 = d.at(end), t0 = t.at(start), t1 = t.at(end);
                double delta0 = t0 - d0, delta1 = t1 - d1;
                if ((delta0 < 0 && delta1 > 0) || (delta0 > 0 && delta1 < 0)) {
                    double fraction = delta0 / (delta0 - delta1);
                    double crossing = start + fraction * (end - start);
                    double z = d0 + fraction * (d1 - d0);
                    addBand(result, start, crossing, d0, z, t0, z);
                    addBand(result, crossing, end, z, d1, z, t1);
                } else addBand(result, start, end, d0, d1, t0, t1);
            }
            double dEnd = d.last.stationMeters, tEnd = t.last.stationMeters;
            if (dEnd <= tEnd) i++;
            if (tEnd <= dEnd) j++;
        }
        return Collections.unmodifiableList(result);
    }

    private static void addBand(List<DifferenceBand> output, double start, double end,
                                double d0, double d1, double t0, double t1) {
        if (!(end > start) || (t0 == d0 && t1 == d1)) return;
        output.add(new DifferenceBand(start, end, d0, d1, t0, t1, t0 > d0 || t1 > d1));
    }

    private static List<Edge> edges(List<List<SectionGeometry.Point>> segments) {
        List<Edge> result = new ArrayList<>();
        for (List<SectionGeometry.Point> segment : segments)
            for (int i = 1; i < segment.size(); i++) {
                SectionGeometry.Point first = segment.get(i - 1), last = segment.get(i);
                if (Double.isFinite(first.stationMeters) && Double.isFinite(last.stationMeters)
                        && Double.isFinite(first.elevationMeters) && Double.isFinite(last.elevationMeters)
                        && last.stationMeters > first.stationMeters) result.add(new Edge(first, last));
            }
        return result;
    }

    static double elevationAt(List<List<SectionGeometry.Point>> segments, double station) {
        for (List<SectionGeometry.Point> segment : segments) {
            if (segment.isEmpty() || station < segment.get(0).stationMeters
                    || station > segment.get(segment.size() - 1).stationMeters) continue;
            for (int i = 0; i < segment.size(); i++) {
                SectionGeometry.Point point = segment.get(i);
                if (station == point.stationMeters) return point.elevationMeters;
                if (i + 1 < segment.size()) {
                    SectionGeometry.Point next = segment.get(i + 1);
                    if (point.stationMeters < station && station < next.stationMeters)
                        return new Edge(point, next).at(station);
                }
            }
        }
        return Double.NaN;
    }

    private void updateAccessibility() {
        double length = profiles.design.halfLengthMeters;
        String description = String.format(Locale.ROOT,
                "Penampang %s ke %s prima. Awal %s pada minus %.1f meter, akhir %s prima pada plus %.1f meter. "
                        + "Anda berada pada station nol, X %.3f meter, Y %.3f meter. "
                        + "Garis desain biru sian, topo abu-abu muda. "
                        + "Arsir kuning berarti %s; arsir merah muda berarti %s. "
                        + "Bagian tanpa data tidak disambungkan. Skala horizontal %.2f, vertikal %.2f.",
                sectionLabel, sectionLabel, sectionLabel, length, sectionLabel, length,
                profiles.design.centerX, profiles.design.centerY, FieldComparison.labelAbove(workMode),
                FieldComparison.labelBelow(workMode), horizontalScale, verticalScale);
        double designZ = elevationAt(profiles.design.segments, 0.0);
        double topoZ = elevationAt(profiles.topo.segments, 0.0);
        if (Double.isFinite(designZ) && Double.isFinite(topoZ))
            description += String.format(Locale.ROOT,
                    " Pada posisi Anda, elevasi model desain %.3f meter dan topo %.3f meter; selisih topo dikurangi desain %+.3f meter.",
                    designZ, topoZ, topoZ - designZ);
        if (length > halfLength / horizontalScale)
            description += " Kedua ujung " + sectionLabel + " dan " + sectionLabel + " prima berada di luar tampilan yang diperbesar.";
        setContentDescription(description);
    }

    private static boolean positiveFinite(double value) { return Double.isFinite(value) && value > 0; }

    private static int pointCount(List<List<SectionGeometry.Point>> segments) {
        int result = 0;
        for (List<SectionGeometry.Point> segment : segments) result += segment.size();
        return result;
    }

    private void setText(float size, int color, Paint.Align align, boolean bold) {
        paint.setPathEffect(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setTextSize(dp(size));
        paint.setColor(color);
        paint.setTextAlign(align);
        paint.setTypeface(bold ? Typeface.create(Typeface.DEFAULT, Typeface.BOLD) : Typeface.DEFAULT);
    }

    private void drawEmpty(Canvas canvas, String message) {
        setText(12, MUTED, Paint.Align.CENTER, false);
        ArrayList<String> lines = new ArrayList<>();
        float maxWidth = Math.max(dp(40), getWidth() - dp(32));
        for (String paragraph : message.split("\n")) {
            String line = "";
            for (String word : paragraph.split("\\s+")) {
                String candidate = line.isEmpty() ? word : line + " " + word;
                if (!line.isEmpty() && paint.measureText(candidate) > maxWidth) {
                    lines.add(line); line = word;
                } else line = candidate;
            }
            if (!line.isEmpty()) lines.add(line);
        }
        float firstY = getHeight() / 2f - dp(18) * (lines.size() - 1) / 2f;
        for (int i = 0; i < lines.size(); i++)
            canvas.drawText(lines.get(i), getWidth() / 2f, firstY + i * dp(18), paint);
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
