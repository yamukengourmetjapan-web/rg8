package com.rg8.mobile;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ProjectCoordinateBindingTest {
    @Test public void legacyPitCoordinateAgreementStaysValidWithoutInventingItsWorkType(){
        String[] legacy={"pit-hash","","topo-hash","ortho-hash"};
        assertTrue(ProjectCoordinateBinding.matches(legacy,legacy.clone()));
        assertEquals(GeometryEngine.Mode.UNSET,ProjectCoordinateBinding.designMode("design",null));
        assertEquals(GeometryEngine.Mode.UNSET,ProjectCoordinateBinding.designMode("design","UNSET"));
    }

    @Test public void addingRemovingOrReplacingDisposalInvalidatesOldConfirmation(){
        String[] before={"pit-hash","","topo-hash","ortho-hash"};
        String[] added={"pit-hash","fill-hash","topo-hash","ortho-hash"};
        assertFalse(ProjectCoordinateBinding.matches(added,before));
        assertFalse(ProjectCoordinateBinding.matches(before,added));
        String[] changed=added.clone();changed[1]="replacement-fill";
        assertFalse(ProjectCoordinateBinding.matches(changed,added));
        assertTrue(ProjectCoordinateBinding.matches(added,added.clone()));
    }

    @Test public void eachFingerprintIsBoundToItsRole(){
        String[] current={"pit","disposal","topo","ortho"};
        for(int i=0;i<4;i++){
            String[] replaced=current.clone();replaced[i]="new";
            assertFalse(ProjectCoordinateBinding.matches(replaced,current));
        }
        assertFalse(ProjectCoordinateBinding.matches(new String[]{"disposal","pit","topo","ortho"},current));
    }

    @Test public void disposalOnlyBindingRequiresSharedTopoAndOrtho(){
        String[] disposal={"","fill","topo","ortho"};
        assertTrue(ProjectCoordinateBinding.matches(disposal,disposal.clone()));
        for(int i:new int[]{1,2,3}){
            String[] incomplete=disposal.clone();incomplete[i]="";
            assertFalse(ProjectCoordinateBinding.matches(incomplete,incomplete.clone()));
        }
    }

    @Test public void explicitImportRoleControlsContextAndInvalidPairsStayUnknown(){
        assertEquals(GeometryEngine.Mode.CUT,ProjectCoordinateBinding.designMode("design","CUT"));
        assertEquals(GeometryEngine.Mode.FILL,ProjectCoordinateBinding.designMode("disposal","FILL"));
        assertEquals(GeometryEngine.Mode.UNSET,ProjectCoordinateBinding.designMode("design","FILL"));
        assertEquals(GeometryEngine.Mode.UNSET,ProjectCoordinateBinding.designMode("disposal","CUT"));
        assertEquals(GeometryEngine.Mode.UNSET,ProjectCoordinateBinding.designMode("topo","CUT"));
    }

    @Test public void malformedFingerprintArraysNeverValidate(){
        assertFalse(ProjectCoordinateBinding.matches(null,null));
        assertFalse(ProjectCoordinateBinding.matches(new String[3],new String[3]));
        assertFalse(ProjectCoordinateBinding.matches(new String[4],new String[4]));
    }
}
