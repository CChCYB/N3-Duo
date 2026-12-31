/* Optional timing support. Only the render thread calls these functions.
 * EGL owns every object. No pointers, surfaces or image data cross JNI. */
#include <jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <string.h>

#define API(name) Java_local_n3duo_receiver_EglTimes_##name
#define UNKNOWN ((jlong)-3)
static PFNEGLGETNEXTFRAMEIDANDROIDPROC next_id;
static PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC supported;
static PFNEGLGETFRAMETIMESTAMPSANDROIDPROC timestamps;
static PFNEGLGETCOMPOSITORTIMINGANDROIDPROC timing;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *cookie) {
    (void)vm; (void)cookie;
    next_id=(PFNEGLGETNEXTFRAMEIDANDROIDPROC)eglGetProcAddress("eglGetNextFrameIdANDROID");
    supported=(PFNEGLGETFRAMETIMESTAMPSUPPORTEDANDROIDPROC)eglGetProcAddress("eglGetFrameTimestampSupportedANDROID");
    timestamps=(PFNEGLGETFRAMETIMESTAMPSANDROIDPROC)eglGetProcAddress("eglGetFrameTimestampsANDROID");
    timing=(PFNEGLGETCOMPOSITORTIMINGANDROIDPROC)eglGetProcAddress("eglGetCompositorTimingANDROID");
    return JNI_VERSION_1_6;
}
static int extensions(EGLDisplay display) {
    const char name[]="EGL_ANDROID_get_frame_timestamps";
    const char *list=eglQueryString(display,EGL_EXTENSIONS);
    if(!list)return 0;
    const char *p=strstr(list,name);
    return p && (p==list || p[-1]==' ') && (p[sizeof(name)-1]==' ' || p[sizeof(name)-1]=='\0');
}
JNIEXPORT jboolean JNICALL API(enable)(JNIEnv *env,jclass cls) {
    (void)env; (void)cls;
    EGLDisplay d=eglGetCurrentDisplay();
    EGLSurface s=eglGetCurrentSurface(EGL_DRAW);
    if(d==EGL_NO_DISPLAY || s==EGL_NO_SURFACE || !next_id || !supported || !timestamps || !extensions(d))
        return JNI_FALSE;
    if(!supported(d,s,EGL_DISPLAY_PRESENT_TIME_ANDROID) ||
       !eglSurfaceAttrib(d,s,EGL_TIMESTAMPS_ANDROID,EGL_TRUE)){
        (void)eglGetError();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}
JNIEXPORT jlong JNICALL API(nextFrame)(JNIEnv *env,jclass cls) {
    (void)env; (void)cls;
    EGLuint64KHR id=0;
    if(next_id && next_id(eglGetCurrentDisplay(),eglGetCurrentSurface(EGL_DRAW),&id))return (jlong)id;
    (void)eglGetError();
    return UNKNOWN;
}
JNIEXPORT jlong JNICALL API(presentTime)(JNIEnv *env,jclass cls,jlong id) {
    (void)env; (void)cls;
    EGLnsecsANDROID value=0;
    const EGLint key=EGL_DISPLAY_PRESENT_TIME_ANDROID;
    if(timestamps && id>=0 && timestamps(eglGetCurrentDisplay(),eglGetCurrentSurface(EGL_DRAW),
          (EGLuint64KHR)id,1,&key,&value))return (jlong)value;
    (void)eglGetError();
    return UNKNOWN;
}
JNIEXPORT jlong JNICALL API(interval)(JNIEnv *env,jclass cls) {
    (void)env; (void)cls;
    EGLDisplay d=eglGetCurrentDisplay();
    EGLSurface s=eglGetCurrentSurface(EGL_DRAW);
    EGLnsecsANDROID value=0;
    const EGLint key=EGL_COMPOSITE_INTERVAL_ANDROID;
    if(!timing || d==EGL_NO_DISPLAY || s==EGL_NO_SURFACE || !extensions(d))return 0;
    if(timing(d,s,1,&key,&value) && value>=1000000 && value<=100000000)return (jlong)value;
    (void)eglGetError();
    return 0;
}
JNIEXPORT void JNICALL API(stop)(JNIEnv *env,jclass cls) {
    (void)env; (void)cls;
    if(!eglSurfaceAttrib(eglGetCurrentDisplay(),eglGetCurrentSurface(EGL_DRAW),EGL_TIMESTAMPS_ANDROID,EGL_FALSE))
        (void)eglGetError();
}
