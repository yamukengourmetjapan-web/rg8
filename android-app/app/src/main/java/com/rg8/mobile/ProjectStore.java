package com.rg8.mobile;

import android.content.Context;
import android.util.AtomicFile;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** Local-only project state and transactional dataset activation. */
public final class ProjectStore {
    private final File root;
    private final AtomicFile stateFile;
    private JSONObject state;
    private static boolean recoveryComplete;

    public ProjectStore(Context context) throws IOException {
        root = new File(context.getFilesDir(), "rg8");
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("Cannot create RG8 private storage");
        }
        stateFile = new AtomicFile(new File(root, "project.json"));
        state = readState();
        synchronized (ProjectStore.class) {
            if (!recoveryComplete) {
                cleanupStaging();
                cleanupOrphanDatasets();
                recoveryComplete = true;
            }
        }
    }

    private JSONObject readState() throws IOException {
        try (FileInputStream input = stateFile.openRead();
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                bytes.write(buffer, 0, count);
            }
            return new JSONObject(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
        } catch (java.io.FileNotFoundException missing) {
            return defaultState();
        } catch (JSONException invalid) {
            throw new IOException("Project metadata is unreadable; no model was activated", invalid);
        }
    }

    private JSONObject defaultState() {
        JSONObject result = new JSONObject();
        JSONObject inputs = new JSONObject();
        try {
            result.put("schemaVersion", 1);
            result.put("projectName", "RG8 Project");
            result.put("inputs", inputs);
            result.put("workMode", "UNSET");
            result.put("designRevision", "");
            result.put("orthoDesignRevision", "");
            result.put("orthoPairConfirmedByOperator", false);
            result.put("orthoDate", "");
            result.put("topoReferenceDate", "");
            result.put("coordinateProfileStatus", "MISSING_INPUT");
            result.put("checkpoint", JSONObject.NULL);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        return result;
    }

    public synchronized JSONObject snapshot() {
        try {
            return new JSONObject(state.toString());
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public synchronized String projectName() {
        return state.optString("projectName", "RG8 Project");
    }

    public synchronized void setProjectName(String name) throws IOException {
        String safe = name == null ? "" : name.trim();
        if (safe.isEmpty()) {
            throw new IOException("Nama proyek belum diisi");
        }
        put(state, "projectName", safe);
        writeState();
    }

    public synchronized boolean hasInput(String role) {
        return inputs().optJSONObject(role) != null;
    }

    public synchronized JSONObject input(String role) {
        JSONObject value = inputs().optJSONObject(role);
        if (value == null) {
            return null;
        }
        try {
            return new JSONObject(value.toString());
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Uses persisted import results and tiny file-stat checks, not model/raster loading. */
    public synchronized ProjectReadiness readiness() {
        return new ProjectReadiness(inputReadiness("design"), inputReadiness("disposal"),
                inputReadiness("topo"), inputReadiness("ortho"));
    }

    public synchronized ProjectReadiness.Input inputReadiness(String role) {
        validateRole(role);
        JSONObject record = inputs().optJSONObject(role);
        if (record == null) return ProjectReadiness.missing();
        String path = record.optString("relativePath", "");
        if (!path.isEmpty() && !path.matches("datasets/" + role + "(?:-[a-fA-F0-9-]{36})?"))
            return ProjectReadiness.invalid("Lokasi berkas tidak valid. Impor ulang data proyek.");
        File directory = datasetDirectory(role);
        if ("ortho".equals(role)) {
            return ProjectReadiness.ortho(true, directory, record.optString("kind"),
                    record.optString("fileName"), record.optString("georeferencingStatus"),
                    record.optString("previewStatus"), record.optString("formatStatus"),
                    record.optLong("bytes", -1));
        }
        JSONObject header = record.optJSONObject("header");
        return ProjectReadiness.triangle(true, directory, record.optString("kind"),
                record.optString("validationStatus"), record.optString("topologyStatus"),
                header == null ? -1 : header.optLong("allocatedFaces", -1),
                header == null ? -1 : header.optLong("allocatedEdges", -1),
                header == null ? -1 : header.optLong("allocatedVertices", -1),
                record.optLong("validFaces", -1));
    }

    public File rootDirectory() {
        return root;
    }

    /** Coordinate agreement is bound to the exact imported datasets, not their names. */
    public synchronized int triangleCrsEpsg() {
        JSONObject profile=state.optJSONObject("triangleCoordinates");
        if(profile==null)return 0;
        int epsg=profile.optInt("epsg",0);
        String source=profile.optString("verificationSource","");
        if(!isWgs84Utm(epsg)||(!source.equals("OPERATOR_CONFIRMED")&&!source.equals("MAP_GEOMETRY_MATCH")))return 0;
        JSONObject ortho=inputs().optJSONObject("ortho");
        if(ortho==null||ortho.optInt("epsg",0)!=epsg)return 0;
        String[] roles={"design","disposal","topo","ortho"};
        String[] active=new String[4],confirmed=new String[4];
        for(int i=0;i<roles.length;i++){
            String role=roles[i];
            String fingerprint=inputFingerprint(role);
            if((hasInput(role)||"topo".equals(role)||"ortho".equals(role))&&fingerprint.isEmpty())return 0;
            active[i]=fingerprint;confirmed[i]=profile.optString(role+"Fingerprint","");
        }
        return ProjectCoordinateBinding.matches(active,confirmed)?epsg:0;
    }

    /** An old generic design is never silently reinterpreted as a pit. */
    public synchronized GeometryEngine.Mode designWorkMode(String role) {
        if(!"design".equals(role)&&!"disposal".equals(role))return GeometryEngine.Mode.UNSET;
        JSONObject record=inputs().optJSONObject(role);
        String mode=record==null?"":record.optString("workContext","");
        return ProjectCoordinateBinding.designMode(role,mode);
    }

    public synchronized boolean needsDesignRoleConfirmation() {
        return (hasInput("design")&&designWorkMode("design")==GeometryEngine.Mode.UNSET)
                ||(hasInput("disposal")&&designWorkMode("disposal")==GeometryEngine.Mode.UNSET);
    }

    public synchronized int suggestedTriangleEpsg() {
        JSONObject ortho=inputs().optJSONObject("ortho");
        int epsg=ortho==null?0:ortho.optInt("epsg",0);
        return isWgs84Utm(epsg)?epsg:0;
    }

    public synchronized void confirmTriangleCrs(int epsg) throws IOException {
        confirmTriangleCrs(epsg,false);
    }

    /** confirmDesignRoles is used only after the Data Proyek dialog names both roles explicitly. */
    public synchronized void confirmTriangleCrs(int epsg, boolean confirmDesignRoles) throws IOException {
        if(!readiness().isReady()||epsg!=suggestedTriangleEpsg()||!isWgs84Utm(epsg))
            throw new IOException("Data proyek dan acuan UTM belum siap dikonfirmasi.");
        JSONObject profile=new JSONObject();
        put(profile,"epsg",epsg);
        put(profile,"verificationSource","OPERATOR_CONFIRMED");
        put(profile,"verifiedAtEpochMs",System.currentTimeMillis());
        for(String role:new String[]{"design","disposal","topo","ortho"})
            put(profile,role+"Fingerprint",inputFingerprint(role));
        JSONObject previous=state;
        JSONObject updated=snapshot();
        put(updated,"triangleCoordinates",profile);
        if(confirmDesignRoles){
            JSONObject items=updated.optJSONObject("inputs");
            for(String role:new String[]{"design","disposal"}){
                JSONObject record=items==null?null:items.optJSONObject(role);
                if(record!=null){
                    put(record,"workContext","design".equals(role)?"CUT":"FILL");
                    put(record,"workContextSource","OPERATOR_CONFIRMED_IMPORT_ROLE");
                }
            }
        }
        state=updated;
        try{writeState();}catch(IOException failure){state=previous;throw failure;}
    }

    public synchronized String inputFingerprint(String role) {
        JSONObject item=inputs().optJSONObject(role);
        if(item==null)return "";
        if("ortho".equals(role))return item.optString("sha256","");
        JSONObject hashes=item.optJSONObject("sha256");
        if(hashes==null)return "";
        String tri=hashes.optString("tri",""),edg=hashes.optString("edg",""),vrt=hashes.optString("vrt","");
        return tri.isEmpty()||edg.isEmpty()||vrt.isEmpty()?"":tri+"|"+edg+"|"+vrt;
    }

    private static boolean isWgs84Utm(int epsg) {
        return (epsg>=32601&&epsg<=32660)||(epsg>=32701&&epsg<=32760);
    }

    public File stagingDirectory() throws IOException {
        File stagingRoot = new File(root, "staging");
        if (!stagingRoot.isDirectory() && !stagingRoot.mkdirs()) {
            throw new IOException("Cannot create temporary import storage");
        }
        File session = new File(stagingRoot, UUID.randomUUID().toString());
        if (!session.mkdirs()) {
            throw new IOException("Cannot create temporary import folder");
        }
        return session;
    }

    public File datasetDirectory(String role) {
        validateRole(role);
        JSONObject record = input(role);
        if (record != null) {
            String path = record.optString("relativePath", "");
            if (path.matches("datasets/" + role + "(?:-[a-fA-F0-9-]{36})?"))
                return new File(root, path);
        }
        return new File(new File(root, "datasets"), role);
    }

    /** Activate a validated replacement with an atomic state switch. Old data stays
     * available until metadata has committed; abandoned directories are recovered
     * on next launch. */
    public synchronized void replaceOrthoDataset(File staged, JSONObject metadata) throws IOException {
        File oldDirectory = hasInput("ortho") ? datasetDirectory("ortho") : null;
        String relative = "datasets/ortho-" + UUID.randomUUID();
        File destination = new File(root, relative);
        Files.createDirectories(destination.getParentFile().toPath());
        Files.move(staged.toPath(), destination.toPath());
        JSONObject previous = state;
        JSONObject updated = snapshot();
        try {
            put(metadata, "relativePath", relative);
            put(updated.getJSONObject("inputs"), "ortho", metadata);
            state = updated;
            writeState();
        } catch (Exception failure) {
            state = previous;
            deleteTree(destination);
            throw new IOException("Ortho baru gagal disimpan; peta lama tetap tersedia.", failure);
        }
        if (oldDirectory != null && !oldDirectory.equals(destination)) {
            try { deleteTree(oldDirectory); } catch (IOException ignored) { /* next-launch cleanup */ }
        }
    }

    public synchronized void activateDataset(String role, File stagedDirectory, JSONObject metadata)
            throws IOException {
        validateRole(role);
        if (hasInput(role)) {
            throw new IOException("Hapus input aktif sebelum menggantinya");
        }
        File destination = datasetDirectory(role);
        if (destination.exists()) {
            throw new IOException("Data tujuan sudah ada; hapus input lama terlebih dahulu");
        }
        File parent = destination.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Cannot create dataset storage");
        }
        try {
            Files.move(stagedDirectory.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(stagedDirectory.toPath(), destination.toPath());
        }
        JSONObject previous = state;
        JSONObject updated = snapshot();
        try {
            JSONObject inputMap = updated.optJSONObject("inputs");
            if (inputMap == null) {
                inputMap = new JSONObject();
                put(updated, "inputs", inputMap);
            }
            put(metadata, "relativePath", "datasets/" + role);
            put(inputMap, role, metadata);
            state = updated;
            writeState();
        } catch (IOException failure) {
            state = previous;
            deleteTree(destination);
            throw failure;
        }
    }

    public synchronized void deleteInput(String role) throws IOException {
        validateRole(role);
        File oldDirectory = datasetDirectory(role);
        JSONObject updated = snapshot();
        JSONObject inputMap = updated.optJSONObject("inputs");
        if (inputMap == null) {
            inputMap = new JSONObject();
            put(updated, "inputs", inputMap);
        }
        inputMap.remove(role);
        if ("design".equals(role)) {
            put(updated, "designRevision", "");
        }
        if ("design".equals(role) || "ortho".equals(role)) {
            put(updated, "orthoDesignRevision", "");
            put(updated, "orthoPairConfirmedByOperator", false);
            put(updated, "orthoDate", "");
        }
        if ("topo".equals(role)) {
            put(updated, "topoReferenceDate", "");
        }
        JSONObject previous=state;
        state = updated;
        try{writeState();}catch(IOException failure){state=previous;throw failure;}

        deleteTree(oldDirectory);
    }

    public synchronized void setWorkMode(String mode) throws IOException {
        if (!"UNSET".equals(mode) && !"CUT".equals(mode) && !"FILL".equals(mode)) {
            throw new IOException("Mode pekerjaan tidak dikenal");
        }
        put(state, "workMode", mode);
        writeState();
    }

    public synchronized String workMode() {
        return state.optString("workMode", "UNSET");
    }

    public synchronized void saveMetadata(
            String designRevision,
            String orthoDesignRevision,
            boolean pairConfirmed,
            String orthoDate,
            String topoDate
    ) throws IOException {
        put(state, "designRevision", clean(designRevision));
        put(state, "orthoDesignRevision", clean(orthoDesignRevision));
        put(state, "orthoPairConfirmedByOperator", pairConfirmed);
        put(state, "orthoDate", clean(orthoDate));
        put(state, "topoReferenceDate", clean(topoDate));
        writeState();
    }

    public synchronized void setCheckpoint(JSONObject checkpoint) throws IOException {
        put(state, "checkpoint", checkpoint == null ? JSONObject.NULL : checkpoint);
        writeState();
    }

    public synchronized JSONObject checkpoint() {
        JSONObject value = state.optJSONObject("checkpoint");
        if (value == null) {
            return null;
        }
        try {
            return new JSONObject(value.toString());
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void put(JSONObject object, String key, Object value) throws IOException {
        try {
            object.put(key, value);
        } catch (JSONException failure) {
            throw new IOException("Cannot update project metadata", failure);
        }
    }
    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private JSONObject inputs() {
        JSONObject value = state.optJSONObject("inputs");
        return value == null ? new JSONObject() : value;
    }

    private void writeState() throws IOException {
        FileOutputStream output = stateFile.startWrite();
        try {
            output.write(state.toString(2).getBytes(StandardCharsets.UTF_8));
            stateFile.finishWrite(output);
        } catch (Exception failure) {
            stateFile.failWrite(output);
            if (failure instanceof IOException) {
                throw (IOException) failure;
            }
            throw new IOException("Cannot save project metadata", failure);
        }
    }

    private void cleanupOrphanDatasets() throws IOException {
        File[] datasets = new File(root, "datasets").listFiles();
        if (datasets == null) return;
        for (File directory : datasets) {
            if (!directory.getName().matches("(?:ortho|design|disposal|topo)(?:-[a-fA-F0-9-]{36})?")) continue;
            boolean active = false;
            for (String role : new String[] {"ortho", "design", "disposal", "topo"})
                active |= hasInput(role) && directory.equals(datasetDirectory(role));
            if (!active) deleteTree(directory);
        }
    }
    private void cleanupStaging() throws IOException {
        File staging = new File(root, "staging");
        deleteTree(staging);
    }

    private static void validateRole(String role) {
        if (!"ortho".equals(role) && !"design".equals(role) && !"disposal".equals(role) && !"topo".equals(role)) {
            throw new IllegalArgumentException("Unknown input role: " + role);
        }
    }

    public static void deleteTree(File file) throws IOException {
        if (!file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        if (!file.delete() && file.exists()) {
            throw new IOException("Cannot remove local file: " + file.getName());
        }
    }
}
