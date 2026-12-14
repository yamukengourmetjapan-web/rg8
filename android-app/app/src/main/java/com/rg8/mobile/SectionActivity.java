package com.rg8.mobile;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class SectionActivity extends Activity {
    private static final int NAVY = 0xffedf5f8;
    private static final int TEAL = 0xff48e7df;
    private static final int MUTED = 0xff92a5b5;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Future<?> calculateTask;
    private GnssPositionEngine positionEngine;
    private GnssPositionEngine.Listener positionListener;
    private boolean resumed;
    private volatile long calculationGeneration;
    private TriangleModelSession.Model model;
    private SectionLocationGate.Evaluation latestPosition;
    private SectionLocationGate.Evaluation centerPosition;
    private int manualDirection;
    private static final double POSITION_REFRESH_METERS = 1.0;
    private final Runnable refreshCalculation = this::calculateSection;
    private final Runnable locationTicker = new Runnable() {
        @Override public void run() {
            if (resumed && refreshSectionLabel() && requireCurrentLocation()) {
                applyPosition(latestPosition, false);
                main.postDelayed(this, 1000L);
            }
        }
    };
    private ProjectStore store;
    private GeometryEngine engine;
    private LineReferenceNetwork network;
    private LineReferenceNetwork.Nearest nearest;
    private Integer selectedEdgeId;
    private List<LineReferenceNetwork.Choice> ambiguousChoices = new ArrayList<>();
    private double x, y;
    private boolean hasSitePoint;
    private EditText halfLength, horizontalScale, verticalScale;
    private TextView pointStatus, lineStatus, scaleStatus, resultStatus, elevationStatus, modelContextLabel;
    private Spinner referencePicker;
    private Button calculateButton, validationButton;
    private SectionProfileView graph;
    private GeometryEngine.SectionPair currentProfiles;
    private double currentHalfLength = 75, currentH = 1, currentV = 1;
    private Integer restoredEdgeId;
    private String restoredModelIdentity;
    private SectionValidationRecord currentRecord;
    private String currentSourceMetadata;
    private Dialog validationDialog;
    private SectionLabelSequence.Token sectionToken;
    private TextView sectionTitle;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(0xff080d14);
        getWindow().setNavigationBarColor(0xff080d14);
        if (!requireReadyProject()) return;
        if (!refreshSectionLabel()) return;
        build();
        if (state != null) {
            halfLength.setText(state.getString("halfLength", "75"));
            horizontalScale.setText(state.getString("horizontalScale", "1.0"));
            verticalScale.setText(state.getString("verticalScale", "1.0"));
            if (state.containsKey("referenceEdge")) restoredEdgeId = state.getInt("referenceEdge");
            restoredModelIdentity = state.getString("modelIdentity");
            manualDirection = state.getInt("manualDirection", 0);
        }
        applyPosition(latestPosition, true);
    }

    /** Restored tasks must pass data and current GPS checks before allocating models. */
    private boolean requireReadyProject() {
        if (isFinishing() || isDestroyed()) return false;
        try {
            ProjectStore current = new ProjectStore(this);
            if (current.readiness().isReady()) {
                store = current;
                return requireCurrentLocation();
            }
        } catch (Exception unreadable) {
            // A missing or unreadable project cannot keep a restored section active.
        }
        stopSectionWork();
        startActivity(new Intent(this, DataActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
        return false;
    }

    /** Foreground GPS changes need no project-file reads or model reloads. */
    private boolean requireCurrentLocation() {
        if (isFinishing() || isDestroyed()) return false;
        SectionLocationGate.Evaluation position = SectionLocationGate.evaluate(this, store);
        if (position.access.allowed()) {
            latestPosition = position;
            return true;
        }
        returnToMap(position.access.message());
        return false;
    }

    @Override protected void onResume() {
        super.onResume();
        if (!requireReadyProject()) return;
        if (!refreshSectionLabel()) return;
        resumed = true;
        applyPosition(latestPosition, true);
        startLocationMonitoring();
        main.removeCallbacks(locationTicker);
        if (!isFinishing()) main.post(locationTicker);
    }

    @Override protected void onPause() {
        resumed = false;
        main.removeCallbacks(locationTicker);
        stopLocationMonitoring();
        cancelCalculation("Menunggu pembaruan posisi GPS.");
        super.onPause();
    }

    private void startLocationMonitoring() {
        positionEngine=GnssPositionEngine.get(this);
        if(positionListener==null)positionListener=(selected,status)->{
            if(resumed&&requireCurrentLocation())applyPosition(latestPosition,false);
        };
        positionEngine.acquire(positionListener);
    }

    private void stopLocationMonitoring() {
        if(positionEngine!=null&&positionListener!=null)positionEngine.release(positionListener);
    }

    private void stopSectionWork() {
        resumed = false;
        main.removeCallbacks(locationTicker);
        stopLocationMonitoring();
        cancelCalculation(null);
        worker.shutdownNow();
        engine = null;
        network = null;
        model = null;
        latestPosition = null;
        currentProfiles = null;
    }

    private void returnToMap(String reason) {
        if (isFinishing() || isDestroyed()) return;
        stopSectionWork();
        Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
        startActivity(new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        finish();
    }

    private void build() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(12), dp(8), dp(12), dp(10));
        page.setBackgroundColor(0xff080d14);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("‹  Kembali", v -> finish());
        back.setContentDescription("Kembali ke Peta Desain");
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(116), dp(40)));
        sectionTitle = label("View Section · " + sectionToken.arrowLabel(), 20, NAVY, true);
        sectionTitle.setPadding(dp(14), 0, 0, 0);
        toolbar.addView(sectionTitle, new LinearLayout.LayoutParams(0, -2, 1));
        modelContextLabel = label("DESAIN  /  TOPO", 10, TEAL, true);
        modelContextLabel.setLetterSpacing(0.1f);
        toolbar.addView(modelContextLabel);
        page.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(44)));

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bodyParams = new LinearLayout.LayoutParams(-1, 0, 1);
        bodyParams.topMargin = dp(8);
        page.addView(body, bodyParams);

        ScrollView controls = new ScrollView(this);
        controls.setFillViewport(false);
        controls.setClipToPadding(false);
        int screenWidthDp = Math.round(getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density);
        int sidebarWidth = Math.min(240, Math.max(186, Math.round(screenWidthDp * 0.29f)));
        LinearLayout.LayoutParams sidebarParams = new LinearLayout.LayoutParams(dp(sidebarWidth), -1);
        sidebarParams.rightMargin = dp(10);
        body.addView(controls, sidebarParams);
        LinearLayout sidebar = new LinearLayout(this);
        sidebar.setOrientation(LinearLayout.VERTICAL);
        controls.addView(sidebar);

        LinearLayout pointCard = card(sidebar, "POSISI ANDA · GPS");
        pointStatus = label("Membaca posisi…", 14, NAVY, true);
        pointCard.addView(pointStatus, margin(0, 7, 0, 0));
        elevationStatus = label("Menyiapkan elevasi model…", 12, MUTED, false);
        pointCard.addView(elevationStatus, margin(0, 7, 0, 0));
        validationButton = button("Detail & ekspor validasi  ›", v -> showValidation());
        validationButton.setEnabled(false);
        pointCard.addView(validationButton, margin(0, 9, 0, 0));
        lineStatus = label("Menyiapkan acuan model.", 11, MUTED, false);
        pointCard.addView(lineStatus, margin(0, 5, 0, 0));
        referencePicker = new Spinner(this);
        referencePicker.setVisibility(View.GONE);
        pointCard.addView(referencePicker, margin(0, 5, 0, 0));

        LinearLayout config = card(sidebar, "RENTANG DAN SKALA");
        config.setVisibility(View.GONE);
        Button settings = button("Rentang & skala", v -> {
            config.setVisibility(config.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        sidebar.addView(settings, 1, margin(0, 0, 0, 9));
        config.addView(label("Jarak kiri / kanan (m)", 11, NAVY, true), margin(0, 7, 0, 0));
        halfLength = edit("75");
        config.addView(halfLength, margin(0, 3, 0, 7));
        LinearLayout scaleRow = new LinearLayout(this);
        scaleRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout hGroup = new LinearLayout(this);
        hGroup.setOrientation(LinearLayout.VERTICAL);
        hGroup.addView(label("Horizontal ×", 11, NAVY, true));
        horizontalScale = edit("1.0");
        hGroup.addView(horizontalScale, margin(0, 3, 0, 0));
        scaleRow.addView(hGroup, new LinearLayout.LayoutParams(0, -2, 1));
        LinearLayout vGroup = new LinearLayout(this);
        vGroup.setOrientation(LinearLayout.VERTICAL);
        vGroup.addView(label("Vertikal ×", 11, NAVY, true));
        verticalScale = edit("1.0");
        vGroup.addView(verticalScale, margin(0, 3, 0, 0));
        LinearLayout.LayoutParams vParams = new LinearLayout.LayoutParams(0, -2, 1);
        vParams.leftMargin = dp(7);
        scaleRow.addView(vGroup, vParams);
        config.addView(scaleRow);
        scaleStatus = label("H × 1.00 • V × 1.00", 10, MUTED, false);
        config.addView(scaleStatus, margin(0, 7, 0, 0));
        horizontalScale.addTextChangedListener(scaleWatcher());
        verticalScale.addTextChangedListener(scaleWatcher());
        calculateButton = button("Tampilkan Section", v -> calculateSection());
        calculateButton.setEnabled(false);
        config.addView(calculateButton, margin(0, 9, 0, 0));

        LinearLayout plot = new LinearLayout(this);
        plot.setOrientation(LinearLayout.VERTICAL);
        plot.setPadding(dp(12), dp(11), dp(12), dp(10));
        plot.setBackground(bg(0xff101a26, 16));
        body.addView(plot, new LinearLayout.LayoutParams(0, -1, 1));
        plot.addView(label("POSISI PADA GARIS SECTION", 12, NAVY, true));
        resultStatus = label("Menyiapkan penampang pada posisi GPS.", 11, MUTED, false);
        plot.addView(resultStatus, margin(0, 5, 0, 0));
        graph = new SectionProfileView(this);
        graph.setSectionLabel(sectionToken.label);
        graph.setEmptyMessage("Menyiapkan profil desain dan topo…");
        LinearLayout.LayoutParams graphParams = new LinearLayout.LayoutParams(-1, 0, 1);
        graphParams.topMargin = dp(8);
        plot.addView(graph, graphParams);
        setContentView(page);
    }

    private boolean refreshSectionLabel() {
        try {
            SectionLabelSequence.Token next = SectionLabelStore.current(this);
            if (sectionToken == null || sectionToken.sequence != next.sequence) {
                sectionToken = next;
                if (sectionTitle != null) sectionTitle.setText("View Section · " + next.arrowLabel());
                if (graph != null) {
                    cancelCalculation("Menyiapkan section " + next.arrowLabel() + "…");
                    graph.setSectionLabel(next.label);
                    centerPosition = null;
                }
            }
            return true;
        } catch (java.io.IOException failure) {
            returnToMap("Urutan section belum dapat dibaca. " + failure.getMessage());
            return false;
        }
    }

    /** Adopt the verified position and reuse the model already loaded for the map. */
    private boolean applyPosition(SectionLocationGate.Evaluation position, boolean force) {
        if (position == null || !position.access.allowed() || graph == null) return false;
        boolean changed = force || model != position.model || !hasSitePoint
                || centerPosition == null
                || (position.gnss!=null&&centerPosition.gnss!=null
                    &&!position.gnss.source.equals(centerPosition.gnss.source))
                || position.fixNanos - centerPosition.fixNanos >= 10_000_000_000L
                || Math.hypot(position.x - x, position.y - y) >= POSITION_REFRESH_METERS;
        if (!changed) return false;
        boolean changedModel = model != position.model;
        cancelCalculation("Memperbarui penampang berdasarkan posisi GPS…");
        if (changedModel && (model != null || !position.model.identity.equals(restoredModelIdentity))) {
            // Edge identifiers belong to a particular design; never reuse a pit edge for disposal.
            selectedEdgeId = null;
            restoredEdgeId = null;
            manualDirection = 0;
        }
        model = position.model;
        restoredModelIdentity = null;
        engine = model.engine;
        network = model.references;
        graph.setWorkMode(model.mode);
        modelContextLabel.setText(FieldComparison.contextLabel(model.mode));
        x = position.x;
        y = position.y;
        centerPosition = position;
        hasSitePoint = true;
        pointStatus.setText(String.format(Locale.ROOT, "E  %.3f m\nN  %.3f m", x, y));
        elevationStatus.setText("Memperbarui profil pada koordinat ini…");
        nearest = network.closest(x, y);
        showReference(nearest);
        return true;
    }

    private void cancelCalculation(String message) {
        calculationGeneration++;
        main.removeCallbacks(refreshCalculation);
        if (calculateTask != null) calculateTask.cancel(true);
        calculateTask = null;
        currentProfiles = null;
        currentRecord = null;
        currentSourceMetadata = null;
        if (validationButton != null) validationButton.setEnabled(false);
        if (graph != null && message != null) graph.setEmptyMessage(message);
    }

    private void scheduleCalculation() {
        main.removeCallbacks(refreshCalculation);
        if (!isFinishing() && !isDestroyed()) main.postDelayed(refreshCalculation, 200L);
    }

    private void showReference(LineReferenceNetwork.Nearest found) {
        calculateButton.setEnabled(false);
        referencePicker.setOnItemSelectedListener(null);
        if (found.state == LineReferenceNetwork.State.MISSING) {
            selectedEdgeId = null;
            lineStatus.setText("Garis acuan desain tidak tersedia. Pilih arah penampang.");
            resultStatus.setText("Arah penampang perlu ditentukan.");
            ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                    new String[] {"Pilih arah penampang", "Utara–Selatan", "Timur–Barat"});
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            referencePicker.setAdapter(adapter);
            referencePicker.setVisibility(View.VISIBLE);
            referencePicker.setSelection(Math.max(0, Math.min(2, manualDirection)));
            referencePicker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int index, long id) {
                    manualDirection = Math.max(0, Math.min(2, index));
                    cancelCalculation(index == 0 ? "Pilih arah penampang." : "Menyiapkan penampang…");
                    calculateButton.setEnabled(index > 0);
                    if (index > 0) scheduleCalculation();
                }
                @Override public void onNothingSelected(AdapterView<?> parent) { }
            });
            if (manualDirection > 0) {
                calculateButton.setEnabled(true);
                scheduleCalculation();
            }
            return;
        }
        if (found.state == LineReferenceNetwork.State.AMBIGUOUS) {
            Integer previousSelection = selectedEdgeId != null ? selectedEdgeId : restoredEdgeId;
            ambiguousChoices = found.choices;
            selectedEdgeId = null;
            ArrayList<String> labels = new ArrayList<>();
            labels.add("Pilih garis acuan");
            for (int i = 0; i < ambiguousChoices.size(); i++) {
                LineReferenceNetwork.Choice choice = ambiguousChoices.get(i);
                labels.add(String.format(Locale.ROOT, "Garis %d • jarak %.2f m", i + 1, choice.distanceMeters));
            }
            ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            referencePicker.setAdapter(adapter);
            referencePicker.setVisibility(View.VISIBLE);
            int selection = 0;
            if (previousSelection != null)
                for (int i = 0; i < ambiguousChoices.size(); i++)
                    if (ambiguousChoices.get(i).edgeId == previousSelection) selection = i + 1;
            referencePicker.setSelection(selection);
            referencePicker.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View view, int index, long id) {
                    cancelCalculation("Menyiapkan penampang…");
                    if (index <= 0 || index > ambiguousChoices.size()) {
                        selectedEdgeId = null;
                        calculateButton.setEnabled(false);
                        lineStatus.setText("Beberapa garis acuan sama dekat. Pilih garis yang sesuai.");
                        resultStatus.setText("Pemilihan garis acuan diperlukan.");
                        graph.setEmptyMessage("Pilih garis acuan penampang.");
                        return;
                    }
                    selectedEdgeId = ambiguousChoices.get(index - 1).edgeId;
                    updateResolvedReference(network.closest(x, y, selectedEdgeId, null).selected());
                }
                @Override public void onNothingSelected(AdapterView<?> parent) { }
            });
            if (selection > 0) {
                selectedEdgeId = ambiguousChoices.get(selection - 1).edgeId;
                updateResolvedReference(network.closest(x, y, selectedEdgeId, null).selected());
            } else {
                lineStatus.setText("Beberapa garis acuan sama dekat. Pilih garis yang sesuai.");
                resultStatus.setText("Pemilihan garis acuan diperlukan.");
                graph.setEmptyMessage("Pilih garis acuan penampang.");
            }
            return;
        }
        referencePicker.setVisibility(View.GONE);
        selectedEdgeId = null;
        updateResolvedReference(found.selected());
    }

    private void updateResolvedReference(LineReferenceNetwork.Choice choice) {
        if (choice == null) {
            calculateButton.setEnabled(false);
            lineStatus.setText("Garis acuan penampang belum tersedia.");
            return;
        }
        calculateButton.setEnabled(true);
        lineStatus.setText(String.format(Locale.ROOT,
                "Penampang tegak lurus garis desain terdekat (%.2f m) dan melalui posisi GPS.",
                choice.distanceMeters));
        scheduleCalculation();
    }

    private void calculateSection() {
        main.removeCallbacks(refreshCalculation);
        if (!resumed || !refreshSectionLabel() || !requireReadyProject()) return;
        // A queued tap or calculation must adopt a newer position before calculating.
        if (applyPosition(latestPosition, false)) return;
        if (!hasSitePoint || model == null || engine == null || network == null) return;
        final double half, h, v;
        try {
            half = Double.parseDouble(halfLength.getText().toString().trim());
            h = Double.parseDouble(horizontalScale.getText().toString().trim());
            v = Double.parseDouble(verticalScale.getText().toString().trim());
            if (!Double.isFinite(half) || half <= 0 || half > 1000
                    || !Double.isFinite(h) || h <= 0 || !Double.isFinite(v) || v <= 0)
                throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            cancelCalculation("Parameter penampang belum valid.");
            resultStatus.setText("Jarak harus lebih dari 0 hingga 1.000 m; skala harus berupa angka positif.");
            calculateButton.setEnabled(true);
            return;
        }
        final double directionX, directionY;
        if (nearest != null && nearest.state == LineReferenceNetwork.State.MISSING) {
            if (manualDirection != 1 && manualDirection != 2) {
                resultStatus.setText("Pilih arah penampang sebelum melanjutkan.");
                return;
            }
            directionX = manualDirection == 2 ? 1 : 0;
            directionY = manualDirection == 1 ? 1 : 0;
            lineStatus.setText(manualDirection == 1
                    ? "Penampang Utara–Selatan melalui posisi GPS."
                    : "Penampang Timur–Barat melalui posisi GPS.");
        } else {
            LineReferenceNetwork.Nearest reference = selectedEdgeId == null ? nearest
                    : network.closest(x, y, selectedEdgeId, null);
            if (reference == null || reference.state != LineReferenceNetwork.State.RESOLVED
                    || reference.selected() == null) {
                resultStatus.setText("Pilih garis acuan sebelum menghitung penampang.");
                return;
            }
            directionX = reference.selected().sectionX();
            directionY = reference.selected().sectionY();
        }
        cancelCalculation("Menghitung profil desain dan topo…");
        final long request = calculationGeneration;
        final double centerX = x, centerY = y;
        final SectionLocationGate.Evaluation capturedPosition = centerPosition;
        final SectionLabelSequence.Token capturedSection = sectionToken;
        final TriangleModelSession.Model calculationModel = model;
        final String designName = sourceName(calculationModel.designRole), topoName = sourceName("topo");
        final String sourceMetadata = store.snapshot().toString();
        final long captureTimeMillis = System.currentTimeMillis();
        final long fixAgeMillis = Math.max(0L,
                (android.os.SystemClock.elapsedRealtimeNanos() - capturedPosition.fixNanos) / 1_000_000L);
        calculateButton.setEnabled(false);
        resultStatus.setText("Menghitung profil desain dan topo…");
        calculateTask = worker.submit(() -> {
            try {
                GeometryEngine.SectionPair pair = calculationModel.engine.section(
                        centerX, centerY, directionX, directionY, half,
                        () -> Thread.currentThread().isInterrupted() || request != calculationGeneration);
                SectionValidationRecord record = new SectionValidationRecord(pair, calculationModel.epsg,
                        capturedPosition.fixTimeMillis, capturedPosition.accuracyMeters,
                        capturedPosition.latitude, capturedPosition.longitude, designName, topoName, capturedSection,
                        calculationModel.designRole, calculationModel.mode);
                main.post(() -> {
                    if (request != calculationGeneration || !resumed || !refreshSectionLabel()
                            || capturedSection.sequence != sectionToken.sequence || !requireReadyProject()) return;
                    if (latestPosition.model != calculationModel
                            || android.os.SystemClock.elapsedRealtimeNanos() - capturedPosition.fixNanos > 30_000_000_000L
                            || Math.hypot(latestPosition.x - centerX, latestPosition.y - centerY)
                            >= POSITION_REFRESH_METERS) {
                        applyPosition(latestPosition, true);
                        return;
                    }
                    calculateTask = null;
                    currentProfiles = pair;
                    currentRecord = record;
                    currentSourceMetadata = "capture_time_utc=" + utcTime(captureTimeMillis)
                            + "\ngps_age_at_capture_ms=" + fixAgeMillis + "\nproject_metadata=" + sourceMetadata + "\n"
                            + (capturedPosition.gnss==null?"":capturedPosition.gnss.metadataText());
                    currentHalfLength = half;
                    currentH = h;
                    currentV = v;
                    graph.setWorkMode(record.workMode);
                    graph.setProfiles(pair, half, h, v);
                    updatePositionSummary(record);
                    validationButton.setEnabled(true);
                    int designSegments = pair.design.segments.size();
                    int topoSegments = pair.topo.segments.size();
                    resultStatus.setText(String.format(Locale.ROOT,
                            "%s · ±%.1f m · %s · Desain %d bagian · Topo %d bagian",
                            record.section.arrowLabel(), half, record.contextLabel(), designSegments, topoSegments));
                    calculateButton.setEnabled(true);
                });
            } catch (Exception failure) {
                main.post(() -> {
                    if (request != calculationGeneration || !resumed || !requireReadyProject()) return;
                    calculateTask = null;
                    resultStatus.setText("Penampang belum dapat dihitung: " + failure.getMessage());
                    graph.setEmptyMessage("Penampang belum dapat dihitung.");
                    calculateButton.setEnabled(true);
                });
            }
        });
    }

    private String sourceName(String role) {
        org.json.JSONObject input = store.input(role);
        return input == null ? role : input.optString("sourceName", role);
    }

    private static String crsLabel(int epsg) {
        int zone = epsg % 100;
        return "WGS 84 / UTM " + zone + (epsg >= 32700 ? "S" : "N") + " · EPSG:" + epsg;
    }

    private static String utcTime(long epochMillis) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format.format(new Date(epochMillis));
    }

    private static String fixLabel(SectionValidationRecord record) {
        return utcTime(record.gpsTimeMillis) + (Double.isFinite(record.gpsAccuracyMeters)
                ? String.format(Locale.ROOT, " · GPS ±%.1f m", record.gpsAccuracyMeters)
                : " · Akurasi GPS tidak tersedia");
    }

    private void updatePositionSummary(SectionValidationRecord record) {
        pointStatus.setText(String.format(Locale.ROOT, "E  %.3f m\nN  %.3f m",
                record.centerX, record.centerY));
        FieldComparison comparison = record.comparison();
        String comparisonLine = comparison.label + "  " + comparison.differenceText();
        String summary = String.format(Locale.ROOT,
                "%s\nSTA 0 m · %.1f m dari %s\n\n%s\n%s\n%s\n\n%s · %s",
                crsLabel(record.epsg), record.halfLengthMeters, record.section.label,
                comparisonLine, comparison.description, comparison.elevationsText(),
                Double.isFinite(record.gpsAccuracyMeters) ? String.format(Locale.ROOT, "GPS ±%.1f m", record.gpsAccuracyMeters) : "Akurasi GPS tidak tersedia",
                new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(record.gpsTimeMillis)));
        android.text.SpannableString styledSummary = new android.text.SpannableString(summary);
        int comparisonStart = summary.indexOf(comparisonLine);
        styledSummary.setSpan(new android.text.style.ForegroundColorSpan(comparison.colorArgb),
                comparisonStart, comparisonStart + comparisonLine.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        elevationStatus.setText(styledSummary);
    }

    /** This dialog holds one immutable profile even while the live GPS continues updating. */
    private void showValidation() {
        if (!refreshSectionLabel() || !requireCurrentLocation()) return;
        if (applyPosition(latestPosition, false) || currentRecord == null) {
            Toast.makeText(this, "Menunggu profil untuk posisi GPS terbaru.", Toast.LENGTH_SHORT).show();
            return;
        }
        final SectionValidationRecord record = currentRecord;
        final String sourceMetadata = currentSourceMetadata;
        Dialog dialog = new Dialog(this, android.R.style.Theme_Material_NoActionBar);
        validationDialog = dialog;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(8), dp(16), dp(12));
        page.setBackgroundColor(0xff080d14);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(button("‹  Kembali", v -> dialog.dismiss()), new LinearLayout.LayoutParams(dp(112), dp(40)));
        TextView title = label("Detail Validasi · " + record.section.arrowLabel(), 20, NAVY, true);
        title.setPadding(dp(14), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        page.addView(header);
        ScrollView scroll = new ScrollView(this);
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        content.addView(label(String.format(Locale.ROOT, "%s     Panjang %.3f m     Azimut %s %.6f°",
                crsLabel(record.epsg), record.halfLengthMeters * 2, record.section.arrowLabel(), record.azimuthDegrees), 12, TEAL, true), margin(0, 12, 0, 10));
        LinearLayout points = new LinearLayout(this);
        points.setOrientation(LinearLayout.HORIZONTAL);
        addValidationPoint(points, record.section.label + " · AWAL GARIS", record.startX, record.startY,
                -record.halfLengthMeters, 0, false, record.section.label);
        addValidationPoint(points, "ANDA · TITIK TENGAH", record.centerX, record.centerY,
                0, record.halfLengthMeters, true, record.section.label);
        addValidationPoint(points, record.section.endLabel() + " · AKHIR GARIS", record.endX, record.endY,
                record.halfLengthMeters, record.halfLengthMeters * 2, false, record.section.label);
        content.addView(points);
        content.addView(label(String.format(Locale.ROOT,
                "Z desain  %.6f m       Z topo  %.6f m       Topo − desain  %+.6f m",
                record.centerDesignZ, record.centerTopoZ, record.centerDz), 15, NAVY, true), margin(0, 10, 0, 5));
        content.addView(label("Konteks: " + record.contextLabel() + "\nRekaman posisi: " + fixLabel(record)
                + "\nDesain: " + record.designSourceName + "     Topo: " + record.topoSourceName
                + "\nElevasi berasal dari model. STA 0 m berada "
                + String.format(Locale.ROOT, "%.3f", record.halfLengthMeters) + " m dari " + record.section.label + ".", 11, MUTED, false), margin(0, 0, 0, 8));
        LinearLayout actions = new LinearLayout(this);
        Button copy = button("Salin koordinat", v -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) clipboard.setPrimaryClip(ClipData.newPlainText("RG8 " + record.section.arrowLabel(), record.validationText()));
            Toast.makeText(this, "Koordinat dan detail garis telah disalin.", Toast.LENGTH_SHORT).show();
        });
        actions.addView(copy, new LinearLayout.LayoutParams(0, dp(42), 1));
        Button export = button("Simpan paket validasi", null);
        export.setOnClickListener(v -> prepareExport(record, sourceMetadata, export, dialog));
        LinearLayout.LayoutParams exportParams = new LinearLayout.LayoutParams(0, dp(42), 1);
        exportParams.leftMargin = dp(10);
        actions.addView(export, exportParams);
        content.addView(actions);
        dialog.setContentView(page);
        dialog.setOnDismissListener(ignored -> { if (validationDialog == dialog) validationDialog = null; });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(-1, -1);
            dialog.getWindow().setStatusBarColor(0xff080d14);
            dialog.getWindow().setNavigationBarColor(0xff080d14);
        }
    }

    private void addValidationPoint(LinearLayout row, String title, double e, double n,
                                    double station, double chainage, boolean center, String startLabel) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        GradientDrawable background = bg(center ? 0xff123039 : 0xff14202d, 12);
        background.setStroke(dp(1), center ? 0xff31938f : 0xff2d4354);
        card.setBackground(background);
        card.addView(label(title, 13, center ? TEAL : NAVY, true));
        TextView coordinates = label(String.format(Locale.ROOT, "E  %.3f m\nN  %.3f m", e, n), 16, NAVY, true);
        coordinates.setTextIsSelectable(true);
        card.addView(coordinates, margin(0, 8, 0, 8));
        card.addView(label(String.format(Locale.ROOT, "STA %+.3f m\nDari %s: %.3f m", station, startLabel, chainage), 11, MUTED, false));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -1, 1);
        if (row.getChildCount() > 0) params.leftMargin = dp(10);
        row.addView(card, params);
    }

    private void prepareExport(SectionValidationRecord record, String sourceMetadata, Button button, Dialog dialog) {
        button.setEnabled(false);
        button.setText("Menyiapkan berkas…");
        final File directory = new File(getFilesDir(), "section-records");
        new Thread(() -> {
            try {
                if (SectionLabelStore.current(this).sequence != record.section.sequence)
                    throw new java.io.IOException("Section ini sudah diekspor. Buka detail section berikutnya.");
                if (!directory.isDirectory() && !directory.mkdirs()) throw new java.io.IOException("Folder rekaman tidak tersedia.");
                File output = File.createTempFile("RG8_Section_" + record.section.label + "_" + record.gpsTimeMillis + "_", ".zip", directory);
                String name = output.getName();
                try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(output))) {
                    zipText(zip, "detail_validasi.txt", record.validationText());
                    zipText(zip, "metadata.txt", record.metadataText() + "\n" + sourceMetadata);
                    zipText(zip, "section_line.csv", record.sectionLineCsv());
                    zipText(zip, "profile_vertices.csv", record.profileVerticesCsv());
                    zipText(zip, "comparison_stations.csv", record.comparisonStationsCsv());
                    zipText(zip, "PETUNJUK.txt", "RG8 - rekaman section GPS " + record.section.arrowLabel() + "\n"
                            + "Gunakan model desain/topo dan CRS yang tercantum dalam metadata.\n"
                            + record.section.label + " adalah ujung awal (station negatif); " + record.section.endLabel() + " ujung akhir (station positif).\n"
                            + "Jarak dari " + record.section.label + " = station relatif pusat + setengah panjang garis.\n"
                            + "Buat section di MineScape dari koordinat " + record.section.arrowLabel() + " dengan satuan meter.\n"
                            + "Bandingkan nilai desain/topo pada comparison_stations.csv.\n"
                            + "Profil mempertahankan triangle sumber; jangan hubungkan segmen yang terpisah.\n"
                            + "Nilai kosong berarti tidak ada data model pada station tersebut.\n"
                            + "Elevasi berasal dari model, bukan tinggi GPS. Datum vertikal mengikuti model sumber.\n"
                            + "Digit desimal tidak menunjukkan ketelitian GPS. Waktu dan akurasi tercatat pada metadata.\n"
                            + "Paket ini belum menyatakan hasil pembandingan dengan perangkat lunak MineScape.\n");
                }
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    dialog.dismiss();
                    startActivity(new Intent(this, SectionExportActivity.class).putExtra("recordFile", name)
                            .putExtra("sectionSequence", record.section.sequence));
                });
            } catch (Exception failure) {
                main.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    button.setEnabled(true);
                    button.setText("Simpan paket validasi");
                    Toast.makeText(this, "Berkas belum dapat dibuat: " + failure.getMessage(), Toast.LENGTH_LONG).show();
                });
            }
        }, "rg8-section-export").start();
    }

    private static void zipText(ZipOutputStream zip, String name, String text) throws java.io.IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private android.text.TextWatcher scaleWatcher() {
        return new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { updateScaleLabel(); }
            @Override public void afterTextChanged(android.text.Editable s) { }
        };
    }

    private void updateScaleLabel() {
        try {
            double h = Double.parseDouble(horizontalScale.getText().toString().trim());
            double v = Double.parseDouble(verticalScale.getText().toString().trim());
            if (Double.isFinite(h) && Double.isFinite(v) && h > 0 && v > 0) {
                scaleStatus.setText(String.format(Locale.ROOT, "H × %.2f • V × %.2f", h, v));
                if (currentProfiles != null) graph.setProfiles(currentProfiles, currentHalfLength, h, v);
            } else scaleStatus.setText("Skala harus lebih besar dari nol.");
        } catch (NumberFormatException invalid) {
            scaleStatus.setText("Masukkan skala angka, contoh 1.0.");
        }
    }

    private LinearLayout card(LinearLayout parent, String title) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        GradientDrawable background = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[] {0xff152231, 0xff101823});
        background.setCornerRadius(dp(16));
        background.setStroke(dp(1), 0xff29394a);
        card.setBackground(background);
        card.addView(label(title, 13, NAVY, true));
        parent.addView(card, margin(0, 0, 0, 9));
        return card;
    }
    private EditText edit(String value) {
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(value);
        input.setTextSize(14);
        input.setTextColor(NAVY);
        input.setHintTextColor(MUTED);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                | android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        input.setPadding(dp(10), dp(6), dp(10), dp(6));
        input.setBackground(bg(0xff0d1721, 8));
        return input;
    }

    private Button button(String value, View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(value);
        button.setAllCaps(false);
        button.setTextSize(13);
        button.setTextColor(new android.content.res.ColorStateList(
                new int[][] {new int[] {-android.R.attr.state_enabled}, new int[] {}},
                new int[] {0xff58717e, TEAL}));
        button.setMinHeight(dp(38));
        button.setPadding(dp(8), 0, dp(8), 0);
        GradientDrawable background = bg(0xff123642, 10);
        background.setStroke(dp(1), 0xff28626c);
        button.setBackground(background);
        FieldUiStyle.button(this, button, true);
        button.setOnClickListener(click);
        return button;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return label;
    }

    private LinearLayout.LayoutParams margin(int left, int top, int right, int bottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(dp(left), dp(top), dp(right), dp(bottom));
        return params;
    }

    private GradientDrawable bg(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (halfLength == null || horizontalScale == null || verticalScale == null) return;
        state.putString("halfLength", halfLength.getText().toString());
        state.putString("horizontalScale", horizontalScale.getText().toString());
        state.putString("verticalScale", verticalScale.getText().toString());
        if (selectedEdgeId != null) state.putInt("referenceEdge", selectedEdgeId);
        if (model != null) state.putString("modelIdentity", model.identity);
        state.putInt("manualDirection", manualDirection);
    }

    @Override protected void onDestroy() {
        if (validationDialog != null) validationDialog.dismiss();
        stopSectionWork();
        super.onDestroy();
    }
}
