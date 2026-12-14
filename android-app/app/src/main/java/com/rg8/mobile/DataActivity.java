package com.rg8.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Fragment;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Data management is deliberately separate from the working map. */
public final class DataActivity extends Activity {
    private static final int PICK = 4201;
    private static final int BG = 0xff080d14, CARD = 0xff14202d;
    private static final int TEXT = 0xffedf5f8, MUTED = 0xff92a5b5, CYAN = 0xff48e7df;
    private static final String SESSION_TAG = "rg8.data.import";
    private static final String DATA_CHANGED = "com.rg8.mobile.DATA_CHANGED";
    private ProjectStore store;
    private ImportSession session;
    private String pendingRole;
    private final Map<String, TextView> filenames = new HashMap<>();
    private final Map<String, TextView> statuses = new HashMap<>();
    private final Map<String, TextView> validationReasons = new HashMap<>();
    private final Map<String, Button> importButtons = new HashMap<>();
    private final Map<String, Button> deleteButtons = new HashMap<>();
    private TextView countLabel, readinessLabel, progressText, coordinateLabel;
    private ProgressBar progress;
    private Button cancelImport, backButton, mapButton, coordinateButton;
    private AlertDialog importDialog;
    private android.window.OnBackInvokedCallback systemBackCallback;

    @Override public void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            systemBackCallback = this::handleBackNavigation;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, systemBackCallback);
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(getApplicationContext());
        if (savedState != null) pendingRole = savedState.getString("pendingRole");
        try { store = new ProjectStore(this); }
        catch (IOException failure) {
            new AlertDialog.Builder(this).setTitle("Data Proyek")
                    .setMessage("Penyimpanan proyek belum dapat dibuka.")
                    .setPositiveButton("Tutup", (dialog, which) -> finish()).show();
            return;
        }
        session = (ImportSession) getFragmentManager().findFragmentByTag(SESSION_TAG);
        if (session == null) {
            session = new ImportSession();
            getFragmentManager().beginTransaction().add(session, SESSION_TAG).commitNow();
        }
        build();
        session.bind(this);
        refresh();
        onImportStateChanged();
    }

    private void build() {
        LinearLayout root = column();
        root.setBackgroundColor(BG);

        LinearLayout header = column();
        header.setPadding(dp(18), dp(10), dp(18), dp(12));
        backButton = action("‹  Peta Desain", v -> openMap(), false);
        backButton.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        backButton.setBackgroundColor(BG);
        header.addView(backButton, new LinearLayout.LayoutParams(-2, dp(42)));
        TextView eyebrow = label("RG8  /  BERKAS PROYEK", 10, CYAN, true);
        eyebrow.setLetterSpacing(.12f);
        header.addView(eyebrow, margin(0, 8, 0, 6));
        header.addView(label("Data Proyek", 26, TEXT, true));
        header.addView(label("Berkas desain dan peta tersimpan di perangkat.", 12, MUTED, false),
                margin(0, 6, 0, 0));
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout content = column();
        content.setPadding(dp(18), dp(3), dp(18), dp(14));
        countLabel = label("", 11, MUTED, false);
        content.addView(countLabel, margin(0, 0, 0, 5));
        readinessLabel = label("", 11, MUTED, false);
        content.addView(readinessLabel, margin(0, 0, 0, 12));
        addDatasetCard(content, "design", "Triangle Desain Pit",
                "Permukaan rencana galian. Opsional jika proyek hanya disposal.",
                "Pilih paket .tri, .tri.edg, dan .tri.vrt. Gunakan model yang dibatasi pada area pit.");
        addDatasetCard(content, "disposal", "Triangle Desain Disposal",
                "Permukaan rencana timbunan. Opsional jika proyek hanya pit.",
                "Pilih paket .tri, .tri.edg, dan .tri.vrt. Gunakan model yang dibatasi pada area disposal.");
        addDatasetCard(content, "topo", "Triangle Topo",
                "Permukaan kondisi lapangan.", "Pilih paket .tri, .tri.edg, dan .tri.vrt.");
        addDatasetCard(content, "ortho", "Ortho / Peta",
                "Peta dasar untuk melihat lokasi.", "GeoPDF atau GeoTIFF dengan koordinat peta.");
        LinearLayout coordinates=column();
        coordinates.setPadding(dp(16),dp(16),dp(16),dp(16));
        coordinates.setBackground(shape(CARD,0xff29394a,18));
        coordinates.addView(label("Acuan Model",18,TEXT,true));
        coordinateLabel=label("",11,MUTED,false);
        coordinates.addView(coordinateLabel,margin(0,8,0,10));
        coordinateButton=action("VERIFIKASI MODEL",v->confirmCoordinates(),false);
        coordinates.addView(coordinateButton);
        content.addView(coordinates,margin(0,0,0,12));
        content.addView(action("PEMROSESAN GNSS",v->startActivity(new Intent(this,GnssProcessingActivity.class)),false),margin(0,0,0,12));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout navigation = row();
        navigation.setPadding(dp(14), dp(10), dp(14), dp(12));
        navigation.setBackgroundColor(0xff0d1620);
        Button selected = action("DATA PROYEK", v -> { }, false);
        selected.setContentDescription("Data Proyek, halaman saat ini");
        navigation.addView(selected, new LinearLayout.LayoutParams(0, dp(48), 1));
        mapButton = action("PETA DESAIN  ›", v -> openMap(), false);
        mapButton.setTextColor(MUTED);
        FieldUiStyle.button(this,mapButton,false);
        LinearLayout.LayoutParams nextParams = new LinearLayout.LayoutParams(0, dp(48), 1);
        nextParams.leftMargin = dp(10);
        navigation.addView(mapButton, nextParams);
        root.addView(navigation);
        setContentView(root);
    }

    private void addDatasetCard(LinearLayout parent, String role, String title,
                                String subtitle, String instruction) {
        LinearLayout card = column();
        card.setPadding(dp(16), dp(16), dp(16), dp(16));
        card.setBackground(shape(CARD, 0xff29394a, 18));
        LinearLayout heading = row();
        heading.addView(label(title, 18, TEXT, true), new LinearLayout.LayoutParams(0, -2, 1));
        TextView state = label("", 9, MUTED, true);
        state.setPadding(dp(8), dp(5), dp(8), dp(5));
        heading.addView(state);
        statuses.put(role, state);
        card.addView(heading);
        card.addView(label(subtitle, 11, MUTED, false), margin(0, 5, 0, 12));
        TextView file = label("", 12, TEXT, false);
        file.setMaxLines(3);
        file.setEllipsize(TextUtils.TruncateAt.END);
        filenames.put(role, file);
        card.addView(file);
        TextView validation = label("", 10, 0xffffb45e, false);
        validationReasons.put(role, validation);
        card.addView(validation, margin(0, 5, 0, 0));
        card.addView(label(instruction, 10, MUTED, false), margin(0, 6, 0, 12));
        LinearLayout actions = row();
        Button add = action("IMPOR", v -> choose(role), false);
        Button remove = action("HAPUS", v -> delete(role), true);
        importButtons.put(role, add);
        deleteButtons.put(role, remove);
        actions.addView(add, new LinearLayout.LayoutParams(0, dp(42), 1));
        LinearLayout.LayoutParams deleteParams = new LinearLayout.LayoutParams(0, dp(42), 1);
        deleteParams.leftMargin = dp(8);
        actions.addView(remove, deleteParams);
        card.addView(actions);
        parent.addView(card, margin(0, 0, 0, 12));
    }

    private void choose(String role) {
        if (session == null || session.running) return;
        reloadStore();
        if (store == null) return;
        if (store.hasInput(role) && !"ortho".equals(role)) {
            toast("Hapus triangle yang aktif sebelum mengimpor pengganti.");
            return;
        }
        pendingRole = role;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        if (!"ortho".equals(role)) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try { startActivityForResult(intent, PICK); }
        catch (android.content.ActivityNotFoundException missingPicker) {
            pendingRole = null;
            toast("Pemilih berkas Android belum tersedia.");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || pendingRole == null) return;
        String role = pendingRole;
        pendingRole = null;
        if (result != RESULT_OK || data == null || session == null || session.running) return;
        ArrayList<Uri> selected = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++)
                selected.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) selected.add(data.getData());
        if ("ortho".equals(role) && selected.size() != 1) {
            toast("Pilih satu file GeoPDF atau GeoTIFF.");
            return;
        }
        reloadStore();
        if (store == null || selected.isEmpty()) return;
        session.start(getApplicationContext(), store, role, selected);
    }

    private void delete(String role) {
        if (session == null || session.running) return;
        reloadStore();
        if (store == null) return;
        if (!store.hasInput(role)) return;
        String title = "ortho".equals(role) ? "Ortho / Peta"
                : "design".equals(role) ? "Triangle Desain Pit"
                : "disposal".equals(role) ? "Triangle Desain Disposal" : "Triangle Topo";
        String message = "Hapus salinan " + title + " dari proyek ini?";
        new AlertDialog.Builder(this).setTitle("Hapus " + title + "?").setMessage(message)
                .setNegativeButton("Batal", null)
                .setPositiveButton("Hapus", (dialog, which) -> {
                    if (isFinishing() || isDestroyed()) return;
                    try {
                        reloadStore();
                        if (store == null) return;
                        store.deleteInput(role);
                        getApplicationContext().sendBroadcast(new Intent(DATA_CHANGED).setPackage(getPackageName()));
                        refresh();
                    } catch (IOException failure) {
                        toast("Data belum dapat dihapus: " + failure.getMessage());
                    }
                }).show();
    }

    private void refresh() {
        if (countLabel == null) return;
        if (store == null) {
            countLabel.setText("DATA OFFLINE  ·  Belum dapat dibaca");
            readinessLabel.setText("Peta Desain terkunci. Buka ulang RG8 untuk memeriksa penyimpanan proyek.");
            setMapEnabled(false);
            for (Button button : importButtons.values()) button.setEnabled(false);
            for (Button button : deleteButtons.values()) button.setEnabled(false);
            coordinateButton.setEnabled(false);
            return;
        }
        ProjectReadiness readiness = store.readiness();
        boolean running = session != null && session.running;
        for (String role : new String[] {"design", "disposal", "topo", "ortho"}) {
            JSONObject record = store.input(role);
            boolean exists = record != null;
            ProjectReadiness.Input input = readiness.input(role);
            TextView file = filenames.get(role), state = statuses.get(role);
            Button add = importButtons.get(role), remove = deleteButtons.get(role);
            file.setText(exists ? record.optString("sourceName", "Berkas tersimpan")
                    : "Belum ada berkas yang diimpor.");
            state.setText(input.label());
            state.setTextColor(input.isValid() ? CYAN : MUTED);
            state.setBackground(shape(input.isValid() ? 0xff12333b : 0xff1e2a37, 0, 20));
            TextView validation = validationReasons.get(role);
            boolean needsRole=exists&&("design".equals(role)||"disposal".equals(role))
                    &&store.designWorkMode(role)==GeometryEngine.Mode.UNSET;
            validation.setText(needsRole&&input.isValid()
                    ?"Jenis desain lama belum dikonfirmasi. Gunakan Verifikasi Model di bawah."
                    :input.reason());
            validation.setVisibility(exists && (!input.isValid()||needsRole) ? View.VISIBLE : View.GONE);
            add.setText(exists ? "GANTI" : "IMPOR");
            add.setVisibility(exists && !"ortho".equals(role) ? View.GONE : View.VISIBLE);
            remove.setVisibility(exists ? View.VISIBLE : View.GONE);
            add.setEnabled(!running);
            remove.setEnabled(!running);
        }
        countLabel.setText("DATA OFFLINE  ·  " + readiness.validCount() + " dari " + readiness.expectedCount() + " data valid");
        readinessLabel.setText(running ? "Peta Desain terkunci selama impor dan validasi berlangsung."
                : readiness.message());
        readinessLabel.setTextColor(readiness.isReady() && !running ? CYAN : MUTED);
        setMapEnabled(readiness.isReady() && !running);
        int epsg=store.triangleCrsEpsg(),candidate=store.suggestedTriangleEpsg();
        boolean needsRole=store.needsDesignRoleConfirmation();
        coordinateLabel.setText(epsg!=0?("GPS terhubung ke acuan "+crsName(epsg)+" untuk desain dan topografi."
                    +(needsRole?" Jenis desain lama perlu dikonfirmasi sebelum klasifikasi pekerjaan digunakan.":" Jenis pekerjaan mengikuti cakupan desain pit/disposal."))
                :!readiness.isReady()?"Lengkapi minimal satu desain (pit atau disposal), topo, dan ortho yang valid."
                :candidate==0?"Acuan UTM model belum tersedia pada peta ini."
                :"Acuan ortho: "+crsName(candidate)+". Sistem koordinat desain dan topografi perlu diverifikasi sebelum penampang digunakan.");
        coordinateButton.setVisibility((epsg==0||needsRole)&&candidate!=0&&readiness.isReady()?View.VISIBLE:View.GONE);
        coordinateButton.setEnabled(!running);
    }

    private static String crsName(int epsg){return "WGS 84 / UTM "+(epsg%100)+(epsg>=32701?"S":"N");}

    private void confirmCoordinates(){
        if(session==null||session.running)return;
        reloadStore();
        if(store==null||!store.readiness().isReady())return;
        int epsg=store.suggestedTriangleEpsg();
        if(epsg==0)return;
        final String expected=confirmationFingerprint();
        StringBuilder message=new StringBuilder("Pastikan seluruh triangle menggunakan ").append(crsName(epsg))
                .append(", sama dengan ortho, tanpa pergeseran atau rotasi ke grid lokal.\n\n");
        if(store.hasInput("design"))message.append("Desain Pit: ")
                .append(store.input("design").optString("sourceName","Berkas tersimpan"))
                .append("\nBerkas ini harus merupakan desain pekerjaan GALIAN.\n\n");
        if(store.hasInput("disposal"))message.append("Desain Disposal: ")
                .append(store.input("disposal").optString("sourceName","Berkas tersimpan"))
                .append("\nBerkas ini harus merupakan desain pekerjaan TIMBUNAN.\n\n");
        message.append("Konfirmasi ini mengikat acuan koordinat dan jenis desain pada berkas proyek yang sedang aktif.");
        new AlertDialog.Builder(this).setTitle("Verifikasi Koordinat dan Jenis Desain")
                .setMessage(message.toString())
                .setNegativeButton("Belum Diketahui",null)
                .setPositiveButton("Ya, Data Sesuai",(dialog,which)->{
                    if(session.running||isFinishing()||isDestroyed())return;
                    reloadStore();if(store==null)return;
                    try{
                        if(!expected.equals(confirmationFingerprint()))throw new IOException("Data proyek berubah. Periksa kembali sebelum melakukan konfirmasi.");
                        store.confirmTriangleCrs(epsg,true);
                        TriangleModelSession.clear();
                        getApplicationContext().sendBroadcast(new Intent(DATA_CHANGED).setPackage(getPackageName()));
                        refresh();
                    }catch(IOException failure){toast(failure.getMessage());}
                }).show();
    }

    private String confirmationFingerprint(){
        StringBuilder result=new StringBuilder();
        for(String role:new String[]{"design","disposal","topo","ortho"})
            result.append(role).append('=').append(store.inputFingerprint(role)).append(';');
        return result.toString();
    }

    private void setMapEnabled(boolean enabled) {
        backButton.setEnabled(enabled);
        mapButton.setEnabled(enabled);
        backButton.setAlpha(enabled ? 1f : .4f);
        mapButton.setAlpha(enabled ? 1f : .4f);
        mapButton.setTextColor(enabled ? CYAN : MUTED);
        mapButton.setContentDescription(enabled ? "Buka Peta Desain"
                : "Peta Desain terkunci. Lengkapi satu desain, topo, ortho, dan semua input tambahan yang diimpor.");
    }

    private void onImportStateChanged() {
        if (isFinishing() || isDestroyed() || session == null || countLabel == null) return;
        if (session.running) {
            showImportProgress();
            progress.setProgress(session.percent);
            progressText.setText(session.message + "  ·  " + session.percent + "%");
            cancelImport.setEnabled(!session.cancelling);
            cancelImport.setText(session.cancelling ? "MEMBATALKAN…" : "BATALKAN");
        } else {
            dismissImportProgress();
            reloadStore();
            String notice = session.consumeNotice();
            if (notice != null) toast(notice);
        }
        refresh();
    }

    private void showImportProgress() {
        if (importDialog != null && importDialog.isShowing()) return;
        LinearLayout box = column();
        box.setPadding(dp(20), dp(20), dp(20), dp(16));
        box.setBackground(shape(CARD, 0xff29394a, 18));
        TextView title = label("MENGIMPOR DATA", 11, CYAN, true);
        title.setLetterSpacing(.1f);
        box.addView(title);
        progressText = label("", 13, TEXT, true);
        box.addView(progressText, margin(0, 12, 0, 10));
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(CYAN));
        progress.setProgressBackgroundTintList(ColorStateList.valueOf(0xff29394a));
        box.addView(progress);
        cancelImport = action("BATALKAN", v -> {
            if (session != null) session.cancel();
        }, false);
        box.addView(cancelImport, margin(0, 14, 0, 0));
        importDialog = new AlertDialog.Builder(this).setView(box).setCancelable(false).create();
        importDialog.setOnShowListener(dialog -> {
            if (importDialog != null && importDialog.getWindow() != null)
                importDialog.getWindow().setBackgroundDrawable(shape(CARD, 0xff29394a, 18));
        });
        importDialog.show();
    }

    private void dismissImportProgress() {
        if (importDialog != null) importDialog.dismiss();
        importDialog = null;
        progress = null;
        progressText = null;
        cancelImport = null;
    }

    private void reloadStore() {
        try { store = new ProjectStore(this); }
        catch (IOException failure) { store = null; toast("Data proyek belum dapat dibaca."); }
    }

    private void openMap() {
        if (session != null && session.running) {
            toast("Selesaikan atau batalkan impor terlebih dahulu.");
            return;
        }
        reloadStore();
        if (store == null || !store.readiness().isReady()) {
            refresh();
            return;
        }
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    // API 26–32 still dispatch Back here; API 33+ uses the registered platform callback.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed() { handleBackNavigation(); }

    private void handleBackNavigation() {
        if (session != null && session.running) {
            toast("Selesaikan atau batalkan impor terlebih dahulu.");
            return;
        }
        reloadStore();
        if (store != null && store.readiness().isReady()) openMap();
        else finish();
    }

    @Override protected void onResume() {
        super.onResume();
        reloadStore();
        if (session != null) session.bind(this);
        onImportStateChanged();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("pendingRole", pendingRole);
    }

    @Override protected void onDestroy() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && systemBackCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(systemBackCallback);
            systemBackCallback = null;
        }
        dismissImportProgress();
        if (session != null) session.unbind(this);
        super.onDestroy();
    }

    /** Retains a real running import across rotation, without retaining its Activity. */
    public static final class ImportSession extends Fragment implements ImportCoordinator.Listener {
        private ImportCoordinator.Task task;
        private DataActivity owner;
        private Context app;
        private boolean running, cancelling;
        private int percent;
        private String message = "Menyiapkan berkas…", notice;

        @Override public void onCreate(Bundle state) {
            super.onCreate(state);
            setRetainInstance(true);
        }

        void bind(DataActivity activity) { owner = activity; }
        void unbind(DataActivity activity) { if (owner == activity) owner = null; }

        void start(Context context, ProjectStore store, String role, List<Uri> uris) {
            if (running) return;
            app = context.getApplicationContext();
            running = true;
            cancelling = false;
            percent = 0;
            message = "Menyiapkan berkas…";
            notice = null;
            publish();
            task = "ortho".equals(role)
                    ? ImportCoordinator.importOrtho(app, store, uris.get(0), this)
                    : ImportCoordinator.importTriangle(app, store, role, uris, this);
        }

        void cancel() {
            if (!running) return;
            cancelling = true;
            if (task != null) task.cancel();
            publish();
        }

        @Override public void onProgress(int value, String text) {
            percent = Math.max(0, Math.min(100, value));
            message = text;
            publish();
        }

        @Override public void onSuccess(JSONObject record) {
            running = false;
            cancelling = false;
            task = null;
            notice = "Data berhasil diimpor.";
            if (app != null) app.sendBroadcast(new Intent(DATA_CHANGED).setPackage(app.getPackageName()));
            publish();
        }

        @Override public void onFailure(String text, boolean cancelled) {
            running = false;
            cancelling = false;
            task = null;
            notice = text;
            publish();
        }

        String consumeNotice() {
            String value = notice;
            notice = null;
            return value;
        }

        private void publish() {
            if (owner != null && !owner.isDestroyed() && !owner.isFinishing())
                owner.onImportStateChanged();
        }

        @Override public void onDetach() {
            owner = null;
            super.onDetach();
        }

        @Override public void onDestroy() {
            if (task != null) task.cancel();
            owner = null;
            super.onDestroy();
        }
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private Button action(String text, View.OnClickListener click, boolean destructive) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextSize(11);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setTextColor(destructive ? 0xffff7882 : CYAN);
        button.setPadding(dp(10), 0, dp(10), 0);
        button.setMinHeight(dp(42));
        button.setBackground(shape(destructive ? 0xff32212b : 0xff123642,
                destructive ? 0xff76404a : 0xff28626c, 12));
        if(!destructive)FieldUiStyle.button(this,button,true);
        button.setOnClickListener(click);
        return button;
    }

    private LinearLayout column() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    private LinearLayout row() {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(LinearLayout.HORIZONTAL);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        if (stroke != 0) shape.setStroke(dp(1), stroke);
        return shape;
    }

    private LinearLayout.LayoutParams margin(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private void toast(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
    }
}
