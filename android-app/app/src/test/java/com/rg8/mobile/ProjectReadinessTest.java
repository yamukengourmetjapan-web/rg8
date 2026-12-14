package com.rg8.mobile;

import static org.junit.Assert.*;

import java.io.File;
import java.io.RandomAccessFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class ProjectReadinessTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();

    private File triangleFiles() throws Exception {
        File directory = temporary.newFolder();
        sized(directory, "surface.tri", 112);
        sized(directory, "surface.tri.edg", 180);
        sized(directory, "surface.tri.vrt", 64);
        return directory;
    }

    private File orthoFile() throws Exception {
        File directory = temporary.newFolder();
        sized(directory, "ortho.pdf", 512);
        return directory;
    }

    private void sized(File directory, String name, long length) throws Exception {
        try (RandomAccessFile file = new RandomAccessFile(new File(directory, name), "rw")) {
            file.setLength(length);
        }
    }

    private ProjectReadiness.Input triangle(File directory) {
        return ProjectReadiness.triangle(true, directory, "TRIANGLE_PACKAGE",
                "NATIVE_TOPOLOGY_TESTED_PASS", "TESTED_PASS", 2, 5, 4, 2);
    }

    private ProjectReadiness.Input ortho(File directory) {
        return ProjectReadiness.ortho(true, directory, "ORTHO_FILE", "ortho.pdf",
                "VALIDATED", "DECODED", "GEOREFERENCED_MAP", 512);
    }

    @Test public void opensOnlyAfterAllThreeValidatedInputsArePresent() throws Exception {
        ProjectReadiness.Input design = triangle(triangleFiles());
        ProjectReadiness.Input topo = triangle(triangleFiles());
        ProjectReadiness.Input ortho = ortho(orthoFile());
        ProjectReadiness ready = new ProjectReadiness(design, topo, ortho);
        assertTrue(ready.isReady());
        assertEquals(3, ready.validCount());
        assertEquals("VALID", ready.input("design").label());
        for (int missing = 0; missing < 3; missing++) {
            ProjectReadiness.Input[] inputs = {design, topo, ortho};
            inputs[missing] = ProjectReadiness.missing();
            ProjectReadiness gated = new ProjectReadiness(inputs[0], inputs[1], inputs[2]);
            assertFalse(gated.isReady());
            assertEquals(2, gated.validCount());
            assertTrue(gated.message().contains("terkunci"));
        }
    }

    @Test public void emptyProjectReportsAllMissingRequirements() {
        ProjectReadiness readiness = new ProjectReadiness(null, null, null);
        assertFalse(readiness.isReady());
        assertEquals(0, readiness.validCount());
        assertTrue(readiness.message().contains("Triangle Desain"));
        assertTrue(readiness.message().contains("Triangle Topo"));
        assertTrue(readiness.message().contains("Ortho / Peta"));
    }

    @Test public void previouslyImportedTriangleWithoutTopologyProofStaysLocked() throws Exception {
        ProjectReadiness.Input old = ProjectReadiness.triangle(true, triangleFiles(), "TRIANGLE_PACKAGE",
                "HEADER_VALIDATED", "", 2, 5, 4, 2);
        assertFalse(old.isValid());
        assertEquals("PERLU VALIDASI", old.label());
        assertTrue(old.reason().contains("Impor ulang"));
    }

    @Test public void copyingTriangleFilesAloneDoesNotActivateDataset() throws Exception {
        ProjectReadiness.Input staged = ProjectReadiness.triangle(false, triangleFiles(), "TRIANGLE_PACKAGE",
                "NATIVE_TOPOLOGY_TESTED_PASS", "TESTED_PASS", 2, 5, 4, 2);
        assertFalse(staged.isValid());
        assertEquals("BELUM DIIMPOR", staged.label());
    }

    @Test public void removingAnyTriangleComponentImmediatelyLocksProject() throws Exception {
        for (String part : new String[] {"surface.tri", "surface.tri.edg", "surface.tri.vrt"}) {
            File folder = triangleFiles();
            assertTrue(triangle(folder).isValid());
            assertTrue(new File(folder, part).delete());
            assertFalse(triangle(folder).isValid());
        }
    }

    @Test public void truncatedTriangleComponentInvalidatesPriorImportProof() throws Exception {
        File folder = triangleFiles();
        sized(folder, "surface.tri.edg", 179);
        assertFalse(triangle(folder).isValid());
        sized(folder, "surface.tri.edg", 181);
        assertFalse(triangle(folder).isValid());
    }

    @Test public void emptyOrInconsistentValidatedFaceCountsRemainLocked() throws Exception {
        File folder = triangleFiles();
        assertFalse(ProjectReadiness.triangle(true, folder, "TRIANGLE_PACKAGE",
                "NATIVE_TOPOLOGY_TESTED_PASS", "TESTED_PASS", 2, 5, 4, 0).isValid());
        assertFalse(ProjectReadiness.triangle(true, folder, "TRIANGLE_PACKAGE",
                "NATIVE_TOPOLOGY_TESTED_PASS", "TESTED_PASS", 2, 5, 4, 3).isValid());
        assertFalse(ProjectReadiness.triangle(true, folder, "TRIANGLE_PACKAGE",
                "NATIVE_TOPOLOGY_TESTED_PASS", "TESTED_PASS", Long.MAX_VALUE, 5, 4, 2).isValid());
    }

    @Test public void decodedPdfWithoutGeoreferencingDoesNotUnlockMap() throws Exception {
        File folder = orthoFile();
        assertFalse(ProjectReadiness.ortho(true, folder, "ORTHO_FILE", "ortho.pdf",
                "", "DECODED", "GEOREFERENCED_MAP", 512).isValid());
        assertFalse(ProjectReadiness.ortho(true, folder, "ORTHO_FILE", "ortho.pdf",
                "VALIDATED", "", "GEOREFERENCED_MAP", 512).isValid());
    }

    @Test public void missingOrTruncatedOrthoInvalidatesPriorImportProof() throws Exception {
        File folder = orthoFile();
        assertTrue(ortho(folder).isValid());
        sized(folder, "ortho.pdf", 511);
        assertFalse(ortho(folder).isValid());
        assertTrue(new File(folder, "ortho.pdf").delete());
        assertFalse(ortho(folder).isValid());
    }

    @Test public void unsafeOrUnsupportedOrthoFilenameCannotEscapeDataset() throws Exception {
        File folder = orthoFile();
        for (String name : new String[] {"../ortho.pdf", "nested/ortho.pdf", "ortho.jpg", ""}) {
            assertFalse(ProjectReadiness.ortho(true, folder, "ORTHO_FILE", name,
                    "VALIDATED", "DECODED", "GEOREFERENCED_MAP", 512).isValid());
        }
    }

    @Test public void emptyOrthoWithSuccessfulReceiptIsStillInvalid() throws Exception {
        File folder = orthoFile();
        sized(folder, "ortho.pdf", 0);
        assertFalse(ProjectReadiness.ortho(true, folder, "ORTHO_FILE", "ortho.pdf",
                "VALIDATED", "DECODED", "GEOREFERENCED_MAP", 0).isValid());
    }

    @Test public void directoryCannotStandInForAnImportedFile() throws Exception {
        File folder = orthoFile();
        assertTrue(new File(folder, "ortho.pdf").delete());
        assertTrue(new File(folder, "ortho.pdf").mkdir());
        assertFalse(ortho(folder).isValid());
    }

    @Test public void missingDisposalDoesNotBlockPitProject() throws Exception {
        ProjectReadiness ready=new ProjectReadiness(triangle(triangleFiles()),null,
                triangle(triangleFiles()),ortho(orthoFile()));
        assertTrue(ready.isReady());
        assertFalse(ready.input("disposal").isPresent());
        assertEquals(3,ready.validCount());assertEquals(3,ready.expectedCount());
    }

    @Test public void disposalOnlyProjectCanOpenWithTopoAndOrtho() throws Exception {
        ProjectReadiness ready=new ProjectReadiness(null,triangle(triangleFiles()),
                triangle(triangleFiles()),ortho(orthoFile()));
        assertTrue(ready.isReady());
        assertTrue(ready.input("disposal").isPresent());
        assertFalse(ready.input("design").isPresent());
        assertEquals(3,ready.validCount());assertEquals(3,ready.expectedCount());
    }

    @Test public void bothDesignsCountAsFourValidInputs() throws Exception {
        ProjectReadiness ready=new ProjectReadiness(triangle(triangleFiles()),triangle(triangleFiles()),
                triangle(triangleFiles()),ortho(orthoFile()));
        assertTrue(ready.isReady());assertEquals(4,ready.validCount());assertEquals(4,ready.expectedCount());
    }

    @Test public void corruptOptionalDesignBlocksRatherThanSilentlyIgnoringItsCoverage() throws Exception {
        ProjectReadiness.Input good=triangle(triangleFiles());
        File broken=triangleFiles();sized(broken,"surface.tri.vrt",63);
        ProjectReadiness.Input invalid=triangle(broken);
        assertTrue(invalid.isPresent());assertFalse(invalid.isValid());
        ProjectReadiness pitWithBrokenDisposal=new ProjectReadiness(good,invalid,good,ortho(orthoFile()));
        assertFalse(pitWithBrokenDisposal.isReady());
        assertTrue(pitWithBrokenDisposal.message().contains("Triangle Desain Disposal"));
        assertEquals(4,pitWithBrokenDisposal.expectedCount());
        ProjectReadiness disposalWithBrokenPit=new ProjectReadiness(invalid,good,good,ortho(orthoFile()));
        assertFalse(disposalWithBrokenPit.isReady());
        assertTrue(disposalWithBrokenPit.message().contains("Triangle Desain Pit"));
    }

    @Test public void noDesignCannotBeReplacedByTopoAndOrthoAlone() throws Exception {
        ProjectReadiness project=new ProjectReadiness(null,null,triangle(triangleFiles()),ortho(orthoFile()));
        assertFalse(project.isReady());
        assertTrue(project.message().contains("Pit atau Disposal"));
        assertEquals(2,project.validCount());assertEquals(3,project.expectedCount());
    }
}
