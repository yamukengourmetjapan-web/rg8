package com.rg8.mobile;

/** Resolves a work surface only from the exact supplied triangle coverage. */
public final class WorkSurfaceResolver {
    public enum State { AVAILABLE, OVERLAP, OUTSIDE_DESIGN, TOPO_UNAVAILABLE, SURFACE_CONFLICT, NO_MODELS }

    public static final class Result {
        public final State state;
        public final String selectedRole;
        public final GeometryEngine.Sample design, topo;
        public final String message;

        private Result(State state, String role, GeometryEngine.Sample design, GeometryEngine.Sample topo, String message) {
            this.state=state;this.selectedRole=role;this.design=design;this.topo=topo;this.message=message;
        }
        public boolean available() { return state==State.AVAILABLE; }
    }

    private WorkSurfaceResolver() { }

    public static Result resolve(GeometryEngine pit, GeometryEngine disposal, double x, double y) {
        if(pit==null&&disposal==null)
            return denied(State.NO_MODELS,null,null,null,"Model Desain Pit atau Disposal belum tersedia.");
        GeometryEngine.Sample pitSample=pit==null?null:pit.sampleDesign(x,y);
        GeometryEngine.Sample disposalSample=disposal==null?null:disposal.sampleDesign(x,y);
        // Loaded catalogues share the very same topo/index. One sample is sufficient.
        GeometryEngine.Sample topo=(pit!=null?pit:disposal).sampleTopo(x,y);
        if(conflicting(pitSample)||conflicting(disposalSample)||conflicting(topo))
            return denied(State.SURFACE_CONFLICT,null,null,topo,
                    "Terdapat konflik elevasi pada Desain Pit, Disposal, atau Topografi.");
        boolean inPit=available(pitSample),inDisposal=available(disposalSample);
        if(inPit&&inDisposal)
            return denied(State.OVERLAP,null,null,topo,
                    "Cakupan Desain Pit dan Disposal bertumpuk pada posisi ini. Periksa batas model proyek.");
        if(!inPit&&!inDisposal)
            return denied(State.OUTSIDE_DESIGN,null,null,topo,
                    pit!=null&&disposal!=null?"Posisi GPS berada di luar cakupan Desain Pit dan Disposal."
                            :pit!=null?"Posisi GPS berada di luar cakupan Triangle Desain Pit."
                            :"Posisi GPS berada di luar cakupan Triangle Desain Disposal.");
        String role=inPit?"design":"disposal";
        GeometryEngine.Sample selected=inPit?pitSample:disposalSample;
        if(!available(topo))
            return denied(State.TOPO_UNAVAILABLE,role,selected,topo,"Posisi GPS berada di luar cakupan Triangle Topo.");
        return new Result(State.AVAILABLE,role,selected,topo,"");
    }

    private static boolean available(GeometryEngine.Sample sample) {
        return sample!=null&&sample.state==GeometryEngine.State.AVAILABLE&&Double.isFinite(sample.elevationMeters);
    }
    private static boolean conflicting(GeometryEngine.Sample sample) {
        return sample!=null&&sample.state==GeometryEngine.State.SURFACE_CONFLICT;
    }
    private static Result denied(State state,String role,GeometryEngine.Sample design,GeometryEngine.Sample topo,String message) {
        return new Result(state,role,design,topo,message);
    }
}
