package com.rg8.mobile;

import android.content.Context;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/** Device-local durable sequence, independent of project changes and GPS updates. */
public final class SectionLabelStore {
    public static final String CHANGED_ACTION = "com.rg8.mobile.SECTION_LABEL_CHANGED";
    private static final Object LOCK = new Object();
    private static final int MAGIC = 0x52473831;
    private SectionLabelStore() { }

    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getApplicationContext().getFilesDir(), "section-label-sequence"));
    }

    public static SectionLabelSequence.Token current(Context context) throws IOException {
        synchronized (LOCK) { return read(file(context)); }
    }

    private static SectionLabelSequence.Token read(AtomicFile file) throws IOException {
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile().getPath() + ".bak").exists())
            return SectionLabelSequence.token(0);
        try (FileInputStream input = file.openRead(); DataInputStream data = new DataInputStream(input)) {
            if (data.readInt() != MAGIC) throw new IOException("Penyimpanan urutan section tidak valid.");
            long sequence = data.readLong();
            if (sequence < 0 || data.read() != -1) throw new IOException("Penyimpanan urutan section tidak valid.");
            return SectionLabelSequence.token(sequence);
        }
    }

    public static boolean complete(Context context, SectionLabelSequence.Token exported) throws IOException {
        synchronized (LOCK) {
            AtomicFile file = file(context);
            long current = read(file).sequence;
            long next = SectionLabelSequence.afterSuccessfulExport(current, exported);
            if (next == current) return false;
            FileOutputStream output = null;
            try {
                output = file.startWrite();
                DataOutputStream data = new DataOutputStream(output);
                data.writeInt(MAGIC);
                data.writeLong(next);
                data.flush();
                output.getFD().sync();
                file.finishWrite(output);
                output = null;
                if (read(file).sequence != next) throw new IOException("Urutan section belum dapat disimpan.");
                return true;
            } catch (IOException failure) {
                if (output != null) file.failWrite(output);
                throw failure;
            }
        }
    }
}
