#include <jni.h>
#include <stdint.h>
#include "rg8_gnss.h"

JNIEXPORT jlong JNICALL Java_com_rg8_mobile_NativeRtkLib_createNative(JNIEnv *env, jclass type) {
    (void)env; (void)type;
    return (jlong)(intptr_t)rg8_gnss_create();
}
JNIEXPORT void JNICALL Java_com_rg8_mobile_NativeRtkLib_destroyNative(JNIEnv *env, jclass type, jlong handle) {
    (void)env; (void)type;
    rg8_gnss_destroy((rg8_gnss *)(intptr_t)handle);
}
JNIEXPORT jboolean JNICALL Java_com_rg8_mobile_NativeRtkLib_navigationNative(
        JNIEnv *env, jclass type, jlong handle, jint svid, jint subframe, jbyteArray bytes) {
    (void)type;
    if (!bytes || (*env)->GetArrayLength(env, bytes) != 40) return JNI_FALSE;
    uint8_t words[40];
    (*env)->GetByteArrayRegion(env, bytes, 0, 40, (jbyte *)words);
    if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    return rg8_gnss_navigation((rg8_gnss *)(intptr_t)handle, svid, subframe, words, 40) ? JNI_TRUE : JNI_FALSE;
}
JNIEXPORT jint JNICALL Java_com_rg8_mobile_NativeRtkLib_countNative(JNIEnv *env, jclass type, jlong handle) {
    (void)env; (void)type;
    return rg8_gnss_ephemeris_count((rg8_gnss *)(intptr_t)handle);
}
JNIEXPORT jint JNICALL Java_com_rg8_mobile_NativeRtkLib_importNative(JNIEnv *env,jclass type,jlong handle,jstring path) {
    (void)type;
    if(!path)return -1;
    const char *name=(*env)->GetStringUTFChars(env,path,NULL);
    if(!name)return -5;
    int result=rg8_gnss_import_navigation((rg8_gnss *)(intptr_t)handle,name);
    (*env)->ReleaseStringUTFChars(env,path,name);
    return result;
}
JNIEXPORT jintArray JNICALL Java_com_rg8_mobile_NativeRtkLib_diagnosticsNative(JNIEnv *env,jclass type,jlong handle) {
    (void)type;
    const rg8_diagnostics *d=rg8_gnss_diagnostics((rg8_gnss *)(intptr_t)handle);
    if(!d)return NULL;
    jint values[22]={d->status,d->input_rows,d->valid_observations,d->matched_ephemerides,d->used_satellites,
        d->missing_ephemerides,d->stale_ephemerides,d->unhealthy_ephemerides,d->nav_frames_accepted,
        d->nav_frames_rejected,d->nav_ephemerides_decoded,d->imported_records,d->navigation_source,
        d->valid_gps,d->valid_galileo,d->matched_gps,d->matched_galileo,d->used_gps,d->used_galileo,
        d->required_observations,d->imported_gps_records,d->imported_galileo_records};
    jintArray result=(*env)->NewIntArray(env,22);
    if(result)(*env)->SetIntArrayRegion(env,result,0,22,values);
    return result;
}
JNIEXPORT jstring JNICALL Java_com_rg8_mobile_NativeRtkLib_diagnosticMessageNative(JNIEnv *env,jclass type,jlong handle) {
    (void)type;
    const rg8_diagnostics *d=rg8_gnss_diagnostics((rg8_gnss *)(intptr_t)handle);
    return (*env)->NewStringUTF(env,d?d->message:"Native engine is closed");
}
JNIEXPORT jdoubleArray JNICALL Java_com_rg8_mobile_NativeRtkLib_solveNative(
        JNIEnv *env, jclass type, jlong handle, jint week, jdouble tow, jdoubleArray values,
        jdouble lat, jdouble lon, jdouble height) {
    (void)type;
    jsize length = values ? (*env)->GetArrayLength(env, values) : 0;
    if (!values || length > 640 || length % 5) {
        rg8_gnss_solve((rg8_gnss *)(intptr_t)handle,week,tow,NULL,0,NULL,NULL);
        return NULL;
    }
    double rows[640], result[6], guess[3] = {lat, lon, height};
    (*env)->GetDoubleArrayRegion(env, values, 0, length, rows);
    if ((*env)->ExceptionCheck(env)) return NULL;
    if (!rg8_gnss_solve((rg8_gnss *)(intptr_t)handle, week, tow, rows, length / 5, guess, result)) return NULL;
    jdoubleArray output = (*env)->NewDoubleArray(env, 6);
    if (output) (*env)->SetDoubleArrayRegion(env, output, 0, 6, result);
    return output;
}
JNIEXPORT jdoubleArray JNICALL Java_com_rg8_mobile_NativeRtkLib_solveMixedNative(
        JNIEnv *env, jclass type, jlong handle, jint week, jdouble tow, jdoubleArray values,
        jdouble lat, jdouble lon, jdouble height) {
    (void)type;
    jsize length=values?(*env)->GetArrayLength(env,values):0;
    if(!values || length>1024 || length%8) {
        rg8_gnss_solve_mixed((rg8_gnss *)(intptr_t)handle,week,tow,NULL,0,NULL,NULL);return NULL;
    }
    double rows[1024],result[6],guess[3]={lat,lon,height};
    (*env)->GetDoubleArrayRegion(env,values,0,length,rows);
    if((*env)->ExceptionCheck(env))return NULL;
    if(!rg8_gnss_solve_mixed((rg8_gnss *)(intptr_t)handle,week,tow,rows,length/8,guess,result))return NULL;
    jdoubleArray output=(*env)->NewDoubleArray(env,6);
    if(output)(*env)->SetDoubleArrayRegion(env,output,0,6,result);
    return output;
}
JNIEXPORT jdouble JNICALL Java_com_rg8_mobile_NativeRtkLib_geoidNative(
        JNIEnv *env, jclass type, jdouble lat, jdouble lon) {
    (void)env; (void)type;
    return rg8_gnss_geoid(lat, lon);
}
