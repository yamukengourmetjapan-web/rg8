package com.rg8.mobile;

/** A readable 1/2/5 distance whose displayed line fits the available width. */
public final class MapScale {
    private MapScale(){}
    public static double chooseMeters(double maximumMeters){
        if(!Double.isFinite(maximumMeters)||maximumMeters<=0)return Double.NaN;
        double power=Math.pow(10,Math.floor(Math.log10(maximumMeters)));
        double fraction=maximumMeters/power;
        return (fraction>=5?5:fraction>=2?2:1)*power;
    }
}
