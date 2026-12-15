/* JNI bridge between com.stbot.stt.TinyAsrNative and the tinyasr C API
 * (https://github.com/dkaraush/tinyasr — Telegram's on-device ASR engine).
 *
 * One model handle can serve several sequential transcriptions. All calls run
 * on the caller's thread; the thread is pinned to the big cores and tinyasr's
 * worker threads follow (see include/tinyasr.h in the vendored source).
 */
#define _GNU_SOURCE

#include <jni.h>
#include <string.h>
#include <stdlib.h>
#include <stdio.h>
#include <pthread.h>
#include <sched.h>

#include "tinyasr.h"

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_err[512] = {0};

static void set_err(const char *msg) {
    pthread_mutex_lock(&g_lock);
    if (msg == NULL) g_err[0] = 0;
    else {
        strncpy(g_err, msg, sizeof(g_err) - 1);
        g_err[sizeof(g_err) - 1] = 0;
    }
    pthread_mutex_unlock(&g_lock);
}

/* Returns the number of big cores (0: unknown); pins the calling thread. */
static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE], n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++)
        if (max > 0 && cap[i] * 10 >= max * 9) { CPU_SET(i, &set); big++; }
    if (big > 0) sched_setaffinity(0, sizeof set, &set);
    return big;
}

JNIEXPORT jint JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeVersion(JNIEnv *env, jobject thiz) {
    return (jint) tinyasr_version();
}

JNIEXPORT jlong JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeLoad(JNIEnv *env, jobject thiz, jbyteArray asr,
                                            jbyteArray vad, jbyteArray para) {
    set_err(NULL);
    if (asr == NULL || vad == NULL) { set_err("model byte arrays are null"); return 0; }
    jsize asr_len = (*env)->GetArrayLength(env, asr);
    jsize vad_len = (*env)->GetArrayLength(env, vad);
    jbyte *asr_buf = (*env)->GetByteArrayElements(env, asr, NULL);
    jbyte *vad_buf = (*env)->GetByteArrayElements(env, vad, NULL);
    jbyte *para_buf = NULL;
    jsize para_len = 0;
    if (para != NULL) {
        para_len = (*env)->GetArrayLength(env, para);
        para_buf = (*env)->GetByteArrayElements(env, para, NULL);
    }
    char err[256] = {0};
    tinyasr_models *m = tinyasr_load((const uint8_t *) asr_buf, (size_t) asr_len,
                                     (const uint8_t *) vad_buf, (size_t) vad_len,
                                     err, sizeof err);
    (*env)->ReleaseByteArrayElements(env, asr, asr_buf, JNI_ABORT);
    (*env)->ReleaseByteArrayElements(env, vad, vad_buf, JNI_ABORT);
    if (para != NULL) (*env)->ReleaseByteArrayElements(env, para, para_buf, JNI_ABORT);
    if (m == NULL) { set_err(err[0] ? err : "tinyasr_load failed"); return 0; }
    if (para_buf != NULL) {
        int ok = tinyasr_set_para(m, (const uint8_t *) para_buf, (size_t) para_len, err, sizeof err);
        if (!ok) { /* paragraphing is optional; keep going without it */ }
    }
    int threads = pin_to_big_cores();
    if (threads < 1) threads = 2; /* sensible default on phones with unknown topology */
    tinyasr_set_threads(m, (uint32_t) threads);
    return (jlong) (intptr_t) m;
}

JNIEXPORT jstring JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeError(JNIEnv *env, jobject thiz) {
    pthread_mutex_lock(&g_lock);
    jstring s = g_err[0] ? (*env)->NewStringUTF(env, g_err) : NULL;
    pthread_mutex_unlock(&g_lock);
    return s;
}

JNIEXPORT void JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeUnload(JNIEnv *env, jobject thiz, jlong handle) {
    if (handle != 0) tinyasr_free((tinyasr_models *) (intptr_t) handle);
}

JNIEXPORT jint JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeLangCount(JNIEnv *env, jobject thiz, jlong handle) {
    return handle ? (jint) tinyasr_lang_count((const tinyasr_models *) (intptr_t) handle) : 0;
}

JNIEXPORT jstring JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeLang(JNIEnv *env, jobject thiz, jlong handle, jint index) {
    if (handle == 0) return NULL;
    const char *l = tinyasr_lang((const tinyasr_models *) (intptr_t) handle, (uint32_t) index);
    return l ? (*env)->NewStringUTF(env, l) : NULL;
}

JNIEXPORT jstring JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeTranscribeFile(JNIEnv *env, jobject thiz, jlong handle,
                                                      jfloatArray pcm, jint length,
                                                      jstring langs, jint beam) {
    set_err(NULL);
    if (handle == 0) { set_err("no models loaded"); return NULL; }
    if (pcm == NULL || length <= 0) { set_err("empty pcm"); return NULL; }
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    const char *lang_c = langs ? (*env)->GetStringUTFChars(env, langs, NULL) : NULL;

    tinyasr_file *f = tinyasr_file_new((const tinyasr_models *) (intptr_t) handle,
                                       (const float *) samples, (size_t) length, lang_c,
                                       (uint32_t) (beam > 0 ? beam : 4));
    if (lang_c != NULL) (*env)->ReleaseStringUTFChars(env, langs, lang_c);
    if (f == NULL) {
        (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
        set_err("tinyasr_file_new failed");
        return NULL;
    }

    /* Collect all pieces, then emit {"lang": "...", "words": [ ... ]}.
     * Each piece from tinyasr_file_next is itself a JSON array of words:
     * strip its outer brackets so the word objects splice into our array. */
    size_t cap = 4096, len = 0;
    char *json = malloc(cap);
    if (json == NULL) {
        tinyasr_file_free(f);
        (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
        set_err("out of memory");
        return NULL;
    }
    len += (size_t) snprintf(json + len, cap - len, "{\"words\":[");
    while (1) {
        const char *piece = tinyasr_file_next(f);
        if (piece == NULL) break;
        size_t plen = strlen(piece);
        if (plen < 2 || piece[0] != '[' || piece[plen - 1] != ']') continue;
        size_t inner = plen - 2; /* without '[' and ']' */
        while (len + inner + 96 > cap) {
            cap *= 2;
            char *grown = realloc(json, cap);
            if (grown == NULL) { free(json); json = NULL; break; }
            json = grown;
        }
        if (json == NULL) break;
        if (len > strlen("{\"words\":[")) {
            len += (size_t) snprintf(json + len, cap - len, ",");
        }
        memcpy(json + len, piece + 1, inner);
        len += inner;
    }
    const char *lang_after = tinyasr_file_lang(f);
    jstring result = NULL;
    if (json != NULL) {
        if (lang_after != NULL) {
            len += (size_t) snprintf(json + len, cap - len, "],\"lang\":\"%s\"}", lang_after);
        } else {
            len += (size_t) snprintf(json + len, cap - len, "]}");
        }
        result = (*env)->NewStringUTF(env, json);
        free(json);
    } else {
        set_err("out of memory while collecting words");
    }
    tinyasr_file_free(f);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    return result;
}

/* ---- live streaming sessions (tinyasr_session_*) ---- */

JNIEXPORT jlong JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeSessionNew(JNIEnv *env, jobject thiz, jlong handle,
                                                  jstring langs, jstring startLang, jint beam,
                                                  jint lowCpu) {
    set_err(NULL);
    if (handle == 0) { set_err("no models loaded"); return 0; }
    const char *lang_c = langs ? (*env)->GetStringUTFChars(env, langs, NULL) : NULL;
    const char *start_c = startLang ? (*env)->GetStringUTFChars(env, startLang, NULL) : NULL;
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *) (intptr_t) handle,
                                             lang_c, start_c, NULL,
                                             (uint32_t) (beam > 0 ? beam : 4),
                                             (int) lowCpu);
    if (lang_c != NULL) (*env)->ReleaseStringUTFChars(env, langs, lang_c);
    if (start_c != NULL) (*env)->ReleaseStringUTFChars(env, startLang, start_c);
    if (s == NULL) set_err("tinyasr_session_new failed");
    return (jlong) (intptr_t) s;
}

JNIEXPORT jstring JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeSessionPush(JNIEnv *env, jobject thiz, jlong session,
                                                   jfloatArray pcm, jint length) {
    if (session == 0 || pcm == NULL || length <= 0) return NULL;
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    const char *events = tinyasr_session_push((tinyasr_session *) (intptr_t) session,
                                              (const float *) samples, (size_t) length);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    return events ? (*env)->NewStringUTF(env, events) : NULL;
}

JNIEXPORT jstring JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeSessionFinish(JNIEnv *env, jobject thiz, jlong session) {
    if (session == 0) return NULL;
    const char *events = tinyasr_session_finish((tinyasr_session *) (intptr_t) session);
    return events ? (*env)->NewStringUTF(env, events) : NULL;
}

JNIEXPORT void JNICALL
Java_com_stbot_stt_TinyAsrNative_nativeSessionFree(JNIEnv *env, jobject thiz, jlong session) {
    if (session != 0) tinyasr_session_free((tinyasr_session *) (intptr_t) session);
}
