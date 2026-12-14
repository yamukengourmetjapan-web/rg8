package com.rg8.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public final class GnssQualityTest {
    @Test public void verticalUncertaintyCanLimitAnOtherwiseGoodHorizontalFix() {
        assertEquals(2, GnssQuality.percent(true, .1, 10));
        assertEquals(2, GnssQuality.percent(true, 10, .1));
    }
    @Test public void missingOrInvalidUncertaintyIsUnknownRatherThanPerfect() {
        for(double bad:new double[]{Double.NaN,Double.POSITIVE_INFINITY,Double.NEGATIVE_INFINITY,0,-1}) {
            assertEquals(-1,GnssQuality.percent(true,.1,bad));
            assertEquals(-1,GnssQuality.percent(true,bad,.1));
        }
    }
    @Test public void staleMissingOrOtherwiseUnusableXyzDoesNotRetainScore() {
        assertEquals(-1,GnssQuality.percent(false,.05,.05));
        assertEquals("—",GnssQuality.badge(false,.05,.05));
    }
    @Test public void thresholdRoundingDoesNotPromoteNearMissToTarget() {
        assertEquals(100,GnssQuality.percent(true,.2f,.2f));
        assertEquals(99,GnssQuality.percent(true,.2001,.2));
        assertEquals(100,GnssQuality.percent(true,.01,.02));
    }
    @Test public void metresAreComparedWithTargetNotSubtractedFromOneHundred() {
        assertEquals("2%",GnssQuality.badge(true,9.9,5));
        assertEquals("1%",GnssQuality.badge(true,9.9,20));
        assertEquals("0%",GnssQuality.badge(true,10,100));
    }
    @Test public void worseEstimatesNeverImproveScoreAndAlwaysRemainBounded() {
        int previous=100;
        for(double error=.01;error<100;error+=.031){
            int score=GnssQuality.percent(true,.01,error);
            assertTrue(score>=0&&score<=100&&score<=previous);previous=score;
        }
    }
    @Test public void descriptionDisclosesThatPercentIsNotMeasuredAccuracy() {
        String detail=GnssQuality.explanation(true,.1,.2);
        assertTrue(detail.contains("0,20 m"));
        assertTrue(detail.contains("bukan peluang"));
        assertTrue(detail.contains("belum membuktikan"));
        assertTrue(detail.contains("RTK survei"));
    }
}
