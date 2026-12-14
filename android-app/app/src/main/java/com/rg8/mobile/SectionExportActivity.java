package com.rg8.mobile;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Saves an already captured record independently of live GPS and model lifecycle. */
public final class SectionExportActivity extends Activity {
    private static final int SAVE_RECORD = 31;
    private static final ExecutorService WRITER = Executors.newSingleThreadExecutor();
    private String recordFile;
    private boolean pickerStarted;
    private boolean writeSubmitted;
    private SectionLabelSequence.Token capturedSection;
    private TextView status;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        recordFile = state == null ? getIntent().getStringExtra("recordFile") : state.getString("recordFile");
        pickerStarted = state != null && state.getBoolean("pickerStarted");
        writeSubmitted = state != null && state.getBoolean("writeSubmitted");
        long sequence = state == null ? getIntent().getLongExtra("sectionSequence", -1) : state.getLong("sectionSequence", -1);
        if (sequence >= 0) capturedSection = SectionLabelSequence.token(sequence);
        if (capturedSection == null || recordFile == null
                || !recordFile.matches("RG8_Section_" + capturedSection.label + "_[0-9]+_[0-9]+\\.zip")
                || !record().isFile()) {
            Toast.makeText(this, "Rekaman section belum tersedia.", Toast.LENGTH_LONG).show();
            finish();
            return;
        }
        if (writeSubmitted) { finish(); return; }
        status = new TextView(this);
        status.setText("Pilih lokasi penyimpanan paket validasi.");
        status.setTextSize(18);
        status.setTextColor(0xffedf5f8);
        status.setBackgroundColor(0xff080d14);
        status.setGravity(Gravity.CENTER);
        setContentView(status);
        if (!pickerStarted) {
            pickerStarted = true;
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                    .addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                    .putExtra(Intent.EXTRA_TITLE, recordFile);
            try { startActivityForResult(save, SAVE_RECORD); }
            catch (android.content.ActivityNotFoundException unavailable) {
                Toast.makeText(this, "Pemilih berkas Android tidak tersedia. Rekaman tetap tersimpan di aplikasi.", Toast.LENGTH_LONG).show();
                finish();
            }
        }
    }

    private File record() { return new File(new File(getFilesDir(), "section-records"), recordFile); }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString("recordFile", recordFile);
        state.putBoolean("pickerStarted", pickerStarted);
        state.putBoolean("writeSubmitted", writeSubmitted);
        if (capturedSection != null) state.putLong("sectionSequence", capturedSection.sequence);
        super.onSaveInstanceState(state);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SAVE_RECORD || writeSubmitted) return;
        if (result != RESULT_OK || data == null || data.getData() == null) { finish(); return; }
        writeSubmitted = true;
        final Uri destination = data.getData();
        final File source = record();
        final android.content.Context application = getApplicationContext();
        final SectionLabelSequence.Token section = capturedSection;
        status.setText("Menyimpan paket validasi…");
        WRITER.execute(() -> {
            String message;
            try {
                SectionExportTransaction.save(source,
                        () -> application.getContentResolver().openOutputStream(destination, "wt"),
                        new SectionExportTransaction.Sequence() {
                            @Override public SectionLabelSequence.Token current() throws java.io.IOException {
                                return SectionLabelStore.current(application);
                            }
                            @Override public boolean complete(SectionLabelSequence.Token token) throws java.io.IOException {
                                return SectionLabelStore.complete(application, token);
                            }
                        }, section);
                application.sendBroadcast(new Intent(SectionLabelStore.CHANGED_ACTION).setPackage(application.getPackageName()));
                message = "Paket " + section.arrowLabel() + " berhasil disimpan. Section berikutnya "
                        + SectionLabelStore.current(application).arrowLabel() + ".";
            } catch (Exception failure) {
                message = "Penyimpanan belum selesai: " + failure.getMessage();
            }
            final String resultMessage = message;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                Toast.makeText(application, resultMessage, Toast.LENGTH_LONG).show();
            });
        });
        // The captured file and application-scoped writer outlive this screen.
        // Returning immediately also avoids a stranded activity after recreation.
        finish();
    }
}
