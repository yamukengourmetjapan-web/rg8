package com.rg8.mobile;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.*;

public final class GeoTiffMetadataTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    @Test public void readsNorthUpClassicTiffAndMapsNonzeroTiepoint() throws Exception {
        Map<Integer, Value> tags = tags(32750, 1, new double[] {2, 3, 0},
                new double[] {10, 20, 0, 300000, 9800000, 0}, null);
        GeoTiffMetadata geo = GeoTiffMetadata.read(write(tags, false, ByteOrder.LITTLE_ENDIAN));
        assertEquals(400, geo.width);
        assertEquals(300, geo.height);
        assertEquals(32750, geo.epsg);
        assertFalse(geo.bigTiff);
        assertArrayEquals(new double[] {10, 20}, geo.worldToPixel(300000, 9800000), 1e-10);
        assertArrayEquals(new double[] {11, 22}, geo.worldToPixel(300002, 9799994), 1e-10);
        assertArrayEquals(new double[] {300002, 9799994}, geo.pixelToWorld(11, 22), 1e-10);
    }

    @Test public void bigTiffReadsLong8DimensionsAndInlineShortsInBothByteOrders() throws Exception {
        for (ByteOrder order : new ByteOrder[] {ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN}) {
            Map<Integer, Value> tags = standard(32632, 1);
            tags.put(256, new Value(16, new double[] {123456}));
            GeoTiffMetadata geo = GeoTiffMetadata.read(write(tags, true, order));
            assertTrue(geo.bigTiff);
            assertEquals(123456, geo.width);
            assertEquals(32632, geo.epsg);
            assertArrayEquals(new double[] {50, 20}, geo.worldToPixel(100, -60), 1e-10);
        }
    }

    @Test public void usesPointPixelCentreInsteadOfUpperLeftEdge() throws Exception {
        GeoTiffMetadata point = GeoTiffMetadata.read(write(standard(32750, 2), false, ByteOrder.BIG_ENDIAN));
        assertArrayEquals(new double[] {0.5, 0.5}, point.worldToPixel(0, 0), 1e-12);
        assertArrayEquals(new double[] {-1, 1.5}, point.pixelToWorld(0, 0), 1e-12);
    }

    @Test public void invertsRotatedAffineWithoutLosingAxisOrder() throws Exception {
        double[] matrix = {2, 0.5, 0, 500000, 0.25, -3, 0, 9000000,
                0, 0, 0, 0, 0, 0, 0, 1};
        GeoTiffMetadata geo = GeoTiffMetadata.read(write(tags(32750, 1, null, null, matrix),
                false, ByteOrder.LITTLE_ENDIAN));
        // Independent multiplication at I=10,J=20: X=500030,Y=8999942.5.
        assertArrayEquals(new double[] {10, 20}, geo.worldToPixel(500030, 8999942.5), 1e-10);
    }

    @Test public void projectsWgs84UtmAgainstPublishedProjControlPoints() throws Exception {
        // PROJ's UTM documentation examples, rounded to 0.01 m:
        // https://proj.org/en/stable/operations/projections/utm.html
        GeoTiffMetadata north = GeoTiffMetadata.read(write(standard(32632, 1), false, ByteOrder.LITTLE_ENDIAN));
        GeoTiffMetadata south = GeoTiffMetadata.read(write(standard(32759, 1), false, ByteOrder.LITTLE_ENDIAN));
        assertArrayEquals(new double[] {687071.44, 6210141.33}, north.gpsToWorld(56, 12), 0.015);
        assertArrayEquals(new double[] {740526.32, 5123750.87}, south.gpsToWorld(-44, 174), 0.015);
        assertArrayEquals(new double[] {500000, 0}, north.gpsToWorld(0, 9), 1e-8);
        assertArrayEquals(new double[] {500000, 10000000}, south.gpsToWorld(0, 171), 1e-8);
    }

    @Test public void geographicGeoTiffUsesLongitudeLatitudeModelOrder() throws Exception {
        GeoTiffMetadata geo = GeoTiffMetadata.read(write(tags(4326, 1,
                new double[] {0.001, 0.001, 0}, new double[] {0, 0, 0, 114, -1, 0}, null),
                false, ByteOrder.LITTLE_ENDIAN));
        assertArrayEquals(new double[] {114.02, -1.01}, geo.gpsToWorld(-1.01, 114.02), 1e-12);
        assertArrayEquals(new double[] {20, 10}, geo.gpsToPixel(-1.01, 114.02), 1e-8);
    }

    @Test public void refusesUnknownDatumRatherThanInferringFromZone() throws Exception {
        File custom = write(standard(32767, 1), false, ByteOrder.LITTLE_ENDIAN);
        IOException failure = assertThrows(IOException.class, () -> GeoTiffMetadata.read(custom));
        assertTrue(failure.getMessage().contains("belum didukung"));
        Map<Integer, Value> tags = standard(32750, 1);
        tags.remove(34735);
        assertThrows(IOException.class, () -> GeoTiffMetadata.read(write(tags, false, ByteOrder.LITTLE_ENDIAN)));
    }

    @Test public void refusesUngeoreferencedTiffAndAmbiguousTransforms() throws Exception {
        Map<Integer, Value> absent = standard(32750, 1);
        absent.remove(33550);
        assertThrows(IOException.class, () -> GeoTiffMetadata.read(write(absent, false, ByteOrder.LITTLE_ENDIAN)));
        Map<Integer, Value> both = standard(32750, 1);
        both.put(34264, new Value(12, new double[] {1,0,0,0,0,-1,0,0,0,0,0,0,0,0,0,1}));
        assertThrows(IOException.class, () -> GeoTiffMetadata.read(write(both, false, ByteOrder.LITTLE_ENDIAN)));
    }

    @Test public void refusesUnsupportedOrientationAndSingularAffine() throws Exception {
        Map<Integer, Value> orientation = standard(32750, 1);
        orientation.put(274, new Value(3, new double[] {6}));
        assertThrows(IOException.class, () -> GeoTiffMetadata.read(write(orientation, false, ByteOrder.LITTLE_ENDIAN)));
        Map<Integer, Value> singular = tags(32750, 1, null, null,
                new double[] {1,2,0,0,2,4,0,0,0,0,0,0,0,0,0,1});
        assertThrows(IOException.class, () -> GeoTiffMetadata.read(write(singular, false, ByteOrder.LITTLE_ENDIAN)));
    }

    @Test public void rejectsExternalMetadataOffsetBeyondFileBeforeAllocation() throws Exception {
        File file = write(standard(32750, 1), false, ByteOrder.LITTLE_ENDIAN);
        byte[] bytes = Files.readAllBytes(file.toPath());
        // Fourth entry is ModelPixelScale; its external value offset is at byte 54.
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(54, Integer.MAX_VALUE);
        Files.write(file.toPath(), bytes);
        IOException error = assertThrows(IOException.class, () -> GeoTiffMetadata.read(file));
        assertTrue(error.getMessage().contains("di luar file"));
    }

    @Test public void rejectsInconsistentTiepointsAndNonfiniteCoordinates() throws Exception {
        Map<Integer, Value> tags = tags(32750, 1, new double[] {1, 1, 0},
                new double[] {0,0,0,100,200,0, 10,10,0,999,999,0}, null);
        assertThrows(IOException.class, () -> GeoTiffMetadata.read(write(tags, false, ByteOrder.LITTLE_ENDIAN)));
        GeoTiffMetadata geo = GeoTiffMetadata.read(write(standard(32750, 1), false, ByteOrder.LITTLE_ENDIAN));
        assertThrows(IllegalArgumentException.class, () -> geo.gpsToWorld(Double.NaN, 117));
        assertThrows(IllegalArgumentException.class, () -> geo.gpsToWorld(89, 117));
        assertThrows(IllegalArgumentException.class, () -> geo.gpsToWorld(-1, 9));
    }

    private Map<Integer, Value> standard(int epsg, int raster) {
        return tags(epsg, raster, new double[] {2,3,0}, new double[] {0,0,0,0,0,0}, null);
    }

    private Map<Integer, Value> tags(int epsg, int raster, double[] scale, double[] tie, double[] matrix) {
        Map<Integer, Value> tags = new LinkedHashMap<>();
        tags.put(256, new Value(4, new double[] {400}));
        tags.put(257, new Value(4, new double[] {300}));
        tags.put(274, new Value(3, new double[] {1}));
        if (scale != null) tags.put(33550, new Value(12, scale));
        if (tie != null) tags.put(33922, new Value(12, tie));
        if (matrix != null) tags.put(34264, new Value(12, matrix));
        boolean geographic = epsg == 4326;
        tags.put(34735, new Value(3, new double[] {1,1,0,4,
                1024,0,1,geographic ? 2 : 1, 1025,0,1,raster,
                geographic ? 2048 : 3072,0,1,epsg, geographic ? 2054 : 3076,0,1,geographic ? 9102 : 9001}));
        return tags;
    }

    private File write(Map<Integer, Value> tags, boolean big, ByteOrder order) throws Exception {
        ByteBuffer b = ByteBuffer.allocate(16384).order(order);
        b.put((byte)(order == ByteOrder.LITTLE_ENDIAN ? 'I' : 'M'));
        b.put((byte)(order == ByteOrder.LITTLE_ENDIAN ? 'I' : 'M'));
        b.putShort((short)(big ? 43 : 42));
        int ifd = big ? 16 : 8;
        if (big) { b.putShort((short)8).putShort((short)0).putLong(ifd).putLong(tags.size()); }
        else { b.putInt(ifd).putShort((short)tags.size()); }
        int stride = big ? 20 : 12, inline = big ? 8 : 4;
        int entryBase = b.position(), dataOffset = entryBase + tags.size() * stride + (big ? 8 : 4);
        int index = 0;
        for (Map.Entry<Integer, Value> entry : tags.entrySet()) {
            Value v = entry.getValue();
            int size = v.type == 3 ? 2 : v.type == 4 ? 4 : 8;
            int bytes = size * v.values.length;
            b.position(entryBase + index++ * stride);
            b.putShort((short)(int)entry.getKey()).putShort((short)v.type);
            if (big) b.putLong(v.values.length); else b.putInt(v.values.length);
            int valuePosition = b.position();
            if (bytes > inline) {
                if (big) b.putLong(dataOffset); else b.putInt(dataOffset);
                valuePosition = dataOffset;
                dataOffset += bytes;
            }
            b.position(valuePosition);
            for (double value : v.values) {
                if (v.type == 3) b.putShort((short)value);
                else if (v.type == 4) b.putInt((int)value);
                else if (v.type == 16) b.putLong((long)value);
                else b.putDouble(value);
            }
        }
        File file = temporary.newFile(big ? "geo-" + System.nanoTime() + ".btf" : "geo-" + System.nanoTime() + ".tif");
        Files.write(file.toPath(), java.util.Arrays.copyOf(b.array(), dataOffset));
        return file;
    }

    private static final class Value {
        final int type;
        final double[] values;
        Value(int type, double[] values) { this.type = type; this.values = values; }
    }
}
