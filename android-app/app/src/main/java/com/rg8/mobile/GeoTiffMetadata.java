package com.rg8.mobile;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Bounded GeoTIFF metadata reader. No raster pixels are allocated here.
 * Supports explicit WGS 84 EPSG:4326 and UTM EPSG:32601..32660/32701..32760.
 * GeoTIFF model axis order is always east/north or longitude/latitude.
 * See https://docs.ogc.org/is/19-008r4/19-008r4.html (Annex B.6).
 */
public final class GeoTiffMetadata {
    public final int width, height, epsg, rasterType;
    /** True for a BigTIFF header. Pixel decoding remains a separate operation. */
    public final boolean bigTiff;
    private final double a, b, c, d, e, f, determinant;

    private GeoTiffMetadata(int width, int height, int epsg, int rasterType,
                            boolean bigTiff, double a, double b, double c,
                            double d, double e, double f) throws IOException {
        this.width = width;
        this.height = height;
        this.epsg = epsg;
        this.rasterType = rasterType;
        this.bigTiff = bigTiff;
        this.a = a; this.b = b; this.c = c;
        this.d = d; this.e = e; this.f = f;
        determinant = a * e - b * d;
        double magnitude = Math.max(Math.abs(a * e), Math.abs(b * d));
        if (!Double.isFinite(determinant) || magnitude == 0 ||
                Math.abs(determinant) <= magnitude * 1e-14) {
            throw invalid("Transformasi piksel ke koordinat tidak dapat dibalik.");
        }
    }

    public static GeoTiffMetadata read(File file) throws IOException {
        try (Reader reader = new Reader(file)) {
            Map<Integer, Tag> tags = reader.tags();
            int width = dimension(reader, tags.get(256), "lebar");
            int height = dimension(reader, tags.get(257), "tinggi");
            Tag orientation = tags.get(274);
            if (orientation != null && reader.integer(orientation) != 1)
                throw invalid("Orientasi TIFF belum didukung; gunakan TIFF top-left (Orientation 1).");

            Tag directory = tags.get(34735);
            if (directory == null || directory.type != 3)
                throw invalid("TIFF tidak menyimpan kode sistem koordinat GeoTIFF.");
            ByteBuffer keys = reader.data(directory);
            if (keys.remaining() < 8 || u16(keys) != 1 || u16(keys) != 1)
                throw invalid("Versi GeoKeyDirectory tidak didukung.");
            int minor = u16(keys), count = u16(keys);
            if (minor > 1 || count > (keys.remaining() / 8))
                throw invalid("GeoKeyDirectory rusak atau terpotong.");
            Map<Integer, Integer> codes = new HashMap<>();
            for (int i = 0; i < count; i++) {
                int key = u16(keys), tagLocation = u16(keys), valueCount = u16(keys), value = u16(keys);
                if (codes.containsKey(key)) throw invalid("GeoKey ganda: " + key);
                // CRS/units/model/raster GeoKeys are single, inline SHORT values.
                if (key == 1024 || key == 1025 || key == 2048 || key == 2054 ||
                        key == 3072 || key == 3076) {
                    if (tagLocation != 0 || valueCount != 1)
                        throw invalid("GeoKey sistem koordinat tidak valid: " + key);
                    codes.put(key, value);
                }
            }
            int model = codes.getOrDefault(1024, 0);
            int raster = codes.getOrDefault(1025, 1);
            if (raster != 1 && raster != 2)
                throw invalid("Jenis piksel GeoTIFF tidak dikenal.");
            int epsg;
            if (model == 1) {
                epsg = codes.getOrDefault(3072, 0);
                if (!isWgsUtm(epsg))
                    throw invalid("CRS ortho EPSG:" + epsg +
                            " belum didukung. Diperlukan kode WGS 84 / UTM yang lengkap.");
                if (codes.containsKey(2048) && codes.get(2048) != 4326)
                    throw invalid("Datum GeoTIFF bertentangan dengan kode WGS 84 / UTM.");
                if (codes.getOrDefault(3076, 9001) != 9001)
                    throw invalid("Satuan koordinat UTM harus meter.");
            } else if (model == 2 && codes.getOrDefault(2048, 0) == 4326) {
                epsg = 4326;
                if (codes.getOrDefault(2054, 9102) != 9102)
                    throw invalid("Satuan koordinat WGS 84 harus derajat.");
                if (codes.containsKey(3072))
                    throw invalid("GeoTIFF mencampur CRS geografis dan proyeksi.");
            } else {
                throw invalid("Datum/zona ortho belum lengkap atau CRS belum didukung.");
            }

            double a, b = 0, c, d = 0, e, f;
            if (tags.containsKey(34264)) {
                if (tags.containsKey(33550))
                    throw invalid("GeoTIFF memuat dua transformasi yang bertentangan.");
                double[] matrix = reader.doubles(tags.get(34264));
                if (matrix.length != 16 || matrix[12] != 0 || matrix[13] != 0 ||
                        matrix[14] != 0 || matrix[15] != 1 || matrix[2] != 0 || matrix[6] != 0)
                    throw invalid("Matriks georeferensi ortho bukan transformasi 2D yang didukung.");
                a = matrix[0]; b = matrix[1]; c = matrix[3];
                d = matrix[4]; e = matrix[5]; f = matrix[7];
            } else {
                if (!tags.containsKey(33550) || !tags.containsKey(33922))
                    throw invalid("TIFF belum memiliki transformasi piksel/georeferensi lengkap.");
                double[] scale = reader.doubles(tags.get(33550));
                double[] tie = reader.doubles(tags.get(33922));
                if (scale.length != 3 || scale[0] == 0 || scale[1] == 0 ||
                        tie.length < 6 || tie.length % 6 != 0)
                    throw invalid("Skala atau titik acuan GeoTIFF tidak valid.");
                a = scale[0]; e = -scale[1];
                c = tie[3] - a * tie[0];
                f = tie[4] - e * tie[1];
                for (int i = 6; i < tie.length; i += 6) {
                    if (!close(a * tie[i] + c, tie[i + 3]) ||
                            !close(e * tie[i + 1] + f, tie[i + 4]))
                        throw invalid("Titik acuan GeoTIFF tidak sesuai dengan skala piksel.");
                }
            }
            return new GeoTiffMetadata(width, height, epsg, raster, reader.bigTiff, a, b, c, d, e, f);
        }
    }

    /** Returns image-edge pixel coordinates; the first pixel centre is (0.5,0.5). */
    public double[] worldToPixel(double x, double y) {
        finite(x, y);
        double dx = x - c, dy = y - f;
        double shift = rasterType == 2 ? 0.5 : 0;
        return new double[] {(e * dx - b * dy) / determinant + shift,
                (-d * dx + a * dy) / determinant + shift};
    }

    /** Inverse of worldToPixel; useful for raster bounds and scale. */
    public double[] pixelToWorld(double x, double y) {
        finite(x, y);
        double shift = rasterType == 2 ? 0.5 : 0;
        x -= shift; y -= shift;
        return new double[] {a * x + b * y + c, d * x + e * y + f};
    }

    /** GPS arguments are latitude,longitude; returned model axes are east,north. */
    public double[] gpsToWorld(double latitude, double longitude) {
        return projectWgs84(epsg, latitude, longitude);
    }

    /** Shared explicit-CRS projection for GeoTIFF and geospatial PDF. */
    public static double[] projectWgs84(int epsg, double latitude, double longitude) {
        if (epsg != 4326 && !isWgsUtm(epsg))
            throw new IllegalArgumentException("CRS WGS 84 tidak didukung: EPSG:" + epsg);
        finite(latitude, longitude);
        if (latitude < -90 || latitude > 90 || longitude < -180 || longitude > 180)
            throw new IllegalArgumentException("Koordinat GPS di luar rentang.");
        if (epsg == 4326) return new double[] {longitude, latitude};
        if (latitude < -80 || latitude > 84)
            throw new IllegalArgumentException("Posisi GPS di luar cakupan lintang UTM.");
        int zone = epsg % 100;
        double central = zone * 6.0 - 183.0;
        double delta = longitude - central;
        while (delta > 180) delta -= 360;
        while (delta < -180) delta += 360;
        // The sixth-order longitude series is used only within the nearby UTM zone.
        if (Math.abs(delta) > 6.0)
            throw new IllegalArgumentException("Posisi GPS jauh di luar zona UTM ortho.");
        double phi = Math.toRadians(latitude), lambda = Math.toRadians(delta);
        double semiMajor = 6378137.0, inverseFlattening = 298.257223563;
        double flattening = 1.0 / inverseFlattening;
        double e2 = flattening * (2 - flattening), ep2 = e2 / (1 - e2);
        double sin = Math.sin(phi), cos = Math.cos(phi), tan = Math.tan(phi);
        double n = semiMajor / Math.sqrt(1 - e2 * sin * sin);
        double t = tan * tan, cc = ep2 * cos * cos, aa = cos * lambda;
        double e4 = e2 * e2, e6 = e4 * e2;
        double meridian = semiMajor * ((1 - e2 / 4 - 3 * e4 / 64 - 5 * e6 / 256) * phi
                - (3 * e2 / 8 + 3 * e4 / 32 + 45 * e6 / 1024) * Math.sin(2 * phi)
                + (15 * e4 / 256 + 45 * e6 / 1024) * Math.sin(4 * phi)
                - (35 * e6 / 3072) * Math.sin(6 * phi));
        double a2 = aa * aa, a3 = a2 * aa, a4 = a2 * a2, a5 = a4 * aa, a6 = a3 * a3;
        double east = 500000 + 0.9996 * n * (aa + (1 - t + cc) * a3 / 6
                + (5 - 18 * t + t * t + 72 * cc - 58 * ep2) * a5 / 120);
        double north = 0.9996 * (meridian + n * tan * (a2 / 2
                + (5 - t + 9 * cc + 4 * cc * cc) * a4 / 24
                + (61 - 58 * t + t * t + 600 * cc - 330 * ep2) * a6 / 720));
        if (epsg >= 32701) north += 10000000;
        return new double[] {east, north};
    }

    public double[] gpsToPixel(double latitude, double longitude) {
        double[] world = gpsToWorld(latitude, longitude);
        return worldToPixel(world[0], world[1]);
    }

    public String description() {
        if (epsg == 4326) return "WGS 84 · EPSG:4326";
        return String.format(Locale.ROOT, "WGS 84 / UTM %d%s · EPSG:%d",
                epsg % 100, epsg >= 32701 ? "S" : "N", epsg);
    }

    private static boolean isWgsUtm(int code) {
        return (code >= 32601 && code <= 32660) || (code >= 32701 && code <= 32760);
    }
    private static boolean close(double x, double y) {
        return Math.abs(x - y) <= Math.max(1e-6, Math.max(Math.abs(x), Math.abs(y)) * 1e-12);
    }
    private static void finite(double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y))
            throw new IllegalArgumentException("Koordinat tidak valid.");
    }
    private static IOException invalid(String detail) { return new IOException(detail); }
    private static int u16(ByteBuffer bytes) { return Short.toUnsignedInt(bytes.getShort()); }
    private static int dimension(Reader r, Tag tag, String title) throws IOException {
        if (tag == null) throw invalid("TIFF tidak menyimpan " + title + " gambar.");
        long value = r.integer(tag);
        if (value < 1 || value > Integer.MAX_VALUE) throw invalid("Ukuran TIFF tidak didukung.");
        return (int) value;
    }

    private static final class Tag {
        final int type;
        final long count, offset;
        Tag(int type, long count, long offset) { this.type = type; this.count = count; this.offset = offset; }
    }

    private static final class Reader implements AutoCloseable {
        final RandomAccessFile input;
        final long length, firstIfd;
        final ByteOrder order;
        final boolean bigTiff;
        Reader(File file) throws IOException {
            input = new RandomAccessFile(file, "r");
            try {
                length = input.length();
                if (length < 8) throw invalid("File ortho bukan TIFF/GeoTIFF yang lengkap.");
                byte[] header = new byte[8];
                input.readFully(header);
                if (header[0] == 'I' && header[1] == 'I') order = ByteOrder.LITTLE_ENDIAN;
                else if (header[0] == 'M' && header[1] == 'M') order = ByteOrder.BIG_ENDIAN;
                else throw invalid("File ortho bukan TIFF/GeoTIFF.");
                ByteBuffer b = ByteBuffer.wrap(header).order(order);
                int magic = Short.toUnsignedInt(b.getShort(2));
                bigTiff = magic == 43;
                if (magic == 42) firstIfd = Integer.toUnsignedLong(b.getInt(4));
                else if (magic == 43) {
                    if (Short.toUnsignedInt(b.getShort(4)) != 8 || b.getShort(6) != 0)
                        throw invalid("Header BigTIFF tidak didukung.");
                    firstIfd = read(8, 8).getLong();
                } else throw invalid("File ortho bukan TIFF/GeoTIFF.");
                if (firstIfd < (bigTiff ? 16 : 8)) throw invalid("Offset direktori TIFF tidak valid.");
            } catch (IOException | RuntimeException failure) {
                input.close();
                throw failure;
            }
        }
        Map<Integer, Tag> tags() throws IOException {
            ByteBuffer number = read(firstIfd, bigTiff ? 8 : 2);
            long count = bigTiff ? number.getLong() : u16(number);
            if (count < 1 || count > 4096) throw invalid("Jumlah tag TIFF tidak didukung.");
            int stride = bigTiff ? 20 : 12, countSize = bigTiff ? 8 : 2, inlineSize = bigTiff ? 8 : 4;
            ByteBuffer entries = read(firstIfd + countSize, (int) count * stride + (bigTiff ? 8 : 4));
            Map<Integer, Tag> result = new HashMap<>();
            for (int i = 0; i < count; i++) {
                int base = i * stride;
                entries.position(base);
                int id = u16(entries), type = u16(entries);
                long values = bigTiff ? entries.getLong() : Integer.toUnsignedLong(entries.getInt());
                int element = size(type);
                if (values < 0 || (element > 0 && values > Long.MAX_VALUE / element))
                    throw invalid("Ukuran tag TIFF tidak valid.");
                long bytes = values * element;
                long offset = (bytes <= inlineSize && element > 0)
                        ? firstIfd + countSize + base + (bigTiff ? 12 : 8)
                        : (bigTiff ? entries.getLong() : Integer.toUnsignedLong(entries.getInt()));
                // Only retain georeferencing tags. Unrelated raster tags are not decoded.
                if (id == 256 || id == 257 || id == 274 || id == 33550 ||
                        id == 33922 || id == 34264 || id == 34735) {
                    if (element == 0 || values < 1 || bytes > 65536)
                        throw invalid("Tag georeferensi terlalu besar atau tidak valid.");
                    if (result.put(id, new Tag(type, values, offset)) != null)
                        throw invalid("Tag georeferensi ganda: " + id);
                }
            }
            return result;
        }
        ByteBuffer data(Tag tag) throws IOException {
            return read(tag.offset, (int) (tag.count * size(tag.type)));
        }
        long integer(Tag tag) throws IOException {
            if (tag.count != 1) throw invalid("Nilai tag ukuran TIFF tidak tunggal.");
            ByteBuffer b = data(tag);
            switch (tag.type) {
                case 3: return u16(b);
                case 4: return Integer.toUnsignedLong(b.getInt());
                case 16: return b.getLong();
                default: throw invalid("Tipe tag ukuran TIFF tidak didukung.");
            }
        }
        double[] doubles(Tag tag) throws IOException {
            if (tag.type != 12) throw invalid("Transformasi GeoTIFF harus bertipe DOUBLE.");
            ByteBuffer bytes = data(tag);
            double[] result = new double[(int) tag.count];
            for (int i = 0; i < result.length; i++) {
                result[i] = bytes.getDouble();
                if (!Double.isFinite(result[i])) throw invalid("Transformasi GeoTIFF tidak valid.");
            }
            return result;
        }
        ByteBuffer read(long offset, int count) throws IOException {
            if (offset < 0 || count < 0 || offset > length || count > length - offset)
                throw invalid("Offset/data metadata TIFF berada di luar file.");
            byte[] bytes = new byte[count];
            input.seek(offset);
            input.readFully(bytes);
            return ByteBuffer.wrap(bytes).order(order);
        }
        private static int size(int type) {
            switch (type) {
                case 1: case 2: case 6: case 7: return 1;
                case 3: case 8: return 2;
                case 4: case 9: case 11: case 13: return 4;
                case 5: case 10: case 12: case 16: case 17: case 18: return 8;
                default: return 0;
            }
        }
        @Override public void close() throws IOException { input.close(); }
    }
}
