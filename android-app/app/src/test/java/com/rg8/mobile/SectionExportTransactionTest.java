package com.rg8.mobile;

import static org.junit.Assert.*;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public final class SectionExportTransactionTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    private static final class MemorySequence implements SectionExportTransaction.Sequence {
        long value;
        boolean failCommit;
        int completed;
        MemorySequence(long value) { this.value = value; }
        @Override public SectionLabelSequence.Token current() { return SectionLabelSequence.token(value); }
        @Override public boolean complete(SectionLabelSequence.Token captured) throws IOException {
            if (failCommit) throw new IOException("Cannot persist sequence");
            long next = SectionLabelSequence.afterSuccessfulExport(value, captured);
            if (value == next) return false;
            value = next;
            completed++;
            return true;
        }
    }

    private File source() throws IOException {
        File source = temp.newFile();
        Files.write(source.toPath(), new byte[]{80, 75, 3, 4, 10, 20, 30});
        return source;
    }

    @Test public void startsAtAAndChangesOnlyAfterDestinationCloses() throws Exception {
        MemorySequence state = new MemorySequence(0);
        SectionLabelSequence.Token captured = state.current();
        assertEquals("A → A′", captured.arrowLabel());
        ByteArrayOutputStream destination = new ByteArrayOutputStream() {
            @Override public void close() throws IOException {
                assertEquals(0, state.value);
                super.close();
            }
        };
        File source = source();
        SectionExportTransaction.save(source, () -> destination, state, captured);
        assertArrayEquals(Files.readAllBytes(source.toPath()), destination.toByteArray());
        assertEquals("B", state.current().label);
        assertEquals("A", captured.label);
        assertEquals(1, state.completed);
    }

    @Test public void openingFailureDoesNotConsumeLetter() throws Exception {
        MemorySequence state = new MemorySequence(0);
        File source = source();
        assertThrows(IOException.class, () -> SectionExportTransaction.save(source,
                () -> { throw new IOException("Picker destination unavailable"); }, state, state.current()));
        assertEquals("A", state.current().label);
        assertEquals(0, state.completed);
    }

    @Test public void writeFailureDoesNotConsumeLetter() throws Exception {
        MemorySequence state = new MemorySequence(6);
        File source = source();
        OutputStream destination = new OutputStream() {
            @Override public void write(int value) throws IOException { throw new IOException("Disk full"); }
        };
        assertThrows(IOException.class, () -> SectionExportTransaction.save(source,
                () -> destination, state, state.current()));
        assertEquals("G", state.current().label);
        assertEquals(0, state.completed);
    }

    @Test public void closeFailureDoesNotConsumeLetter() throws Exception {
        MemorySequence state = new MemorySequence(25);
        File source = source();
        OutputStream destination = new ByteArrayOutputStream() {
            @Override public void close() throws IOException { throw new IOException("Provider close failed"); }
        };
        assertThrows(IOException.class, () -> SectionExportTransaction.save(source,
                () -> destination, state, state.current()));
        assertEquals("Z", state.current().label);
        assertEquals(0, state.completed);
    }

    @Test public void duplicateOrStaleExportCannotWriteOrAdvanceTwice() throws Exception {
        MemorySequence state = new MemorySequence(0);
        SectionLabelSequence.Token captured = state.current();
        File source = source();
        SectionExportTransaction.save(source, ByteArrayOutputStream::new, state, captured);
        assertThrows(IOException.class, () -> SectionExportTransaction.save(source,
                () -> { fail("A stale record must be rejected before opening a destination"); return null; },
                state, captured));
        assertEquals(1, state.value);
        assertEquals(1, state.completed);
    }

    @Test public void zWrapsToAWithoutReusingTheOldExportToken() throws Exception {
        MemorySequence state = new MemorySequence(0);
        SectionLabelSequence.Token oldA = state.current();
        File source = source();
        for (int i = 0; i < 26; i++) {
            assertEquals(String.valueOf((char) ('A' + i)), state.current().label);
            SectionExportTransaction.save(source, ByteArrayOutputStream::new, state, state.current());
        }
        assertEquals("A", state.current().label);
        assertEquals(26, state.current().sequence);
        assertThrows(IOException.class, () -> SectionExportTransaction.save(source,
                ByteArrayOutputStream::new, state, oldA));
        assertEquals(26, state.value);
        SectionExportTransaction.save(source, ByteArrayOutputStream::new, state, state.current());
        assertEquals("B", state.current().label);
    }

    @Test public void unavailablePersistenceReportsFailureAndRetainsSequence() throws Exception {
        MemorySequence state = new MemorySequence(3);
        state.failCommit = true;
        File source = source();
        assertThrows(IOException.class, () -> SectionExportTransaction.save(source,
                ByteArrayOutputStream::new, state, state.current()));
        assertEquals("D", state.current().label);
        assertEquals(0, state.completed);
    }
}
