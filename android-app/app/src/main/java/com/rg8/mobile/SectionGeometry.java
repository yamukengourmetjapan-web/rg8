package com.rg8.mobile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Exact finite-line intersection of a horizontal section with the original TIN faces. */
public final class SectionGeometry {
    private static final double STATION_EPSILON = 1e-9;
    private static final double CONFLICT_EPSILON = 1e-7;

    public static final class Point {
        public final double stationMeters;
        public final double elevationMeters;
        public Point(double stationMeters, double elevationMeters) {
            this.stationMeters = stationMeters; this.elevationMeters = elevationMeters;
        }
    }

    public static final class Profile {
        public final double centerX, centerY, directionX, directionY, halfLengthMeters;
        public final List<List<Point>> segments;

        private Profile(double centerX, double centerY, double directionX, double directionY,
                        double halfLengthMeters, List<List<Point>> segments) {
            this.centerX = centerX; this.centerY = centerY;
            this.directionX = directionX; this.directionY = directionY;
            this.halfLengthMeters = halfLengthMeters;
            this.segments = Collections.unmodifiableList(segments);
        }
    }

    private static final class Intersection {
        final double station, z;
        Intersection(double station, double z) { this.station = station; this.z = z; }
    }

    private static final class Interval {
        final double lo, hi, zlo, zhi;
        Interval(double lo, double hi, double zlo, double zhi) {
            this.lo = lo; this.hi = hi; this.zlo = zlo; this.zhi = zhi;
        }
    }

    private SectionGeometry() { }

    public static Profile compute(TriangleSurface surface, SpatialIndex index,
                                  double centerX, double centerY,
                                  double directionX, double directionY,
                                  double halfLengthMeters) throws IOException {
        return compute(surface, index, centerX, centerY, directionX, directionY,
                halfLengthMeters, () -> false);
    }

    public static Profile compute(TriangleSurface surface, SpatialIndex index,
                                  double centerX, double centerY,
                                  double directionX, double directionY,
                                  double halfLengthMeters, BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        if (!Double.isFinite(centerX) || !Double.isFinite(centerY)) throw new IllegalArgumentException("Pusat section harus finite");
        if (!Double.isFinite(halfLengthMeters) || halfLengthMeters <= 0.0) {
            throw new IllegalArgumentException("Setengah panjang section harus positif dan finite");
        }
        double norm = Math.hypot(directionX, directionY);
        if (!Double.isFinite(norm) || norm == 0.0) throw new IllegalArgumentException("Arah section harus nonzero dan finite");
        double dx = directionX / norm, dy = directionY / norm;
        double centerLocalX = centerX - surface.originX;
        double centerLocalY = centerY - surface.originY;
        double end1X = centerLocalX - halfLengthMeters * dx;
        double end1Y = centerLocalY - halfLengthMeters * dy;
        double end2X = centerLocalX + halfLengthMeters * dx;
        double end2Y = centerLocalY + halfLengthMeters * dy;
        int[] candidates = index.candidatesInBounds(
                Math.min(end1X, end2X), Math.min(end1Y, end2Y),
                Math.max(end1X, end2X), Math.max(end1Y, end2Y), cancelled);

        ArrayList<Interval> intervals = new ArrayList<>();
        double[] x = new double[3], y = new double[3], z = new double[3];
        double[] station = new double[3], side = new double[3];
        int visited = 0;
        for (int face : candidates) {
            if ((visited++ & 255) == 0) checkCancelled(cancelled);
            int base = face * 3;
            int a = surface.faceVertices[base], b = surface.faceVertices[base + 1], c = surface.faceVertices[base + 2];
            x[0]=surface.localX(a); x[1]=surface.localX(b); x[2]=surface.localX(c);
            y[0]=surface.localY(a); y[1]=surface.localY(b); y[2]=surface.localY(c);
            z[0]=surface.localZ(a); z[1]=surface.localZ(b); z[2]=surface.localZ(c);
            for (int i = 0; i < 3; i++) {
                double vx = x[i] - centerLocalX, vy = y[i] - centerLocalY;
                station[i] = vx * dx + vy * dy;
                side[i] = -vx * dy + vy * dx;
            }
            if ((side[0]>0 && side[1]>0 && side[2]>0) || (side[0]<0 && side[1]<0 && side[2]<0)) continue;
            if (Math.min(station[0],Math.min(station[1],station[2]))>halfLengthMeters
                    || Math.max(station[0],Math.max(station[1],station[2]))< -halfLengthMeters) continue;
            ArrayList<Intersection> intersections = new ArrayList<>(6);
            for (int i = 0; i < 3; i++) if (side[i] == 0.0) intersections.add(new Intersection(station[i], z[i]));
            for (int i = 0; i < 3; i++) {
                int j = (i + 1) % 3;
                if ((side[i] < 0.0 && side[j] > 0.0) || (side[j] < 0.0 && side[i] > 0.0)) {
                    double fraction = side[i] / (side[i] - side[j]);
                    intersections.add(new Intersection(
                            station[i] + fraction * (station[j] - station[i]),
                            z[i] + fraction * (z[j] - z[i])));
                }
            }
            if (intersections.isEmpty()) continue;
            intersections.sort(Comparator.comparingDouble(item -> item.station));
            ArrayList<Intersection> unique = new ArrayList<>(intersections.size());
            for (Intersection item : intersections) {
                if (unique.isEmpty() || Math.abs(item.station - unique.get(unique.size() - 1).station) > STATION_EPSILON) {
                    unique.add(item);
                }
            }
            Intersection first = unique.get(0), last = unique.get(unique.size() - 1);
            if (first.station > halfLengthMeters || last.station < -halfLengthMeters) continue;
            double lo = Math.max(first.station, -halfLengthMeters);
            double hi = Math.min(last.station, halfLengthMeters);
            if (last.station - first.station <= STATION_EPSILON) {
                double pointStation = Math.max(-halfLengthMeters, Math.min(first.station, halfLengthMeters));
                intervals.add(new Interval(pointStation, pointStation,
                        first.z + surface.originZ, last.z + surface.originZ));
            } else {
                double slope = (last.z - first.z) / (last.station - first.station);
                intervals.add(new Interval(lo, hi,
                        first.z + slope * (lo - first.station) + surface.originZ,
                        first.z + slope * (hi - first.station) + surface.originZ));
            }
        }
        intervals.sort(Comparator.comparingDouble((Interval item) -> item.lo).thenComparingDouble(item -> item.hi));
        ArrayList<ArrayList<Point>> output = new ArrayList<>();
        visited = 0;
        for (Interval interval : intervals) {
            if ((visited++ & 255) == 0) checkCancelled(cancelled);
            if (output.isEmpty() || interval.lo > output.get(output.size() - 1).get(
                    output.get(output.size() - 1).size() - 1).stationMeters + STATION_EPSILON) {
                ArrayList<Point> segment = new ArrayList<>();
                segment.add(new Point(interval.lo, interval.zlo));
                if (interval.hi - interval.lo > STATION_EPSILON) segment.add(new Point(interval.hi, interval.zhi));
                output.add(segment);
                continue;
            }
            ArrayList<Point> current = output.get(output.size() - 1);
            double currentEnd = current.get(current.size() - 1).stationMeters;
            double currentStart = current.get(0).stationMeters;
            double overlapLo = Math.max(interval.lo, currentStart);
            double overlapHi = Math.min(interval.hi, currentEnd);
            if (overlapHi >= overlapLo - STATION_EPSILON) {
                for (double at : new double[] {overlapLo, overlapHi}) {
                    double existing = profileZAt(current, at);
                    double incoming = zAt(interval, at);
                    if (Math.abs(existing - incoming) > CONFLICT_EPSILON) {
                        throw new IOException(String.format(java.util.Locale.ROOT,
                                "Face section yang overlap berbeda dekat station %.9f m", at));
                    }
                }
            }
            if (interval.hi > currentEnd + STATION_EPSILON) {
                if (Math.abs(interval.lo - currentEnd) <= STATION_EPSILON) {
                    if (Math.abs(interval.zlo - current.get(current.size() - 1).elevationMeters) > CONFLICT_EPSILON) {
                        throw new IOException(String.format(java.util.Locale.ROOT,
                                "Face bersebelahan berbeda pada station %.9f m", interval.lo));
                    }
                    current.add(new Point(interval.hi, interval.zhi));
                } else if (interval.lo < currentEnd) {
                    current.add(new Point(interval.hi, interval.zhi));
                } else {
                    ArrayList<Point> segment = new ArrayList<>();
                    segment.add(new Point(interval.lo, interval.zlo));
                    segment.add(new Point(interval.hi, interval.zhi));
                    output.add(segment);
                }
            } else if (Math.abs(interval.hi - currentEnd) <= STATION_EPSILON
                    && Math.abs(interval.zhi - current.get(current.size() - 1).elevationMeters) > CONFLICT_EPSILON) {
                throw new IOException(String.format(java.util.Locale.ROOT,
                        "Face bersebelahan berbeda pada station %.9f m", interval.hi));
            }
        }
        ArrayList<List<Point>> immutable = new ArrayList<>();
        for (ArrayList<Point> segment : output) immutable.add(Collections.unmodifiableList(segment));
        checkCancelled(cancelled);
        return new Profile(centerX, centerY, dx, dy, halfLengthMeters, immutable);
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean()))
            throw new CancellationException("Perhitungan penampang dibatalkan");
    }

    private static double zAt(Interval interval, double station) {
        if (interval.hi - interval.lo <= STATION_EPSILON) return interval.zlo;
        double fraction = (station - interval.lo) / (interval.hi - interval.lo);
        return interval.zlo + fraction * (interval.zhi - interval.zlo);
    }

    private static double profileZAt(List<Point> points, double station) {
        if (points.size() == 1) return points.get(0).elevationMeters;
        for (int i = 0; i < points.size() - 1; i++) {
            Point first = points.get(i), second = points.get(i + 1);
            if (first.stationMeters - STATION_EPSILON <= station && station <= second.stationMeters + STATION_EPSILON) {
                double span = second.stationMeters - first.stationMeters;
                if (Math.abs(span) <= STATION_EPSILON) return first.elevationMeters;
                double fraction = (station - first.stationMeters) / span;
                return first.elevationMeters + fraction * (second.elevationMeters - first.elevationMeters);
            }
        }
        return points.get(points.size() - 1).elevationMeters;
    }
}
