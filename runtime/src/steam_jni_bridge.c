/*
 * steam_jni_bridge.c - Non-blocking Android JNI backend for steam_backend_t.
 *
 * Bridges C runtime (SDLThread / worker threads) to Kotlin JavaSteam manager
 * (ch.plum.mewgenics.steam.SteamNativeBridge) with strict fire-and-forget writes:
 * every Kotlin call immediately dispatches to Dispatchers.IO and returns without
 * blocking the game thread.
 */
#ifdef __ANDROID__
#include "w64.h"
#include "steam_backend.h"
#include <jni.h>
#include <pthread.h>
#include <string.h>

static JavaVM *g_jvm;
static jclass  g_bridge_cls;
static jmethodID g_mid_init;
static jmethodID g_mid_shutdown;
static jmethodID g_mid_request_stats;
static jmethodID g_mid_set_ach;
static jmethodID g_mid_clear_ach;
static jmethodID g_mid_set_stat_i;
static jmethodID g_mid_set_stat_f;
static jmethodID g_mid_store_stats;
static jmethodID g_mid_save_closed;

static JNIEnv *get_env(int *did_attach)
{
    *did_attach = 0;
    if (!g_jvm) return NULL;
    JNIEnv *env = NULL;
    jint st = (*g_jvm)->GetEnv(g_jvm, (void **)&env, JNI_VERSION_1_6);
    if (st == JNI_OK) return env;
    if (st == JNI_EDETACHED) {
        if ((*g_jvm)->AttachCurrentThreadAsDaemon(g_jvm, &env, NULL) == JNI_OK) {
            *did_attach = 1;
            return env;
        }
    }
    return NULL;
}

static void finish_env(JNIEnv *env, int did_attach)
{
    if (env && (*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
    }
    if (did_attach && g_jvm) {
        (*g_jvm)->DetachCurrentThread(g_jvm);
    }
}

static int jni_steam_init(void)
{
    int att = 0;
    JNIEnv *env = get_env(&att);
    if (env && g_bridge_cls && g_mid_init) {
        (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_init);
    }
    finish_env(env, att);
    return 0;
}

static void jni_steam_shutdown(void)
{
    int att = 0;
    JNIEnv *env = get_env(&att);
    if (env && g_bridge_cls && g_mid_shutdown) {
        (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_shutdown);
    }
    finish_env(env, att);
}

static void jni_request_stats(void)
{
    int att = 0;
    JNIEnv *env = get_env(&att);
    if (env && g_bridge_cls && g_mid_request_stats) {
        (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_request_stats);
    }
    finish_env(env, att);
}

static void jni_call_str(jmethodID mid, const char *s)
{
    if (!mid || !s) return;
    int att = 0;
    JNIEnv *env = get_env(&att);
    if (env && g_bridge_cls) {
        jstring js = (*env)->NewStringUTF(env, s);
        if (js) {
            (*env)->CallStaticVoidMethod(env, g_bridge_cls, mid, js);
            (*env)->DeleteLocalRef(env, js);
        }
    }
    finish_env(env, att);
}

static void jni_set_ach(const char *name)      { jni_call_str(g_mid_set_ach, name); }
static void jni_clear_ach(const char *name)    { jni_call_str(g_mid_clear_ach, name); }
static void jni_save_closed(const char *path)  { jni_call_str(g_mid_save_closed, path); }

static void jni_set_stat_int(const char *name, int32_t val)
{
    if (!g_mid_set_stat_i || !name) return;
    int att = 0;
    JNIEnv *env = get_env(&att);
    if (env && g_bridge_cls) {
        jstring js = (*env)->NewStringUTF(env, name);
        if (js) {
            (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_set_stat_i, js, (jint)val);
            (*env)->DeleteLocalRef(env, js);
        }
    }
    finish_env(env, att);
}

static void jni_set_stat_float(const char *name, float val)
{
    if (!g_mid_set_stat_f || !name) return;
    int att = 0;
    JNIEnv *env = get_env(&att);
    if (env && g_bridge_cls) {
        jstring js = (*env)->NewStringUTF(env, name);
        if (js) {
            (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_set_stat_f, js, (jfloat)val);
            (*env)->DeleteLocalRef(env, js);
        }
    }
    finish_env(env, att);
}

static void jni_store_stats(void)
{
    int att = 0;
    JNIEnv *env = get_env(&att);
    if (env && g_bridge_cls && g_mid_store_stats) {
        (*env)->CallStaticVoidMethod(env, g_bridge_cls, g_mid_store_stats);
    }
    finish_env(env, att);
}

static const steam_backend_t g_jni_backend = {
    .name                    = "android-javasteam",
    .init                    = jni_steam_init,
    .shutdown                = jni_steam_shutdown,
    .request_stats_async     = jni_request_stats,
    .set_achievement_async   = jni_set_ach,
    .clear_achievement_async = jni_clear_ach,
    .set_stat_int_async      = jni_set_stat_int,
    .set_stat_float_async    = jni_set_stat_float,
    .store_stats_async       = jni_store_stats,
    .on_save_closed_async    = jni_save_closed,
};

/* ---- Java -> C JNI entry points (ch.plum.mewgenics.steam.SteamNativeBridge) ---- */

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_steam_SteamNativeBridge_nativeRegisterBridge(JNIEnv *env, jclass cls)
{
    if (!g_jvm) (*env)->GetJavaVM(env, &g_jvm);
    if (g_bridge_cls) (*env)->DeleteGlobalRef(env, g_bridge_cls);
    g_bridge_cls = (jclass)(*env)->NewGlobalRef(env, cls);
    g_mid_init          = (*env)->GetStaticMethodID(env, cls, "onNativeInit", "()V");
    g_mid_shutdown      = (*env)->GetStaticMethodID(env, cls, "onNativeShutdown", "()V");
    g_mid_request_stats = (*env)->GetStaticMethodID(env, cls, "onNativeRequestStats", "()V");
    g_mid_set_ach       = (*env)->GetStaticMethodID(env, cls, "onNativeSetAchievement", "(Ljava/lang/String;)V");
    g_mid_clear_ach     = (*env)->GetStaticMethodID(env, cls, "onNativeClearAchievement", "(Ljava/lang/String;)V");
    g_mid_set_stat_i    = (*env)->GetStaticMethodID(env, cls, "onNativeSetStatInt", "(Ljava/lang/String;I)V");
    g_mid_set_stat_f    = (*env)->GetStaticMethodID(env, cls, "onNativeSetStatFloat", "(Ljava/lang/String;F)V");
    g_mid_store_stats   = (*env)->GetStaticMethodID(env, cls, "onNativeStoreStats", "()V");
    g_mid_save_closed   = (*env)->GetStaticMethodID(env, cls, "onNativeSaveClosed", "(Ljava/lang/String;)V");
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    steam_register_backend(&g_jni_backend);
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_steam_SteamNativeBridge_nativeSetIdentity(
    JNIEnv *env, jclass cls, jlong steamId, jstring persona, jstring lang, jboolean loggedOn)
{
    (void)cls;
    const char *p = persona ? (*env)->GetStringUTFChars(env, persona, NULL) : NULL;
    const char *l = lang ? (*env)->GetStringUTFChars(env, lang, NULL) : NULL;
    steam_cache_set_identity((uint64_t)steamId, p, l, loggedOn ? 1 : 0);
    if (p) (*env)->ReleaseStringUTFChars(env, persona, p);
    if (l) (*env)->ReleaseStringUTFChars(env, lang, l);
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_steam_SteamNativeBridge_nativePutAchievement(
    JNIEnv *env, jclass cls, jstring apiName, jboolean unlocked, jint unlockTime)
{
    (void)cls;
    if (!apiName) return;
    const char *s = (*env)->GetStringUTFChars(env, apiName, NULL);
    if (s) {
        steam_cache_put_achievement(s, unlocked ? 1 : 0, (uint32_t)unlockTime, 0);
        (*env)->ReleaseStringUTFChars(env, apiName, s);
    }
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_steam_SteamNativeBridge_nativePutStatInt(
    JNIEnv *env, jclass cls, jstring apiName, jint value)
{
    (void)cls;
    if (!apiName) return;
    const char *s = (*env)->GetStringUTFChars(env, apiName, NULL);
    if (s) {
        steam_cache_put_stat_int(s, (int32_t)value, 0);
        (*env)->ReleaseStringUTFChars(env, apiName, s);
    }
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_steam_SteamNativeBridge_nativePutStatFloat(
    JNIEnv *env, jclass cls, jstring apiName, jfloat value)
{
    (void)cls;
    if (!apiName) return;
    const char *s = (*env)->GetStringUTFChars(env, apiName, NULL);
    if (s) {
        steam_cache_put_stat_float(s, (float)value, 0);
        (*env)->ReleaseStringUTFChars(env, apiName, s);
    }
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_steam_SteamNativeBridge_nativeSetStatsReady(
    JNIEnv *env, jclass cls, jboolean ready)
{
    (void)env; (void)cls;
    steam_cache_set_stats_ready(ready ? 1 : 0);
}

JNIEXPORT void JNICALL Java_ch_plum_mewgenics_steam_SteamNativeBridge_nativeEnqueueCallback(
    JNIEnv *env, jclass cls, jint type, jstring arg, jint code, jlong u64)
{
    (void)cls;
    const char *s = arg ? (*env)->GetStringUTFChars(env, arg, NULL) : NULL;
    steam_cb_enqueue((int)type, s, (int32_t)code, (uint64_t)u64);
    if (s) (*env)->ReleaseStringUTFChars(env, arg, s);
}

#else
typedef int steam_jni_bridge_host_unused_t;
#endif /* __ANDROID__ */
