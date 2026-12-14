package com.rg8.mobile;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

/** Stream-boundary tests only; no Android framework methods execute on the JVM. */
public final class GnssNavigationStoreTest {
    @Test public void copyPreservesNavigationBytesAcrossShortReadsAndDoesNotOwnStreams() throws Exception {
        byte[] bytes = new byte[40001];
        for (int i=0;i<bytes.length;i++) bytes[i]=(byte)(i%251);
        TrackedInput input=new TrackedInput(bytes,7);
        TrackedOutput output=new TrackedOutput();
        assertEquals(bytes.length,GnssNavigationStore.copyBounded(input,output));
        assertArrayEquals(bytes,output.toByteArray());
        assertFalse(input.closed);assertFalse(output.closed);
    }

    @Test public void emptyInputIsRejectedAndNoOutputIsWritten() throws Exception {
        TrackedOutput output=new TrackedOutput();
        try {
            GnssNavigationStore.copyBounded(new ByteArrayInputStream(new byte[0]),output);
            fail("An empty NAV must not replace the cached file");
        } catch (IOException expected) {assertTrue(expected.getMessage().contains("kosong"));}
        assertEquals(0,output.size());assertFalse(output.closed);
    }

    @Test public void exactLimitIsAcceptedWithoutTruncation() throws Exception {
        CountingOutput output=new CountingOutput();
        assertEquals(GnssNavigationStore.MAX_BYTES,GnssNavigationStore.copyBounded(
                new SizedInput(GnssNavigationStore.MAX_BYTES),output));
        assertEquals(GnssNavigationStore.MAX_BYTES,output.count);
    }

    @Test public void byteBeyondLimitFailsBeforeWritingBeyondTheLimit() throws Exception {
        CountingOutput output=new CountingOutput();
        try {
            GnssNavigationStore.copyBounded(new SizedInput(GnssNavigationStore.MAX_BYTES+1),output);
            fail("Oversized navigation input must fail");
        } catch (IOException expected) {assertTrue(expected.getMessage().contains("melebihi"));}
        assertEquals(GnssNavigationStore.MAX_BYTES,output.count);
    }

    @Test public void providerReadFailureIsPropagatedWithItsOriginalCause() throws Exception {
        IOException failure=new IOException("provider became unavailable");
        InputStream input=new InputStream(){
            int calls;
            @Override public int read() throws IOException {throw failure;}
            @Override public int read(byte[] b,int off,int len)throws IOException {
                if(calls++>0)throw failure;
                byte[] first="RINEX".getBytes(StandardCharsets.US_ASCII);
                System.arraycopy(first,0,b,off,first.length);return first.length;
            }
        };
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        try {GnssNavigationStore.copyBounded(input,output);fail("Read failure must escape");}
        catch(IOException expected){assertSame(failure,expected);}
        assertEquals("RINEX",output.toString("US-ASCII"));
    }

    @Test public void storageWriteFailureIsNotReportedAsSuccessfulImport() throws Exception {
        IOException failure=new IOException("storage full");
        OutputStream output=new OutputStream(){
            @Override public void write(int b)throws IOException {throw failure;}
            @Override public void write(byte[] b,int off,int len)throws IOException {throw failure;}
        };
        try {
            GnssNavigationStore.copyBounded(new ByteArrayInputStream(new byte[]{1,2,3}),output);
            fail("Write failure must escape");
        }catch(IOException expected){assertSame(failure,expected);}
    }

    private static final class TrackedInput extends ByteArrayInputStream {
        boolean closed;private final int chunk;
        TrackedInput(byte[] bytes,int chunk){super(bytes);this.chunk=chunk;}
        @Override public int read(byte[] b,int off,int len){return super.read(b,off,Math.min(chunk,len));}
        @Override public void close()throws IOException{closed=true;super.close();}
    }
    private static final class TrackedOutput extends ByteArrayOutputStream {
        boolean closed;
        @Override public void close()throws IOException{closed=true;super.close();}
    }
    private static final class CountingOutput extends OutputStream {
        long count;
        @Override public void write(int b){count++;}
        @Override public void write(byte[] b,int off,int len){count+=len;}
    }
    private static final class SizedInput extends InputStream {
        long remaining;
        SizedInput(long size){remaining=size;}
        @Override public int read(){if(remaining==0)return -1;remaining--;return 0;}
        @Override public int read(byte[] b,int off,int len){
            if(remaining==0)return -1;
            int n=(int)Math.min(remaining,len);remaining-=n;return n;
        }
    }
}
