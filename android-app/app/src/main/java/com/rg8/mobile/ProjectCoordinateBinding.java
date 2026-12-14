package com.rg8.mobile;

/** Pure validation of fingerprints in role order: pit, disposal, topo, ortho. */
public final class ProjectCoordinateBinding {
    private ProjectCoordinateBinding() { }

    public static boolean matches(String[] active, String[] confirmed) {
        if(active==null||confirmed==null||active.length!=4||confirmed.length!=4)return false;
        for(int i=0;i<4;i++)if(active[i]==null||confirmed[i]==null)return false;
        if(active[0].isEmpty()&&active[1].isEmpty())return false;
        if(active[2].isEmpty()||active[3].isEmpty())return false;
        for(int i=0;i<4;i++)if(!active[i].equals(confirmed[i]))return false;
        return true;
    }

    public static GeometryEngine.Mode designMode(String role,String storedContext) {
        if("design".equals(role)&&"CUT".equals(storedContext))return GeometryEngine.Mode.CUT;
        if("disposal".equals(role)&&"FILL".equals(storedContext))return GeometryEngine.Mode.FILL;
        return GeometryEngine.Mode.UNSET;
    }
}
