package com.rg8.mobile;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;

import static org.junit.Assert.*;

/** Uses temporary cache fixtures only: no user dataset or GPS provider is changed. */
@RunWith(AndroidJUnit4.class)
public final class OrthoRasterDeviceTest {
    private final ArrayList<File> fixtures = new ArrayList<>();

    @After public void removeFixtures() throws IOException {
        for (File fixture : fixtures) Files.deleteIfExists(fixture.toPath());
    }

    @Test public void nativeDecoderPreservesTopLeftOrientationAndRgbColors() throws Exception {
        OrthoRaster.Result result = OrthoRaster.decode(tiff(4, 3, false));
        try {
            assertEquals(4, result.sourceWidth);
            assertEquals(3, result.sourceHeight);
            assertEquals(1, result.sampleSize);
            assertEquals(Color.RED, result.bitmap.getPixel(0, 0));
            assertEquals(Color.GREEN, result.bitmap.getPixel(3, 0));
            assertEquals(Color.BLUE, result.bitmap.getPixel(0, 2));
            assertEquals(Color.WHITE, result.bitmap.getPixel(3, 2));
        } finally { result.bitmap.recycle(); }
    }

    @Test public void largeRasterIsSampledWithinPreviewBudget() throws Exception {
        OrthoRaster.Result result = OrthoRaster.decode(tiff(4096, 128, true));
        try {
            assertEquals(4096, result.sourceWidth);
            assertEquals(128, result.sourceHeight);
            assertEquals(2, result.sampleSize);
            assertTrue(result.bitmap.getWidth() <= OrthoRaster.MAX_PREVIEW_EDGE);
            assertTrue(result.bitmap.getHeight() <= OrthoRaster.MAX_PREVIEW_EDGE);
            assertTrue(result.bitmap.getAllocationByteCount()
                    <= 4L * OrthoRaster.MAX_PREVIEW_EDGE * OrthoRaster.MAX_PREVIEW_EDGE);
            assertEquals(Color.GREEN, result.bitmap.getPixel(result.bitmap.getWidth() / 2,
                    result.bitmap.getHeight() / 2));
        } finally { result.bitmap.recycle(); }
    }

    @Test public void invalidPdfIsRejectedCleanly() throws Exception {
        File file = fixture(".pdf");
        Files.write(file.toPath(), "%PDF-1.7\nnot a geotiff".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        try {
            OrthoRaster.decode(file);
            fail("Invalid PDF must not render");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("PDF tidak dapat dibaca"));
        }
    }

    @Test public void nativePdfRendererPreservesWholePageAndColorsWithBoundedPreview() throws Exception {
        File file = fixture(".pdf");
        PdfDocument document = new PdfDocument();
        try {
            PdfDocument.Page page = document.startPage(new PdfDocument.PageInfo.Builder(400, 200, 1).create());
            Paint paint = new Paint();
            paint.setColor(Color.RED);
            page.getCanvas().drawRect(0, 0, 200, 100, paint);
            paint.setColor(Color.GREEN);
            page.getCanvas().drawRect(200, 0, 400, 100, paint);
            paint.setColor(Color.BLUE);
            page.getCanvas().drawRect(0, 100, 200, 200, paint);
            // Bottom right stays blank and must have a white background.
            document.finishPage(page);
            try (FileOutputStream output = new FileOutputStream(file)) { document.writeTo(output); }
        } finally { document.close(); }
        OrthoRaster.Result result = OrthoRaster.decode(file);
        try {
            assertEquals(400, result.sourceWidth);
            assertEquals(200, result.sourceHeight);
            assertEquals(2048, result.bitmap.getWidth());
            assertEquals(1024, result.bitmap.getHeight());
            assertEquals(Color.RED, result.bitmap.getPixel(512, 256));
            assertEquals(Color.GREEN, result.bitmap.getPixel(1536, 256));
            assertEquals(Color.BLUE, result.bitmap.getPixel(512, 768));
            assertEquals(Color.WHITE, result.bitmap.getPixel(1536, 768));
        } finally { result.bitmap.recycle(); }
    }
    @Test public void markerUsesSourcePixelsAfterSampledRasterFitAndResize() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            OrthoMapView view = new OrthoMapView(context);
            Bitmap map = Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888);
            map.eraseColor(Color.GRAY);
            Bitmap canvasBitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
            try {
                view.layout(0, 0, 400, 400);
                view.setRaster(map, 200, 100);
                view.setLocation(50, 25, 0, 0, true);
                view.draw(new Canvas(canvasBitmap));
                assertTrue(view.isGpsInside());
                assertEquals(0xff32dbe8, canvasBitmap.getPixel(100, 150));
                assertEquals(0xff0a121c, canvasBitmap.getPixel(300, 350));

                view.layout(0, 0, 200, 400);
                view.draw(new Canvas(canvasBitmap));
                assertEquals(0xff32dbe8, canvasBitmap.getPixel(50, 175));

                view.setLocation(50, 75, 0, 0, false);
                view.draw(new Canvas(canvasBitmap));
                assertEquals(0xffffb45e, canvasBitmap.getPixel(50, 225));
            } finally {
                view.clearRaster();
                map.recycle();
                canvasBitmap.recycle();
            }
        });
    }

    @Test public void outsideAndClearedPositionsNeverLeaveAnOldMarker() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            OrthoMapView view = new OrthoMapView(
                    InstrumentationRegistry.getInstrumentation().getTargetContext());
            Bitmap map = Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888);
            map.eraseColor(Color.GRAY);
            Bitmap canvasBitmap = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
            try {
                view.layout(0, 0, 400, 400);
                view.setRaster(map, 200, 100);
                view.setLocation(50, 70, 0, 0, true);
                assertTrue(view.centerOnGps());
                view.setLocation(200, 70, 0, 0, true); // right edge is outside raster
                assertFalse(view.isGpsInside());
                assertFalse(view.centerOnGps());
                view.draw(new Canvas(canvasBitmap));
                assertEquals(Color.GRAY, canvasBitmap.getPixel(100, 240));

                view.clearLocation();
                assertFalse(view.isGpsInside());
                view.draw(new Canvas(canvasBitmap));
                assertEquals(Color.GRAY, canvasBitmap.getPixel(100, 240));

                view.clearRaster();
                view.setEmptyMessage("");
                view.draw(new Canvas(canvasBitmap));
                assertEquals(0xff0a121c, canvasBitmap.getPixel(100, 240));
            } finally {
                view.clearRaster();
                map.recycle();
                canvasBitmap.recycle();
            }
        });
    }

    private File fixture(String suffix) throws IOException {
        File file = File.createTempFile("rg8-ortho-instrumentation-", suffix,
                InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir());
        fixtures.add(file);
        return file;
    }

    private File tiff(int width, int height, boolean green) throws IOException {
        // Classic TIFF, one top-left uncompressed RGB strip, PixelIsArea, WGS84 UTM 50S.
        int entries = 14;
        int bitsOffset = 8 + 2 + entries * 12 + 4;
        int scaleOffset = bitsOffset + 6;
        int tieOffset = scaleOffset + 24;
        int keysOffset = tieOffset + 48;
        int pixelsOffset = keysOffset + 32;
        ByteBuffer b = ByteBuffer.allocate(pixelsOffset + width * height * 3).order(ByteOrder.LITTLE_ENDIAN);
        b.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        b.putShort((short) entries);
        entry(b, 256, 4, 1, width);
        entry(b, 257, 4, 1, height);
        entry(b, 258, 3, 3, bitsOffset);
        entry(b, 259, 3, 1, 1);
        entry(b, 262, 3, 1, 2);
        entry(b, 273, 4, 1, pixelsOffset);
        entry(b, 274, 3, 1, 1);
        entry(b, 277, 3, 1, 3);
        entry(b, 278, 4, 1, height);
        entry(b, 279, 4, 1, width * height * 3);
        entry(b, 284, 3, 1, 1);
        entry(b, 33550, 12, 3, scaleOffset);
        entry(b, 33922, 12, 6, tieOffset);
        entry(b, 34735, 3, 16, keysOffset);
        b.putInt(0);
        b.position(bitsOffset);
        b.putShort((short) 8).putShort((short) 8).putShort((short) 8);
        b.putDouble(1).putDouble(1).putDouble(0);
        b.putDouble(0).putDouble(0).putDouble(0).putDouble(500000).putDouble(9800000).putDouble(0);
        for (int value : new int[] {1, 1, 0, 3, 1024, 0, 1, 1, 1025, 0, 1, 1, 3072, 0, 1, 32750})
            b.putShort((short) value);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int color = green ? Color.GREEN
                        : y == 0 ? (x == 0 ? Color.RED : Color.GREEN)
                        : (x == 0 ? Color.BLUE : Color.WHITE);
                b.put((byte) Color.red(color)).put((byte) Color.green(color)).put((byte) Color.blue(color));
            }
        }
        File file = fixture(".tif");
        Files.write(file.toPath(), b.array());
        return file;
    }

    private static void entry(ByteBuffer b, int tag, int type, int count, int value) {
        b.putShort((short) tag).putShort((short) type).putInt(count).putInt(value);
    }
}
