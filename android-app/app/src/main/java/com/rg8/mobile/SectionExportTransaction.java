package com.rg8.mobile;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;

/** Successful close of the destination, not opening the picker, consumes a label. */
public final class SectionExportTransaction {
    public interface Destination { OutputStream open() throws IOException; }
    public interface Sequence {
        SectionLabelSequence.Token current() throws IOException;
        boolean complete(SectionLabelSequence.Token token) throws IOException;
    }
    private SectionExportTransaction() { }

    public static void save(File source, Destination destination, Sequence sequence,
                            SectionLabelSequence.Token captured) throws IOException {
        if (sequence.current().sequence != captured.sequence)
            throw new IOException("Section ini sudah diekspor. Buka rekaman section berikutnya.");
        try (FileInputStream input = new FileInputStream(source); OutputStream output = destination.open()) {
            if (output == null) throw new IOException("Lokasi tujuan tidak dapat ditulis.");
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            output.flush();
        }
        // close() may fail; only a fully closed file reaches this step.
        if (!sequence.complete(captured))
            throw new IOException("Berkas tersimpan; urutan section sudah berubah.");
    }
}
