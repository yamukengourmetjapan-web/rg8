#include "rg8_gnss.h"
#include <ctype.h>
#include <errno.h>
#include <limits.h>

static void status(rg8_gnss *c, int code, const char *message) {
    if (!c) return;
    c->diagnostics.status=code;
    snprintf(c->diagnostics.message,sizeof(c->diagnostics.message),"%s",message?message:"");
}
static void increment(int *value) { if (*value < INT_MAX) ++*value; }
rg8_gnss *rg8_gnss_create(void) {
    rg8_gnss *c=calloc(1,sizeof(*c));
    if (!c) return NULL;
    c->nav.eph=c->selected_ephemerides;
    c->nav.n=c->nav.nmax=MAXSAT;
    status(c,RG8_IDLE,"No observation epoch processed");
    return c;
}
void rg8_gnss_destroy(rg8_gnss *c) {
    if(c) free(c->imported_ephemerides);
    free(c);
}
const rg8_diagnostics *rg8_gnss_diagnostics(const rg8_gnss *c) {
    return c?&c->diagnostics:NULL;
}
static int galileo_inav(const eph_t *e) {
    return (e->code&0x200) && (e->code&5) && !(e->code&(0x100|2));
}
static int structural_ephemeris(const eph_t *e) {
    int prn=0,sys=satsys(e->sat,&prn);
    if ((sys!=SYS_GPS && sys!=SYS_GAL) || prn<1 || prn>(sys==SYS_GPS?32:36) ||
        e->week<0 || e->week>10000 || e->iode<0 ||
        !isfinite(e->A) || e->A<=2e7 || e->A>=(sys==SYS_GPS?3e7:3.1e7) ||
        !isfinite(e->e) || e->e<0 || e->e>=(sys==SYS_GPS?0.1:0.3) ||
        !isfinite(e->toes) || e->toes<0 || e->toes>=604800 ||
        !e->toe.time || !e->toc.time) return 0;
    if(sys==SYS_GPS && (e->iode>255 || e->iodc<0 || e->iodc>1023 ||
        e->iode!=(e->iodc&0xff)))return 0;
    if(sys==SYS_GAL && (e->iode>1023 || e->code<0 || (e->code&~0x307) ||
        (!galileo_inav(e) && e->code!=0x102) || e->svh<0 || e->svh>511))return 0;
    const double v[]={e->i0,e->OMG0,e->omg,e->M0,e->deln,e->OMGd,e->idot,
        e->crc,e->crs,e->cuc,e->cus,e->cic,e->cis,e->f0,e->f1,e->f2,e->tgd[0],e->tgd[1],
        e->toe.sec,e->toc.sec,e->ttr.sec};
    for(size_t i=0;i<sizeof(v)/sizeof(v[0]);i++)if(!isfinite(v[i]))return 0;
    return 1;
}
static int healthy_ephemeris(const eph_t *e) {
    if(!structural_ephemeris(e))return 0;
    if(satsys(e->sat,NULL)==SYS_GAL) {
        /* E1-B + E5b validity/health match the selected I/NAV clock/BGD pair.
         * E5a-only flags do not veto an E1/E5b solution. SISA 126..255 is unusable. */
        return galileo_inav(e) && !(e->svh&0x1c7) && e->sva>=0 && e->sva<126;
    }
    return e->svh==0 && e->sva>=0 && e->sva<15;
}
int rg8_gnss_navigation(rg8_gnss *c,int svid,int subframe,const uint8_t *words,size_t length) {
    if(!c) return 0;
    if(!words || length!=40 || svid<1 || svid>32 || subframe<1 || subframe>5) {
        increment(&c->diagnostics.nav_frames_rejected);return 0;
    }
    uint8_t unpacked[30];
    /* Caller requires Android PARITY_PASSED/REBUILT. Ten big-endian 30-bit
     * slots contain 24 data bits + 6 parity bits; MSB two bits are padding. */
    for(int i=0;i<10;i++) {
        const uint8_t *w=words+4*i;
        uint32_t value=((uint32_t)w[0]<<24)|((uint32_t)w[1]<<16)|((uint32_t)w[2]<<8)|w[3];
        value=(value>>6)&0xffffffu;
        unpacked[3*i]=(uint8_t)(value>>16);unpacked[3*i+1]=(uint8_t)(value>>8);unpacked[3*i+2]=(uint8_t)value;
    }
    if(unpacked[0]!=0x8b || getbitu(unpacked,43,3)!=(uint32_t)subframe || getbitu(unpacked,24,17)>=100800u) {
        increment(&c->diagnostics.nav_frames_rejected);return 0;
    }
    increment(&c->diagnostics.nav_frames_accepted);
    uint8_t *frames=c->frames[svid-1];
    memcpy(frames+(subframe-1)*30,unpacked,30);
    c->frame_masks[svid-1]|=1u<<(subframe-1);
    if(subframe<=3 && (c->frame_masks[svid-1]&7u)==7u) {
        eph_t e={0};
        if(decode_frame(frames,SYS_GPS,&e,NULL,NULL,NULL)) {
            e.sat=satno(SYS_GPS,svid);
            if(structural_ephemeris(&e)) {
                c->ephemerides[svid-1]=e; /* Retain new unhealthy data as well. */
                increment(&c->diagnostics.nav_ephemerides_decoded);
            }
        }
    }
    if(subframe==4) {
        double ion[8];
        if(decode_frame(frames,SYS_GPS,NULL,NULL,ion,NULL)) {
            int finite=1;for(int i=0;i<8;i++)finite&=isfinite(ion[i]);
            if(finite){memcpy(c->live_ion,ion,sizeof(ion));c->live_ion_valid=1;}
        }
    }
    return 1;
}
int rg8_gnss_ephemeris_count(const rg8_gnss *c) {
    if(!c)return 0;
    unsigned char present[MAXSAT]={0};
    for(int i=0;i<32;i++)if(healthy_ephemeris(c->ephemerides+i))present[c->ephemerides[i].sat-1]=1;
    for(int i=0;i<c->imported_count;i++) {
        const eph_t *e=c->imported_ephemerides+i;
        if(healthy_ephemeris(e))present[e->sat-1]=1;
    }
    int n=0;for(int i=0;i<MAXSAT;i++)n+=present[i];
    return n; /* Structural healthy SV count, NOT epoch coverage. */
}

static int numeric_fields(const char *line,int offset,int fields,int required,double *values) {
    size_t n=strlen(line);
    for(int j=0;j<fields;j++) {
        char field[20]={0};size_t start=(size_t)offset+19u*j;
        size_t length=start<n?n-start:0;if(length>19)length=19;
        if(length)memcpy(field,line+start,length);
        for(int k=0;k<19;k++)if(field[k]=='D'||field[k]=='d')field[k]='E';
        char *p=field;while(isspace((unsigned char)*p))p++;
        if(!*p){if(j<required)return 0;else {values[j]=0;continue;}}
        errno=0;char *end;double value=strtod(p,&end);
        if(end==p || errno==ERANGE || !isfinite(value))return 0;
        while(isspace((unsigned char)*end))end++;
        if(*end)return 0;
        values[j]=value;
    }
    return 1;
}
static int nav_record_epoch(const char *line,int v3,int max_prn) {
    int length=22,skip=v3?1:0;
    if(strlen(line)<(size_t)(length+skip))return 0;
    char prefix[24]={0},trailing;double v[7],ep[6];
    memcpy(prefix,line+skip,(size_t)length);
    if(sscanf(prefix,"%lf %lf %lf %lf %lf %lf %lf %c",v,v+1,v+2,v+3,v+4,v+5,v+6,&trailing)!=7)return 0;
    for(int i=0;i<7;i++)if(!isfinite(v[i]))return 0;
    if(v[0]!=floor(v[0]) || v[0]<1 || v[0]>max_prn)return 0;
    for(int i=0;i<6;i++)ep[i]=v[i+1];
    if(!v3 && ep[0]<100)ep[0]+=ep[0]<80?2000:1900;
    for(int i=0;i<5;i++)if(ep[i]!=floor(ep[i]))return 0;
    if(ep[0]<1980 || ep[0]>2099 || ep[1]<1 || ep[1]>12 || ep[2]<1 || ep[2]>31 ||
       ep[3]<0 || ep[3]>=24 || ep[4]<0 || ep[4]>=60 || ep[5]<0 || ep[5]>=60)return 0;
    double roundtrip[6];time2epoch(epoch2time(ep),roundtrip);
    for(int i=0;i<6;i++)if(fabs(roundtrip[i]-ep[i])>1e-6)return 0;
    return 1;
}
static int gps_integer_fields(const double data[31]) {
    const int index[]={3,20,21,22,24,26},maximum[]={255,3,10000,1,63,1023};
    /* RINEX 3.05 A6 and BKG/BNC use explicit sentinels for unknown TTR.
     * The decoder represents these as an empty gtime_t, never a guessed date. */
    int unknown_ttr=data[27]==999999999.999 || data[27]==999900000.0;
    for(int i=0;i<31;i++)if(fabs(data[i])>1e12)return 0;
    for(int i=0;i<6;i++)if(data[index[i]]!=floor(data[index[i]]) || data[index[i]]<0 ||
        data[index[i]]>maximum[i])return 0;
    /* Do not feed pathological values into the upstream integer casts/model. */
    return data[23]>=0 && data[23]<=1e6 && data[11]>=0 && data[11]<604800 &&
        /* RINEX can express transmission in the previous/next GPS week. */
        (unknown_ttr || (data[27]>=-604800 && data[27]<=1209600)) && data[28]>=0 && data[28]<=168;
}
static int galileo_integer_fields(const double data[31]) {
    const int index[]={3,20,21,24},maximum[]={1023,0x307,10000,511};
    int unknown_ttr=data[27]==999999999.999 || data[27]==999900000.0;
    for(int i=0;i<31;i++)if(fabs(data[i])>1e12)return 0;
    for(int i=0;i<4;i++)if(data[index[i]]!=floor(data[index[i]]) || data[index[i]]<0 ||
        data[index[i]]>maximum[i])return 0;
    int code=(int)data[20];
    if((code&~0x307) || !(((code&0x200)&&(code&5)&&!(code&(0x100|2))) || code==0x102))return 0;
    return data[23]>=-1 && data[23]<=6 && data[11]>=0 && data[11]<604800 &&
        (unknown_ttr || (data[27]>=-604800 && data[27]<=1209600));
}
/* Strict framing prevents a truncated file from replacing a usable cache. */
static int preflight_nav(FILE *fp) {
    char line[512];int header=0,lines=0;double version=0;
    rewind(fp);
    if(!fgets(line,sizeof(line),fp) || strlen(line)<79 ||
       strncmp(line+60,"RINEX VERSION / TYPE",19) || line[20]!='N')return 0;
    version=str2num(line,0,9);
    if(version<2.0 || version>=4.0)return 0;
    do {
        if(++lines>1024 || strlen(line)>=sizeof(line)-1)return 0;
        if(strlen(line)>=73 && !strncmp(line+60,"END OF HEADER",13)){header=1;break;}
    }while(fgets(line,sizeof(line),fp));
    if(!header)return 0;
    int records=0,supported_records=0;
    while(fgets(line,sizeof(line),fp)) {
        size_t n=strcspn(line,"\r\n");
        if(n==0)continue;
        if(n>=sizeof(line)-2)return 0;
        int v3=version>=3.0;char sys=v3?line[0]:'G';
        int gps=sys=='G',gal=v3&&sys=='E',supported=gps||gal;
        if(v3 && !strchr("GREJSCI",sys))return 0;
        int rows=(sys=='R')?(version>=3.05?5:4):(sys=='S'?4:8);
        double data[31]={0};
        if(supported && (!nav_record_epoch(line,v3,gal?36:32) || !numeric_fields(line,v3?23:22,3,3,data)))return 0;
        for(int r=1;r<rows;r++) {
            if(!fgets(line,sizeof(line),fp) || strlen(line)>=sizeof(line)-1)return 0;
            if(supported && !numeric_fields(line,v3?4:3,4,r==7?1:(gal&&r==5?3:4),data+3+4*(r-1)))return 0;
        }
        if((gps && !gps_integer_fields(data)) || (gal && !galileo_integer_fields(data)))return 0;
        if(++records>RG8_NAV_MAX_RECORDS*4)return 0;
        if(supported)supported_records++;
    }
    rewind(fp);return supported_records;
}
int rg8_gnss_import_navigation(rg8_gnss *c,const char *path) {
    if(!c || !path || !*path)return -1;
    FILE *fp=fopen(path,"rb");
    if(!fp){status(c,RG8_NAV_IMPORT_FAILED,"Cannot open navigation file");return -1;}
    if(fseek(fp,0,SEEK_END)){fclose(fp);status(c,RG8_NAV_IMPORT_FAILED,"Navigation file is not seekable");return -1;}
    long bytes=ftell(fp);
    if(bytes<=0 || bytes>RG8_NAV_MAX_BYTES){fclose(fp);status(c,RG8_NAV_IMPORT_FAILED,"Navigation file is empty or exceeds 16 MiB");return -2;}
    rewind(fp);int ch,ascii=1;
    while((ch=fgetc(fp))!=EOF)if(ch!=9&&ch!=10&&ch!=13&&(ch<32||ch>126)){ascii=0;break;}
    int expected=ascii?preflight_nav(fp):0;
    if(!expected){fclose(fp);status(c,RG8_NAV_IMPORT_FAILED,"Expected complete uncompressed RINEX 2/3 GPS/Galileo NAV records");return -3;}
    rnxctr_t *r=calloc(1,sizeof(*r));
    if(!r || !init_rnxctr(r)){free(r);fclose(fp);status(c,RG8_NAV_IMPORT_FAILED,"Navigation allocation failed");return -5;}
    int result=-3,count=0,capacity=256,gps_count=0,galileo_count=0;
    eph_t *entries=malloc(sizeof(*entries)*capacity);
    if(!entries){result=-5;goto finish;}
    if(!open_rnxctr(r,fp) || r->type!='N' || r->ver<2 || r->ver>=4)goto finish;
    snprintf(r->opt,sizeof(r->opt),"-SYS=GE");
    for(;;) {
        int decoded=input_rnxctr(r,fp);
        if(decoded==-2)break;
        if(decoded!=2)continue;
        int prn=0;
        int sys=satsys(r->ephsat,&prn);
        if(sys!=SYS_GPS && sys!=SYS_GAL)continue;
        eph_t e=r->nav.eph[r->ephsat-1+MAXSAT*r->ephset];
        if(!structural_ephemeris(&e)){result=-3;goto finish;}
        if(count==RG8_NAV_MAX_RECORDS){result=-6;goto finish;}
        if(count==capacity) {
            int next=capacity*2;eph_t *grown=realloc(entries,sizeof(*entries)*next);
            if(!grown){result=-5;goto finish;}entries=grown;capacity=next;
        }
        entries[count++]=e;
        if(sys==SYS_GPS)gps_count++;else galileo_count++;
    }
    if(ferror(fp)){result=-1;goto finish;}
    if(!count){result=-4;goto finish;}
    if(count!=expected){result=-3;goto finish;}
    free(c->imported_ephemerides);c->imported_ephemerides=entries;entries=NULL;c->imported_count=count;
    c->diagnostics.imported_records=count;c->imported_ion_valid=1;
    c->diagnostics.imported_gps_records=gps_count;c->diagnostics.imported_galileo_records=galileo_count;
    for(int i=0;i<8;i++)if(!isfinite(r->nav.ion_gps[i]))c->imported_ion_valid=0;
    memcpy(c->imported_ion,r->nav.ion_gps,sizeof(c->imported_ion));
    status(c,RG8_NAV_IMPORTED,"GPS/Galileo navigation loaded; epoch coverage has not yet been checked");result=count;
finish:
    free(entries);free_rnxctr(r);free(r);fclose(fp);
    if(result<0)status(c,RG8_NAV_IMPORT_FAILED,result==-4?"No GPS/Galileo ephemeris in navigation file":
        result==-5?"Navigation allocation failed":result==-6?"Too many navigation records":"Invalid or incomplete navigation file");
    return result;
}
/* Only live LNAV has a 10-bit week. Never shift resolved RINEX dates. */
static void reconcile_live_week(eph_t *e,int week) {
    if(!structural_ephemeris(e))return;
    int era=(int)llround((week-e->week)/1024.0);
    if(era) {
        double seconds=era*1024.0*604800;
        e->week+=era*1024;e->toe=timeadd(e->toe,seconds);
        e->toc=timeadd(e->toc,seconds);e->ttr=timeadd(e->ttr,seconds);
    }
}
static int select_ephemeris(rg8_gnss *c,int sys,int svid,int week,gtime_t t,double pseudorange) {
    int sat=satno(sys,svid);const eph_t *best=NULL;int origin=0;double age=HUGE_VAL;
    if(sys==SYS_GPS) {
        eph_t *live=c->ephemerides+svid-1;reconcile_live_week(live,week);
        if(structural_ephemeris(live)){best=live;origin=1;age=fabs(timediff(t,live->toe));}
    }
    int had_supported=0;
    /* Upstream Galileo rejects non-positive age at signal transmission time.
     * Choose a past I/NAV epoch instead of a closer future TOE. */
    gtime_t tx=timeadd(t,-pseudorange/CLIGHT);
    for(int i=0;i<c->imported_count;i++) {
        const eph_t *e=c->imported_ephemerides+i;
        if(e->sat!=sat || (sys==SYS_GAL && !galileo_inav(e)))continue;
        had_supported=1;
        if(sys==SYS_GAL && timediff(e->toe,tx)>=0.0)continue;
        double delta=fabs(timediff(t,e->toe));
        if(delta<age){age=delta;best=e;origin=2;}
    }
    if(!best){if(had_supported)c->diagnostics.stale_ephemerides++;else c->diagnostics.missing_ephemerides++;return 0;}
    double max_age=sys==SYS_GAL?MAXDTOE_GAL:MAXDTOE;
    if(age>max_age || fabs(timediff(t,best->toc))>max_age){c->diagnostics.stale_ephemerides++;return 0;}
    if(!healthy_ephemeris(best)){c->diagnostics.unhealthy_ephemerides++;return 0;}
    c->selected_ephemerides[sat-1]=*best;
    if(sys==SYS_GAL)c->selected_ephemerides[sat-1].svh&=0x1c7;
    c->diagnostics.navigation_source|=origin;return 1;
}
static int required(int gps,int gal) {int systems=(gps>0)+(gal>0);return 4+(systems?systems:1);}
static int solve_rows(rg8_gnss *c,int week,double tow,const double *rows,size_t row_count,const double *guess,double out[6]) {
    if(!c)return 0;
    rg8_diagnostics *d=&c->diagnostics;
    d->input_rows=row_count>INT_MAX?INT_MAX:(int)row_count;
    d->valid_observations=d->matched_ephemerides=d->used_satellites=0;
    d->valid_gps=d->valid_galileo=d->matched_gps=d->matched_galileo=d->used_gps=d->used_galileo=0;
    d->required_observations=5;
    d->missing_ephemerides=d->stale_ephemerides=d->unhealthy_ephemerides=d->navigation_source=0;
    memset(c->selected_ephemerides,0,sizeof(c->selected_ephemerides));
    if(!rows || !out || row_count>128 || week<0 || week>10000 || !isfinite(tow)||tow<0||tow>=604800) {
        status(c,RG8_INVALID_INPUT,"Invalid observation buffer or GPS epoch");return 0;
    }
    int indices[MAXSAT];for(int i=0;i<MAXSAT;i++)indices[i]=-1;
    for(size_t i=0;i<row_count;i++) {
        const double *r=rows+8*i;
        int sys=r[0]==1?SYS_GPS:(r[0]==6?SYS_GAL:SYS_NONE);
        if(!sys || !isfinite(r[1]) || r[1]!=floor(r[1]) || r[1]<1 || r[1]>(sys==SYS_GPS?32:36) ||
           !isfinite(r[2]) || r[2]<1e7 || r[2]>4e7 || !isfinite(r[4]) || r[4]<20 || r[4]>65 ||
           (sys==SYS_GPS?r[5]!=1:(r[5]!=1&&r[5]!=2&&r[5]!=3)) ||
           !isfinite(r[6]) || r[6]<0 || r[6]>100.0*1e-9*CLIGHT)continue;
        int sat=satno(sys,(int)r[1]);if(!sat)continue;
        int old=indices[sat-1];
        if(old<0){d->valid_observations++;if(sys==SYS_GPS)d->valid_gps++;else d->valid_galileo++;indices[sat-1]=(int)i;}
        else if(r[6]<rows[8*old+6] || (r[6]==rows[8*old+6]&&r[4]>rows[8*old+4]))indices[sat-1]=(int)i;
    }
    d->required_observations=required(d->valid_gps,d->valid_galileo);
    /* Match NAV before checking mixed-system minimum: GPS-only fallback can
     * remain usable when all Galileo observations lack valid navigation. */
    if(d->valid_observations<5){status(c,RG8_INSUFFICIENT_OBSERVATIONS,"Fewer than five distinct valid L1/E1 observations");return 0;}
    gtime_t t=gpst2time(week,tow);obsd_t observations[MAXSAT]={0};int count=0;
    for(int sat=1;sat<=MAXSAT;sat++) {
        if(indices[sat-1]<0)continue;
        int prn=0,sys=satsys(sat,&prn);const double *r=rows+8*indices[sat-1];
        if(!select_ephemeris(c,sys,prn,week,t,r[2]))continue;
        obsd_t *o=observations+count++;
        o->time=t;o->sat=(uint8_t)sat;o->rcv=1;
        o->code[0]=r[5]==2?CODE_L1B:(r[5]==3?CODE_L1X:CODE_L1C);
        o->P[0]=r[2];o->SNR[0]=(float)r[4];o->Pstd[0]=(float)r[6];
        if(isfinite(r[3])&&fabs(r[3])<100000&&isfinite(r[7])&&r[7]>=0&&r[7]<=10000) {
            o->D[0]=(float)r[3];o->Dstd[0]=(float)r[7];
        }
        if(sys==SYS_GPS)d->matched_gps++;else d->matched_galileo++;
    }
    d->matched_ephemerides=count;
    d->required_observations=required(d->matched_gps,d->matched_galileo);
    if(count<d->required_observations || count<5) {
        int code=d->missing_ephemerides?RG8_EPHEMERIS_MISSING:d->stale_ephemerides?RG8_EPHEMERIS_STALE:
            d->unhealthy_ephemerides?RG8_EPHEMERIS_UNHEALTHY:RG8_INSUFFICIENT_OBSERVATIONS;
        char reason[192];snprintf(reason,sizeof(reason),"Matched %d/%d (GPS %d Galileo %d), need %d: missing=%d stale=%d unhealthy=%d",count,d->valid_observations,d->matched_gps,d->matched_galileo,d->required_observations,d->missing_ephemerides,d->stale_ephemerides,d->unhealthy_ephemerides);
        status(c,code,reason);return 0;
    }
    if(c->live_ion_valid)memcpy(c->nav.ion_gps,c->live_ion,sizeof(c->live_ion));
    else if(c->imported_ion_valid)memcpy(c->nav.ion_gps,c->imported_ion,sizeof(c->imported_ion));
    prcopt_t opt=prcopt_default;
    opt.mode=PMODE_SINGLE;opt.nf=1;opt.navsys=SYS_GPS|SYS_GAL;opt.sateph=EPHOPT_BRDC;
    opt.ionoopt=IONOOPT_BRDC;opt.tropopt=TROPOPT_SAAS;opt.elmin=15*D2R;opt.posopt[4]=1;
    opt.eratio[0]=1;opt.err[1]=3;opt.err[2]=3;opt.err[5]=45;opt.err[6]=1;opt.err[7]=1;
    sol_t solution={0};
    if(guess&&isfinite(guess[0])&&isfinite(guess[1])&&isfinite(guess[2])&&fabs(guess[0])<=90&&fabs(guess[1])<=180&&guess[2]>-1000&&guess[2]<20000) {
        double p[3]={guess[0]*D2R,guess[1]*D2R,guess[2]};pos2ecef(p,solution.rr);
    }
    double azel[MAXSAT*2];char message[256]={0};
    ssat_t *satellite_status=calloc(MAXSAT,sizeof(*satellite_status));
    if(!satellite_status){status(c,RG8_INVALID_RESULT,"Satellite diagnostics allocation failed");return 0;}
    int ok=pntpos(observations,count,&c->nav,&opt,&solution,azel,satellite_status,message);
    for(int i=0;i<MAXSAT;i++)if(satellite_status[i].vs) {
        if(satsys(i+1,NULL)==SYS_GPS)d->used_gps++;else if(satsys(i+1,NULL)==SYS_GAL)d->used_galileo++;
    }
    free(satellite_status);d->used_satellites=solution.ns;
    d->required_observations=required(d->used_gps,d->used_galileo);
    if(!ok || solution.stat!=SOLQ_SINGLE || solution.ns<5 || solution.ns<d->required_observations ||
       d->used_gps+d->used_galileo!=solution.ns || strstr(message,"large chi-square")) {
        status(c,RG8_SOLVER_REJECTED,*message?message:"SPP failed residual, geometry or satellite-count checks");return 0;
    }
    double p[3],cov[9],enu[9];ecef2pos(solution.rr,p);
    for(int i=0;i<3;i++)cov[i+i*3]=solution.qr[i];
    cov[1]=cov[3]=solution.qr[3];cov[5]=cov[7]=solution.qr[4];cov[2]=cov[6]=solution.qr[5];covenu(p,cov,enu);
    if(!isfinite(p[0])||!isfinite(p[1])||!isfinite(p[2])||p[2]<-1000||p[2]>20000||
       !isfinite(enu[0])||!isfinite(enu[4])||!isfinite(enu[8])||enu[0]<0||enu[4]<0||enu[8]<0) {
        status(c,RG8_INVALID_RESULT,"Invalid position or formal covariance");return 0;
    }
    out[0]=p[0]*R2D;out[1]=p[1]*R2D;out[2]=p[2];out[3]=sqrt(enu[0]+enu[4]);out[4]=sqrt(enu[8]);out[5]=solution.ns;
    status(c,RG8_SOLVED,"GPS L1/Galileo E1 SPP passed residual, geometry, health and freshness checks");return 1;
}
int rg8_gnss_solve_mixed(rg8_gnss *c,int week,double tow,const double *rows,size_t row_count,const double *guess,double out[6]) {
    return solve_rows(c,week,tow,rows,row_count,guess,out);
}
int rg8_gnss_solve(rg8_gnss *c,int week,double tow,const double *rows,size_t row_count,const double *guess,double out[6]) {
    if(!rows || row_count>128)return solve_rows(c,week,tow,NULL,row_count,guess,out);
    double mixed[128*8];
    for(size_t i=0;i<row_count;i++) {
        const double *r=rows+5*i;double *v=mixed+8*i;
        v[0]=1;v[1]=r[0];v[2]=r[1];v[3]=r[2];v[4]=r[3];v[5]=1;v[6]=0;v[7]=0;
    }
    return solve_rows(c,week,tow,mixed,row_count,guess,out);
}

double rg8_gnss_geoid(double lat,double lon) {
    if(!isfinite(lat)||!isfinite(lon)||fabs(lat)>90||fabs(lon)>180)return NAN;
    double p[3]={lat*D2R,lon*D2R,0};return geoidh(p);
}
