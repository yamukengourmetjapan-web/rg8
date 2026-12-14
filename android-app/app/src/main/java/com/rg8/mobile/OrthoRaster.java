package com.rg8.mobile;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;

import org.beyka.tiffbitmapfactory.TiffBitmapFactory;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.concurrent.CancellationException;

/** Bounded, on-device overview decoding. Call from a worker, never the UI thread. */
public final class OrthoRaster {
    public static final int MAX_PREVIEW_EDGE = 2048;
    private static final long DECODE_MEMORY_BYTES = 64L * 1024L * 1024L;

    private OrthoRaster() { }

    public static final class Result {
        public final Bitmap bitmap;
        public final int sourceWidth, sourceHeight, sampleSize;

        Result(Bitmap bitmap, int sourceWidth, int sourceHeight, int sampleSize) {
            this.bitmap = bitmap;
            this.sourceWidth = sourceWidth;
            this.sourceHeight = sourceHeight;
            this.sampleSize = sampleSize;
        }
    }

    public static Result decode(File source) throws IOException {
        checkCancelled();
        if (isPdf(source)) return decodePdf(source);
        requireTiff(source);
        try {
            TiffBitmapFactory.Options bounds = new TiffBitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            bounds.inDirectoryNumber = 0;
            bounds.inSampleSize = 1;
            bounds.inAvailableMemory = DECODE_MEMORY_BYTES;
            bounds.inThrowException = true;
            TiffBitmapFactory.decodeFile(source, bounds);
            int width = bounds.outWidth, height = bounds.outHeight;
            if (width <= 0 || height <= 0)
                throw new IOException("Ukuran citra TIFF tidak valid.");
            int sample = 1;
            while (((long) width + sample - 1) / sample > MAX_PREVIEW_EDGE
                    || ((long) height + sample - 1) / sample > MAX_PREVIEW_EDGE) {
                if (sample > (1 << 28))
                    throw new IOException("Ukuran citra TIFF terlalu besar.");
                sample *= 2;
            }
            checkCancelled();
            TiffBitmapFactory.Options options = new TiffBitmapFactory.Options();
            options.inJustDecodeBounds = false;
            options.inDirectoryNumber = 0;
            options.inSampleSize = sample;
            options.inUseOrientationTag = true;
            options.inAvailableMemory = DECODE_MEMORY_BYTES;
            options.inThrowException = true;
            Bitmap bitmap = TiffBitmapFactory.decodeFile(source, options);
            if (bitmap == null)
                throw new IOException("Citra TIFF tidak dapat dibaca. Periksa kompresi dan ukuran blok TIFF.");
            if (Thread.currentThread().isInterrupted()) {
                bitmap.recycle();
                throw new CancellationException("Pemuatan ortho dibatalkan.");
            }
            if (bitmap.getWidth() > MAX_PREVIEW_EDGE || bitmap.getHeight() > MAX_PREVIEW_EDGE
                    || bitmap.getAllocationByteCount() > 4L * MAX_PREVIEW_EDGE * MAX_PREVIEW_EDGE) {
                bitmap.recycle();
                throw new IOException("Dekoder TIFF menghasilkan citra melebihi batas memori.");
            }
            return new Result(bitmap, width, height, sample);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (IOException failure) {
            throw failure;
        } catch (OutOfMemoryError memory) {
            throw new IOException("Memori belum cukup untuk membuka ortho. Gunakan GeoTIFF tiled dengan blok lebih kecil.", memory);
        } catch (LinkageError library) {
            throw new IOException("Dekoder TIFF tidak tersedia untuk perangkat ini.", library);
        } catch (Exception failure) {
            checkCancelled();
            throw new IOException("Ortho tidak dapat dibaca: kompresi/ukuran blok TIFF tidak didukung atau melebihi batas memori.",
                    failure);
        }
    }

    /** Whole first-page PDF preview; source dimensions are the renderer's PDF page points. */
    private static Result decodePdf(File source) throws IOException {
        Bitmap bitmap = null;
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY);
             PdfRenderer renderer = new PdfRenderer(descriptor)) {
            if (renderer.getPageCount() < 1) throw new IOException("PDF tidak mempunyai halaman peta.");
            checkCancelled();
            try (PdfRenderer.Page page = renderer.openPage(0)) {
                int width = page.getWidth(), height = page.getHeight();
                if (width <= 0 || height <= 0) throw new IOException("Ukuran halaman PDF tidak valid.");
                float scale = Math.min((float) MAX_PREVIEW_EDGE / width, (float) MAX_PREVIEW_EDGE / height);
                int previewWidth = Math.max(1, Math.round(width * scale));
                int previewHeight = Math.max(1, Math.round(height * scale));
                bitmap = Bitmap.createBitmap(previewWidth, previewHeight, Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(Color.WHITE);
                Matrix matrix = new Matrix();
                matrix.setScale((float) previewWidth / width, (float) previewHeight / height);
                page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                checkCancelled();
                Result result = new Result(bitmap, width, height, 1);
                bitmap = null; // ownership passes to caller
                return result;
            }
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (OutOfMemoryError memory) {
            throw new IOException("Memori belum cukup untuk membuka halaman PDF.", memory);
        } catch (Exception failure) {
            throw new IOException("PDF tidak dapat dibaca: file rusak, terenkripsi, atau format tidak didukung.", failure);
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }

    private static boolean isPdf(File source) throws IOException {
        if (!source.isFile()) throw new IOException("File ortho tidak ditemukan.");
        try (RandomAccessFile file = new RandomAccessFile(source, "r")) {
            int size = (int) Math.min(1024, file.length());
            byte[] header = new byte[size];
            file.readFully(header);
            for (int i = 0; i <= size - 5; i++) {
                if (header[i] == '%' && header[i + 1] == 'P' && header[i + 2] == 'D'
                        && header[i + 3] == 'F' && header[i + 4] == '-') return true;
            }
            return false;
        }
    }

    private static void requireTiff(File source) throws IOException {
        if (!source.isFile()) throw new IOException("File ortho tidak ditemukan.");
        try (RandomAccessFile file = new RandomAccessFile(source, "r")) {
            if (file.length() < 8) throw new IOException("File ortho bukan TIFF yang valid.");
            int a = file.readUnsignedByte(), b = file.readUnsignedByte();
            int c = file.readUnsignedByte(), d = file.readUnsignedByte();
            boolean little = a == 'I' && b == 'I' && (c == 42 || c == 43) && d == 0;
            boolean big = a == 'M' && b == 'M' && c == 0 && (d == 42 || d == 43);
            if (!little && !big)
                throw new IOException("Format ortho tidak didukung. Impor GeoTIFF atau PDF dengan koordinat peta.");
        }
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted())
            throw new CancellationException("Pemuatan ortho dibatalkan.");
    }
}
