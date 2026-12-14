package com.rg8.mobile;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Saves an immutable GNSS point independently of map, section and subsequent position updates. */
public final class GnssValidationExportActivity extends Activity {
    private static final int SAVE_RECORD = 41;
    private static final String EXTRA_RECORD = "gnssRecordFile";
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private String recordFile;
    private boolean pickerStarted, writeSubmitted;

    /** Stages the exact selected fix before opening Android's document picker. */
    public static Intent createIntent(Context context, GnssValidationRecord record) throws IOException {
        if (record == null) throw new IOException("Rekaman titik belum tersedia.");
        File folder = new File(context.getApplicationContext().getFilesDir(), "gnss-records");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("Folder rekaman belum dapat dibuat.");
        File destination = new File(folder, record.id + ".zip");
        if (!destination.isFile()) {
            File temporary = File.createTempFile("point-", ".tmp", folder);
            try {
                record.writeZip(new FileOutputStream(temporary));
                if (!temporary.renameTo(destination)) throw new IOException("Rekaman titik belum dapat dibekukan.");
            } finally {
                if (temporary.exists()) temporary.delete();
            }
        }
        return new Intent(context, GnssValidationExportActivity.class).putExtra(EXTRA_RECORD, destination.getName());
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        recordFile = state == null ? getIntent().getStringExtra(EXTRA_RECORD) : state.getString(EXTRA_RECORD);
        pickerStarted = state != null && state.getBoolean("pickerStarted");
        writeSubmitted = state != null && state.getBoolean("writeSubmitted");
        if (recordFile == null || !recordFile.matches("RG8_GNSS_[0-9]+_[a-f0-9]{32}\\.zip") || !record().isFile()) {
            Toast.makeText(this, "Rekaman titik GNSS belum tersedia.", Toast.LENGTH_LONG).show();
            finish(); return;
        }
        if (writeSubmitted) { finish(); return; }
        TextView status = new TextView(this);
        status.setText("Pilih lokasi penyimpanan titik GNSS.");
        status.setTextSize(18); status.setTextColor(0xffedf5f8); status.setBackgroundColor(0xff080d14);
        status.setGravity(Gravity.CENTER); setContentView(status);
        if (!pickerStarted) {
            pickerStarted = true;
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/zip").putExtra(Intent.EXTRA_TITLE, recordFile);
            try { startActivityForResult(save, SAVE_RECORD); }
            catch (android.content.ActivityNotFoundException unavailable) {
                Toast.makeText(this, "Pemilih berkas tidak tersedia. Rekaman titik tetap tersimpan di aplikasi.", Toast.LENGTH_LONG).show();
                finish();
            }
        }
    }

    private File record() { return new File(new File(getFilesDir(), "gnss-records"), recordFile); }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(EXTRA_RECORD, recordFile); state.putBoolean("pickerStarted", pickerStarted);
        state.putBoolean("writeSubmitted", writeSubmitted); super.onSaveInstanceState(state);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_RECORD || writeSubmitted) return;
        if (result != RESULT_OK || data == null || data.getData() == null) { finish(); return; }
        writeSubmitted = true;
        final Uri destination = data.getData(); final File source = record();
        final Context application = getApplicationContext();
        WRITER.execute(() -> {
            String message;
            try (FileInputStream input = new FileInputStream(source);
                 OutputStream output = application.getContentResolver().openOutputStream(destination, "wt")) {
                if (output == null) throw new IOException("Lokasi tujuan tidak dapat ditulis.");
                byte[] buffer = new byte[16384]; int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
                output.flush();
                // Successful close is checked before reporting completion below.
                message = null;
            } catch (Exception failure) {
                message = "Titik belum berhasil disimpan. Rekaman asli tetap tersimpan di aplikasi.";
            }
            final String resultMessage = message == null ? "Titik GNSS berhasil disimpan untuk pembandingan survei." : message;
            new Handler(Looper.getMainLooper()).post(() -> Toast.makeText(application, resultMessage, Toast.LENGTH_LONG).show());
        });
        // Captured file and application-scoped writer outlive this Activity.
        finish();
    }
}
