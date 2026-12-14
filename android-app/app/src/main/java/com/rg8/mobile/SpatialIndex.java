package com.rg8.mobile;

import java.io.IOException;
import java.util.BitSet;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

/** Packed uniform-grid broad phase; exact geometry checks remain in the TIN. */
public final class SpatialIndex {
    private static final int MAX_CELLS_PER_FACE = 64;
    private static final long MAX_GRID_CELLS = 5_000_000L;
    private final TriangleSurface surface;
    private final double cellSize;
    private final double originX;
    private final double originY;
    private final double maximumX;
    private final double maximumY;
    private final int columns;
    private final int rows;
    private final int[] offsets;
    private final int[] triangleIds;
    private final int[] overflowIds;

    public SpatialIndex(TriangleSurface surface) throws IOException {
        this(surface, () -> false);
    }

    public SpatialIndex(TriangleSurface surface, BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        this.surface = surface;
        if (surface.validFaceIds.length == 0) {
            cellSize = 50.0; originX = 0.0; originY = 0.0; columns = rows = 0;
            maximumX = maximumY = Double.NaN;
            offsets = new int[] {0}; triangleIds = new int[0]; overflowIds = new int[0];
            return;
        }

        double xmin = Double.POSITIVE_INFINITY, ymin = Double.POSITIVE_INFINITY;
        double xmax = Double.NEGATIVE_INFINITY, ymax = Double.NEGATIVE_INFINITY;
        for (int faceAt = 0; faceAt < surface.validFaceIds.length; faceAt++) {
            if ((faceAt & 0xffff) == 0) checkCancelled(cancelled);
            int face = surface.validFaceIds[faceAt];
            int base = face * 3;
            for (int i = 0; i < 3; i++) {
                int vertex = surface.faceVertices[base + i];
                double x = surface.localX(vertex), y = surface.localY(vertex);
                xmin = Math.min(xmin, x); ymin = Math.min(ymin, y);
                xmax = Math.max(xmax, x); ymax = Math.max(ymax, y);
            }
        }
        originX = xmin;
        originY = ymin;
        maximumX = xmax;
        maximumY = ymax;
        double chosenCell = 50.0;
        int cols, rowCount;
        while (true) {
            double colsValue = Math.floor(Math.max(0.0, xmax - xmin) / chosenCell) + 1.0;
            double rowsValue = Math.floor(Math.max(0.0, ymax - ymin) / chosenCell) + 1.0;
            double cellCountValue = colsValue * rowsValue;
            if (Double.isFinite(colsValue) && Double.isFinite(rowsValue)
                    && colsValue <= Integer.MAX_VALUE - 1.0 && rowsValue <= Integer.MAX_VALUE - 1.0
                    && cellCountValue <= MAX_GRID_CELLS) {
                cols = Math.max(1, (int) colsValue);
                rowCount = Math.max(1, (int) rowsValue);
                break;
            }
            chosenCell *= 2.0;
            if (!Double.isFinite(chosenCell)) throw new IOException("Extent TRI terlalu besar untuk indeks grid");
        }
        cellSize = chosenCell;
        columns = cols;
        rows = rowCount;
        int cellCount = Math.multiplyExact(columns, rows);
        offsets = new int[cellCount + 1];
        int overflowCount = 0;
        long entries = 0;
        int[] range = new int[4];
        for (int faceAt = 0; faceAt < surface.validFaceIds.length; faceAt++) {
            if ((faceAt & 0xffff) == 0) checkCancelled(cancelled);
            int face = surface.validFaceIds[faceAt];
            cellRange(face, range);
            long across = (long) range[2] - range[0] + 1L;
            long down = (long) range[3] - range[1] + 1L;
            long count = across * down;
            if (count > MAX_CELLS_PER_FACE) {
                overflowCount++;
            } else {
                entries += count;
                for (int iy = range[1]; iy <= range[3]; iy++) {
                    for (int ix = range[0]; ix <= range[2]; ix++) offsets[iy * columns + ix]++;
                }
            }
            if (entries > 30_000_000L) throw new IOException("Indeks TRI melebihi batas memori yang diizinkan");
        }
        long prefix = 0;
        for (int i = 0; i < cellCount; i++) {
            if ((i & 0xffff) == 0) checkCancelled(cancelled);
            int count = offsets[i];
            offsets[i] = (int) prefix;
            prefix += count;
            if (prefix > Integer.MAX_VALUE) throw new IOException("Indeks TRI terlalu besar");
        }
        offsets[cellCount] = (int) prefix;
        triangleIds = new int[(int) prefix];
        int[] cursor = new int[cellCount];
        System.arraycopy(offsets, 0, cursor, 0, cellCount);
        overflowIds = new int[overflowCount];
        int overflowAt = 0;
        for (int faceAt = 0; faceAt < surface.validFaceIds.length; faceAt++) {
            if ((faceAt & 0xffff) == 0) checkCancelled(cancelled);
            int face = surface.validFaceIds[faceAt];
            cellRange(face, range);
            long across = (long) range[2] - range[0] + 1L;
            long down = (long) range[3] - range[1] + 1L;
            if (across * down > MAX_CELLS_PER_FACE) {
                overflowIds[overflowAt++] = face;
            } else {
                for (int iy = range[1]; iy <= range[3]; iy++) {
                    for (int ix = range[0]; ix <= range[2]; ix++) {
                        int key = iy * columns + ix;
                        triangleIds[cursor[key]++] = face;
                    }
                }
            }
        }
        checkCancelled(cancelled);
    }

    private void cellRange(int face, int[] range) {
        int base = face * 3;
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 3; i++) {
            int vertex = surface.faceVertices[base + i];
            double x = surface.localX(vertex), y = surface.localY(vertex);
            minX = Math.min(minX, x); minY = Math.min(minY, y);
            maxX = Math.max(maxX, x); maxY = Math.max(maxY, y);
        }
        range[0] = index(minX, originX, cellSize, columns);
        range[1] = index(minY, originY, cellSize, rows);
        range[2] = index(maxX, originX, cellSize, columns);
        range[3] = index(maxY, originY, cellSize, rows);
    }

    private static int index(double value, double origin, double cell, int dimension) {
        int result = (int) Math.floor((value - origin) / cell);
        return Math.max(0, Math.min(dimension - 1, result));
    }

    public void forEachCandidate(double localX, double localY, IntConsumer consumer) {
        if (!Double.isFinite(localX) || !Double.isFinite(localY) || columns == 0 || rows == 0
                || localX < originX || localY < originY || localX > maximumX || localY > maximumY) return;
        int ix = index(localX, originX, cellSize, columns);
        int iy = index(localY, originY, cellSize, rows);
        int key = iy * columns + ix;
        for (int i = offsets[key]; i < offsets[key + 1]; i++) consumer.accept(triangleIds[i]);
        for (int face : overflowIds) consumer.accept(face);
    }

    public double cellSizeMeters() { return cellSize; }
    public int overflowFaceCount() { return overflowIds.length; }

    /** Global-coordinate rectangle of valid faces; not a substitute for TIN coverage. */
    public double[] worldBounds() {
        if (columns == 0 || rows == 0)
            return new double[] {Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        return new double[] {surface.originX + originX, surface.originY + originY,
                surface.originX + maximumX, surface.originY + maximumY};
    }

    public int[] candidatesInBounds(double minX, double minY, double maxX, double maxY) {
        return candidatesInBounds(minX, minY, maxX, maxY, () -> false);
    }

    public int[] candidatesInBounds(double minX, double minY, double maxX, double maxY,
                                    BooleanSupplier cancelled) {
        checkCancelled(cancelled);
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(maxX)
                || !Double.isFinite(maxY) || maxX < minX || maxY < minY
                || columns == 0 || rows == 0 || maxX < originX || maxY < originY
                || minX > maximumX || minY > maximumY) return new int[0];
        BitSet seen = new BitSet(surface.allocatedFaceCount);
        if (columns > 0 && rows > 0 && maxX >= minX && maxY >= minY) {
            double gridMaxX = originX + columns * cellSize;
            double gridMaxY = originY + rows * cellSize;
            if (maxX >= originX && maxY >= originY && minX <= gridMaxX && minY <= gridMaxY) {
                int x0 = index(minX, originX, cellSize, columns);
                int y0 = index(minY, originY, cellSize, rows);
                int x1 = index(maxX, originX, cellSize, columns);
                int y1 = index(maxY, originY, cellSize, rows);
                if (x1 >= x0 && y1 >= y0) {
                    for (int iy = y0; iy <= y1; iy++) {
                        checkCancelled(cancelled);
                        for (int ix = x0; ix <= x1; ix++) {
                            int key = iy * columns + ix;
                            for (int i = offsets[key]; i < offsets[key + 1]; i++) seen.set(triangleIds[i]);
                        }
                    }
                }
            }
        }
        for (int face : overflowIds) {
            if ((face & 0xffff) == 0) checkCancelled(cancelled);
            seen.set(face);
        }
        int[] result = new int[seen.cardinality()];
        int at = 0;
        for (int face = seen.nextSetBit(0); face >= 0; face = seen.nextSetBit(face + 1)) result[at++] = face;
        return result;
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean()))
            throw new CancellationException("Pembangunan atau pencarian indeks dibatalkan");
    }
}
