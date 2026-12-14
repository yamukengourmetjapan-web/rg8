package com.rg8.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

/** Receiver-clock conversion and signal identity tests; no Android runtime or invented position fix. */
public final class GnssMixedEpochBuilderTest {
    private static final int FULL_TOW=1|8, GAL_LOCK=1024, GAL_SECONDARY=2048, TOW_KNOWN=16384;
    private static final long TOW=100_000_000_000L, TX=TOW-70_000_000L;
    private static final double F=GnssEpochBuilder.GPS_L1_HZ,C=GnssEpochBuilder.LIGHT_SPEED;

    private GnssEpochBuilder epoch(long tow,double bias){
        long hardware=87654321000L;
        return GnssEpochBuilder.begin(hardware,hardware-(2445*GnssEpochBuilder.WEEK_NANOS+tow),bias);
    }
    private boolean gps(GnssEpochBuilder e,int svid,long tx,long sigma,double cn0){
        return e.addGpsL1(svid,FULL_TOW,tx,sigma,0,F,cn0,-123.4,.1,100,1);
    }
    private boolean gal(GnssEpochBuilder e,int svid,String code,int state,long tx,long sigma,double cn0){
        return e.addGalileoE1(svid,state,code,tx,sigma,0,F,cn0,-123.4,.1,100,1);
    }

    @Test public void equalSvidInDifferentConstellationsRemainsTwoIndependentObservations(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gal(e,12,"C",GAL_LOCK|TOW_KNOWN,TX-1_000_000,20,42));
        assertTrue(gps(e,12,TX,10,35));
        assertEquals(2,e.count());assertEquals(1,e.gpsCount());assertEquals(1,e.galileoCount());
        assertEquals(0,e.duplicateCount());assertEquals(6,e.minimumObservationCount());
        double[] mixed=e.mixedMeasurements();assertEquals(16,mixed.length);
        assertEquals(1,mixed[0],0);assertEquals(12,mixed[1],0);
        assertEquals(.07*C,mixed[2],1e-6);
        assertEquals(6,mixed[8],0);assertEquals(12,mixed[9],0);
        assertEquals(.071*C,mixed[10],1e-6);
        assertEquals(5,e.measurements().length);
        assertEquals(.07*C,e.measurements()[1],1e-6);
        assertTrue(Double.isNaN(e.measurements()[4]));
    }

    @Test public void galileoCodesRemainExplicitInTheMixedContract(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gal(e,1,"C",FULL_TOW,TX,10,35));
        assertTrue(gal(e,2,"B",FULL_TOW,TX,10,35));
        assertTrue(gal(e,3,"X",FULL_TOW,TX,10,35));
        assertEquals(1,e.mixedMeasurements()[5],0);
        assertEquals(2,e.mixedMeasurements()[13],0);
        assertEquals(3,e.mixedMeasurements()[21],0);
        assertEquals(0,e.measurements().length);
    }

    @Test public void fullTowWithGalileoSpecificLockDoesNotRequireGpsGenericLock(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gal(e,1,"B",GAL_LOCK|TOW_KNOWN,TX,10,35));
        assertTrue(gal(e,2,"C",GAL_SECONDARY|TOW_KNOWN,TX,10,35));
        assertTrue(gal(e,3,"X",GAL_SECONDARY|TOW_KNOWN,TX,10,35));
        assertFalse(gal(e,4,"B",GAL_SECONDARY|TOW_KNOWN,TX,10,35));
        assertEquals(GnssEpochBuilder.Rejection.CODE_NOT_LOCKED,e.lastRejection());
    }

    @Test public void fractionalFourOrHundredMillisecondTimeIsNotInventedIntoFullTow(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertFalse(gal(e,1,"B",GAL_LOCK,3_000_000,10,40));
        assertFalse(gal(e,2,"C",GAL_LOCK|GAL_SECONDARY,30_000_000,10,40));
        assertFalse(gal(e,3,"C",1|GAL_LOCK,TX,10,40));
        assertEquals(3,e.rejectedCount(GnssEpochBuilder.Rejection.GALILEO_PARTIAL_TOW));
        assertEquals(0,e.count());
        assertTrue(e.diagnosticSummary().contains("GALILEO_PARTIAL_TOW=3"));
    }

    @Test public void actualPhoneFullTowStateAcceptedButItsPartialStateRejected(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gal(e,7,"C",23567,TX,10,35));
        assertFalse(gal(e,8,"C",1025,TX,10,35));
        assertEquals(GnssEpochBuilder.Rejection.GALILEO_PARTIAL_TOW,e.lastRejection());
        assertEquals(1,e.galileoCount());
    }

    @Test public void fullTowNearWeekStartIsValidEvenWhenNumericallyBelowHundredMilliseconds(){
        GnssEpochBuilder e=epoch(100_000_000L,0);
        assertTrue(gal(e,1,"C",GAL_LOCK|GAL_SECONDARY|TOW_KNOWN,30_000_000,10,40));
        assertEquals(.07*C,e.mixedMeasurements()[2],1e-6);
    }

    @Test public void unidentifiedOrOtherBandCodesAreRejectedExactlyOnce(){
        GnssEpochBuilder e=epoch(TOW,0);
        String[] codes={null,"UNKNOWN","","A","I","Q","Z","b"};
        for(String code:codes)assertFalse(gal(e,1,code,FULL_TOW,TX,10,35));
        assertEquals(codes.length,e.inputCount());
        assertEquals(codes.length,e.rejectedCount(GnssEpochBuilder.Rejection.UNSUPPORTED_SIGNAL_CODE));
        assertEquals(0,e.acceptedCount());
    }

    @Test public void satelliteRangesAreCheckedPerConstellation(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gal(e,36,"B",FULL_TOW,TX,10,35));
        assertFalse(gal(e,0,"B",FULL_TOW,TX,10,35));
        assertFalse(gal(e,37,"B",FULL_TOW,TX,10,35));
        assertFalse(gps(e,33,TX,10,35));
        assertEquals(3,e.rejectedCount(GnssEpochBuilder.Rejection.INVALID_SVID));
    }

    @Test public void galileoFrequencyMustBeE1AndFinite(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertFalse(e.addGalileoE1(1,FULL_TOW,"C",TX,10,0,1176450000,35,0,.1,0,0));
        assertEquals(GnssEpochBuilder.Rejection.UNSUPPORTED_FREQUENCY,e.lastRejection());
        assertFalse(e.addGalileoE1(1,FULL_TOW,"C",TX,10,0,Double.NaN,35,0,.1,0,0));
        assertEquals(GnssEpochBuilder.Rejection.INVALID_CARRIER_FREQUENCY,e.lastRejection());
        assertTrue(e.addGalileoE1(1,FULL_TOW,"C",TX,10,0,1575420032,35,0,.1,0,0));
    }

    @Test public void ambiguousAndOutOfWeekGalileoTimesCannotReachNative(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertFalse(gal(e,1,"C",FULL_TOW|16,TX,10,35));
        assertEquals(GnssEpochBuilder.Rejection.MSEC_AMBIGUITY,e.lastRejection());
        assertFalse(gal(e,1,"C",FULL_TOW,-1,10,35));
        assertFalse(gal(e,1,"C",FULL_TOW,GnssEpochBuilder.WEEK_NANOS,10,35));
        assertEquals(2,e.rejectedCount(GnssEpochBuilder.Rejection.TRANSMIT_TIME_OUT_OF_RANGE));
        assertEquals(0,e.count());
    }

    @Test public void galileoWeekWrapSharesGpsReceiverEpochWithoutLeapOr1024WeekShift(){
        GnssEpochBuilder e=epoch(20_000_000L,0);
        long previousWeekTx=GnssEpochBuilder.WEEK_NANOS-50_000_000L;
        assertTrue(gps(e,1,previousWeekTx,10,35));
        assertTrue(gal(e,1,"C",GAL_LOCK|TOW_KNOWN,previousWeekTx,10,35));
        assertEquals(2445,e.gpsWeek);assertEquals(.02,e.towSeconds,1e-12);
        assertEquals(.07*C,e.mixedMeasurements()[2],1e-6);
        assertEquals(e.mixedMeasurements()[2],e.mixedMeasurements()[10],0);
    }

    @Test public void fractionalBiasAtWeekBoundaryPreservedForBothSystems(){
        GnssEpochBuilder e=epoch(0,.5);
        long previousWeekTx=GnssEpochBuilder.WEEK_NANOS-70_000_000L;
        assertTrue(gps(e,1,previousWeekTx,10,35));
        assertTrue(gal(e,1,"X",FULL_TOW,previousWeekTx,10,35));
        assertEquals(2444,e.gpsWeek);
        assertEquals(604800-.5e-9,e.towSeconds,1e-10);
        assertEquals((70_000_000-.5)*1e-9*C,e.mixedMeasurements()[10],1e-6);
        assertEquals(e.mixedMeasurements()[2],e.mixedMeasurements()[10],0);
    }

    @Test public void fractionalBiasAndPositiveMeasurementOffsetKeepCorrectSigns(){
        long receiverTow=599999123456789L;
        GnssEpochBuilder e=epoch(receiverTow,.35);
        assertTrue(e.addGalileoE1(1,FULL_TOW,"B",receiverTow-75_000_000,10,.1,F,35,-123.4,.1,99,1));
        assertEquals((75_000_000-.25)*1e-9*C,e.mixedMeasurements()[2],1e-6);
    }

    @Test public void reportedUncertaintiesAreConvertedInTheirOwnUnitsWithoutPositionAccuracyClaim(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gps(e,1,TX,10,35));assertTrue(gal(e,1,"C",FULL_TOW,TX,20,35));
        double[] rows=e.mixedMeasurements();
        assertEquals(10e-9*C,rows[6],1e-12);assertEquals(20e-9*C,rows[14],1e-12);
        assertEquals(.1/(C/F),rows[7],1e-12);assertEquals(rows[7],rows[15],0);
        assertEquals(123.4/(C/F),rows[3],1e-9);
        assertEquals(123.4/(C/F),rows[11],1e-9);
        assertTrue(Double.isNaN(e.measurements()[4]));
    }

    @Test public void reportedZeroUncertaintyIsCarriedExactlyAndInvalidUncertaintyRejected(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gps(e,1,TX,0,35));assertTrue(gal(e,1,"C",FULL_TOW,TX,0,35));
        assertEquals(0,e.mixedMeasurements()[6],0);assertEquals(0,e.mixedMeasurements()[14],0);
        assertFalse(gal(e,2,"C",FULL_TOW,TX,-1,35));
        assertFalse(gal(e,2,"C",FULL_TOW,TX,101,35));
        assertEquals(2,e.rejectedCount(GnssEpochBuilder.Rejection.TRANSMIT_TIME_UNCERTAINTY));
    }

    @Test public void missingOrInvalidDopplerRetainsCodeButDoesNotInventVelocityUncertainty(){
        GnssEpochBuilder e=epoch(TOW,0);
        double[][] values={{Double.NaN,.1},{0,Double.NaN},{10,-1},{10,10.1},{Double.MAX_VALUE,.1}};
        for(int i=0;i<values.length;i++){
            assertTrue(e.addGalileoE1(i+1,FULL_TOW,"C",TX,10,0,F,35,values[i][0],values[i][1],42,1));
            assertEquals(0,e.mixedMeasurements()[i*8+3],0);
            assertTrue(Double.isNaN(e.mixedMeasurements()[i*8+7]));
        }
        assertEquals(values.length,e.galileoCount());
    }

    @Test public void gpsMissingDopplerPreservesLegacyRowAndExplicitMixedMissingSigma(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(e.addGpsL1(7,FULL_TOW,TX,10,0,F,35,Double.NaN,Double.NaN,100,1));
        double[] legacy=e.measurements(),mixed=e.mixedMeasurements();
        assertEquals(5,legacy.length);assertEquals(8,mixed.length);
        assertEquals(0,legacy[2],0);assertTrue(Double.isNaN(legacy[4]));
        assertEquals(0,mixed[3],0);assertTrue(Double.isNaN(mixed[7]));
        assertEquals(legacy[1],mixed[2],0);assertEquals(10e-9*C,mixed[6],1e-12);
        assertEquals(1,e.gpsCount());assertEquals(0,e.galileoCount());
    }

    @Test public void duplicateChoiceUsesReportedTimeUncertaintyBeforeCn0ThenRetainsOneSignal(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gal(e,12,"B",FULL_TOW,TX,20,50));
        assertTrue(gal(e,12,"C",FULL_TOW,TX-1_000_000,10,30));
        assertTrue(gal(e,12,"X",FULL_TOW,TX-2_000_000,10,40));
        assertTrue(gal(e,12,"B",FULL_TOW,TX-3_000_000,20,60));
        assertTrue(gal(e,12,"C",FULL_TOW,TX-4_000_000,10,39));
        assertEquals(1,e.count());assertEquals(5,e.acceptedCount());
        assertEquals(4,e.duplicateCount());assertEquals(2,e.replacedDuplicateCount());
        assertEquals(.072*C,e.mixedMeasurements()[2],1e-6);
        assertEquals(3,e.mixedMeasurements()[5],0);
        assertTrue(gps(e,12,TX,5,25));
        assertEquals(2,e.count());assertEquals(4,e.duplicateCount());
    }

    @Test public void minimumObservationGateCountsSystemsNotDuplicateChannels(){
        GnssEpochBuilder gpsOnly=epoch(TOW,0),galOnly=epoch(TOW,0);
        assertEquals(5,gpsOnly.minimumObservationCount());
        for(int i=1;i<=5;i++){
            assertTrue(gps(gpsOnly,i,TX,10,35));assertTrue(gal(galOnly,i,"B",FULL_TOW,TX,10,35));
        }
        assertEquals(5,gpsOnly.minimumObservationCount());assertEquals(5,galOnly.minimumObservationCount());
        assertTrue(gal(galOnly,1,"C",FULL_TOW,TX,10,40));
        assertEquals(5,galOnly.count());assertEquals(5,galOnly.minimumObservationCount());
        assertTrue(gal(gpsOnly,1,"C",FULL_TOW,TX,10,35));
        assertEquals(6,gpsOnly.count());assertEquals(6,gpsOnly.minimumObservationCount());
        assertTrue(gpsOnly.diagnosticSummary().contains("gps_unique=5;galileo_unique=1;minimum_observations=6"));
    }

    @Test public void returnedMixedArraysCannotMutateStoredObservations(){
        GnssEpochBuilder e=epoch(TOW,0);
        assertTrue(gps(e,3,TX,10,35));assertTrue(gal(e,3,"C",FULL_TOW,TX,10,35));
        double[] first=e.mixedMeasurements();first[0]=99;first[10]=0;
        assertEquals(1,e.mixedMeasurements()[0],0);assertEquals(.07*C,e.mixedMeasurements()[10],1e-6);
        assertEquals(.07*C,e.measurements()[1],1e-6);
    }
}
