#ifdef NDEBUG
#undef NDEBUG
#endif
#include <assert.h>
#include "../rg8_gnss.h"
#include "real_fixture.h"
#include "navigation_fixture.h"

static void test_navigation(void) {
    rg8_gnss *c=rg8_gnss_create(); assert(c);
    assert(!rg8_gnss_navigation(c,0,1,real_android_frames[0],40));
    assert(!rg8_gnss_navigation(c,18,1,real_android_frames[0],39));
    assert(!rg8_gnss_navigation(c,18,2,real_android_frames[0],40));
    assert(rg8_gnss_navigation(c,18,3,real_android_frames[2],40));
    assert(rg8_gnss_navigation(c,18,1,real_android_frames[0],40));
    assert(rg8_gnss_ephemeris_count(c)==0);
    unsigned char changed[40]; memcpy(changed,real_android_frames[1],40);
    changed[8]^=0x20; /* different IODE in subframe 2 */
    assert(rg8_gnss_navigation(c,18,2,changed,40));
    assert(rg8_gnss_ephemeris_count(c)==0);
    assert(rg8_gnss_navigation(c,18,2,real_android_frames[1],40));
    assert(rg8_gnss_ephemeris_count(c)==1);
    eph_t *e=c->ephemerides+17;
    assert(e->week%1024==real_nav_week_mod1024);
    assert(e->iode==real_nav_iode);
    assert(fabs(e->A-real_nav_A)<0.00001);
    assert(fabs(e->e-real_nav_e)<1e-15);
    assert(e->toes==real_nav_toes);
    rg8_gnss_destroy(c);
    puts("PASS navigation: real LNAV words, out-of-order frames, issue-of-data mismatch, length and ID guards");
}

static void test_real_spp(void) {
    rg8_gnss *c=rg8_gnss_create(); assert(c);
    double output[6],cold[6],truth[3],bad_seed[3]={0,0,0};
    assert(!rg8_gnss_solve(c,1316,518400,real_rows,8,NULL,output));
    load_real_fixture(c);
    ecef2pos(real_ecef,truth); truth[0]*=R2D; truth[1]*=R2D;
    printf("Real RINEX approximate reference lat=%.9f lon=%.9f h=%.4f\n",truth[0],truth[1],truth[2]);
    double rad[3]={truth[0]*D2R,truth[1]*D2R,truth[2]},zenith[2]={0,PI/2};
    double zenith_delay=tropmodel(gpst2time(1316,518400),rad,zenith,0.7);
    assert(zenith_delay>2.0 && zenith_delay<3.0);
    assert(rg8_gnss_solve(c,1316,518400,real_rows,8,truth,output));
    assert(rg8_gnss_solve(c,1316,518400,real_rows,8,NULL,cold));
    assert(fabs(output[0]-cold[0])<1e-7 && fabs(output[1]-cold[1])<1e-7);
    assert(fabs(output[2]-cold[2])<0.01);
    double result_pos[3]={output[0]*D2R,output[1]*D2R,output[2]},result_ecef[3],delta[3];
    pos2ecef(result_pos,result_ecef);
    for(int i=0;i<3;i++)delta[i]=result_ecef[i]-real_ecef[i];
    double distance=norm(delta,3);
    assert(distance<30.0); /* archival approximate coordinate, not a cm truth claim */
    assert(output[3]>0 && output[4]>0 && output[5]>=5);
    printf("PASS real SPP: lat=%.9f lon=%.9f h=%.4f, error-to-header=%.3fm, Hsigma=%.3f Usigma=%.3f ns=%.0f\n",
           output[0],output[1],output[2],distance,output[3],output[4],output[5]);
    for(int i=0;i<32;i++)if(c->ephemerides[i].sat) {
        eph_t *e=c->ephemerides+i;
        e->week+=1024; e->toe=timeadd(e->toe,1024.0*604800.0);
        e->toc=timeadd(e->toc,1024.0*604800.0); e->ttr=timeadd(e->ttr,1024.0*604800.0);
    }
    assert(rg8_gnss_solve(c,1316,518400,real_rows,8,truth,cold));
    assert(fabs(output[2]-cold[2])<0.01);
    assert(!rg8_gnss_solve(c,1316,540000,real_rows,8,truth,output));
    assert(!rg8_gnss_solve(c,1316,518400,real_rows,4,truth,output));
    double duplicate[40];
    for(int i=0;i<8;i++)memcpy(duplicate+i*5,real_rows,5*sizeof(double));
    assert(!rg8_gnss_solve(c,1316,518400,duplicate,8,truth,output));
    double contaminated[40]; memcpy(contaminated,real_rows,sizeof(contaminated));
    contaminated[2*5+1]+=1000.0; /* GPS8 has usable elevation; force large residual */
    assert(rg8_gnss_solve(c,1316,518400,contaminated,8,truth,output));
    double clean_subset[35],subset_result[6];
    for(int i=0,k=0;i<8;i++)if(i!=2)memcpy(clean_subset+5*k++,real_rows+5*i,5*sizeof(double));
    assert(rg8_gnss_solve(c,1316,518400,clean_subset,7,truth,subset_result));
    assert(output[5]==6 && fabs(output[2]-subset_result[2])<0.001);
    assert(fabs(output[0]-subset_result[0])<1e-8 && fabs(output[1]-subset_result[1])<1e-8);
    puts("PASS RAIM: rejects 1000m GPS8 outlier; equals independently clean subset solution");
    for(int i=0;i<32;i++)c->ephemerides[i].svh=1;
    assert(!rg8_gnss_solve(c,1316,518400,real_rows,8,bad_seed,output));
    puts("PASS solve guards: week-era recovery, missing/stale/unhealthy ephemeris, insufficient/duplicate satellites, bad residual rejection");
    rg8_gnss_destroy(c);
}

static void test_geoid(void) {
    assert(fabs(rg8_gnss_geoid(0,0)-17.16200065612793)<1e-6);
    assert(fabs(rg8_gnss_geoid(45,90)+59.301998138427734)<1e-6);
    assert(fabs(rg8_gnss_geoid(-1.15,116.58)-53.56312517547607)<1e-5);
    assert(isnan(rg8_gnss_geoid(91,0)) && isnan(rg8_gnss_geoid(0,181)) && isnan(rg8_gnss_geoid(NAN,0)));
    assert(fabs(rg8_gnss_geoid(5,-180)-rg8_gnss_geoid(5,180))<1e-6);
    puts("PASS geoid: three golden embedded-grid values, invalid coordinates, longitude boundary");
}
int main(void) {
    traceopen("work/gnss-rtklib-20261114/native/native-trace.log"); tracelevel(5);
    test_navigation(); test_real_spp(); test_geoid();
    puts("All native GNSS integration regressions passed. No smartphone field accuracy claim.");
    return 0;
}
