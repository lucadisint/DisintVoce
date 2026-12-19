#include <jni.h>
#include <android/log.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "whisper.h"

#define TAG "DisintVoceJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

// Contatore atomico di sessione: evita race condition se l'abort arriva a cavallo di due trascrizioni
static atomic_int g_active_session = 0;
static atomic_int g_aborted_session = 0;

typedef struct {
    JNIEnv *env;
    jobject callbackObj;
    jmethodID onProgressMid;
    jmethodID onSegmentBytesMid;
    int sessionId;
} CallbackBridge;

static bool is_session_aborted(int sessionId) {
    return atomic_load(&g_aborted_session) >= sessionId;
}

static bool abort_cb(void *user_data) {
    CallbackBridge *b = (CallbackBridge *) user_data;
    if (!b) return false;
    return is_session_aborted(b->sessionId);
}

static jbyteArray make_utf8_bytes(JNIEnv *env, const char *str) {
    if (!str) return (*env)->NewByteArray(env, 0);
    jsize len = (jsize) strlen(str);
    jbyteArray arr = (*env)->NewByteArray(env, len);
    if (arr && len > 0) {
        (*env)->SetByteArrayRegion(env, arr, 0, len, (const jbyte *) str);
    }
    return arr;
}

static void progress_cb(struct whisper_context *ctx, struct whisper_state *state, int progress, void *user_data) {
    (void) ctx;
    (void) state;
    CallbackBridge *b = (CallbackBridge *) user_data;
    if (!b || is_session_aborted(b->sessionId)) return;
    if (b->callbackObj && b->onProgressMid) {
        (*b->env)->CallVoidMethod(b->env, b->callbackObj, b->onProgressMid, (jint) progress);
    }
}

static void new_segment_cb(struct whisper_context *ctx, struct whisper_state *state, int n_new, void *user_data) {
    (void) state;
    CallbackBridge *b = (CallbackBridge *) user_data;
    if (!b || is_session_aborted(b->sessionId) || !b->callbackObj || !b->onSegmentBytesMid) return;

    int n_segments = whisper_full_n_segments(ctx);
    int start = n_segments - n_new;
    if (start < 0) start = 0;

    for (int i = start; i < n_segments; i++) {
        if (is_session_aborted(b->sessionId)) return;
        const char *seg = whisper_full_get_segment_text(ctx, i);
        if (seg && seg[0] != '\0') {
            jbyteArray jbytes = make_utf8_bytes(b->env, seg);
            if (jbytes) {
                (*b->env)->CallVoidMethod(b->env, b->callbackObj, b->onSegmentBytesMid, jbytes);
                (*b->env)->DeleteLocalRef(b->env, jbytes);
            }
        }
    }
}

JNIEXPORT void JNICALL
Java_it_disint_voce_WhisperNative_requestAbort(JNIEnv *env, jobject thiz) {
    (void) env;
    (void) thiz;
    int cur = atomic_load(&g_active_session);
    if (cur > 0) {
        atomic_store(&g_aborted_session, cur);
    }
    LOGI("Abort requested for Whisper session %d", cur);
}

JNIEXPORT jlong JNICALL
Java_it_disint_voce_WhisperNative_initContext(JNIEnv *env, jobject thiz, jstring modelPath) {
    (void) thiz;
    const char *path = (*env)->GetStringUTFChars(env, modelPath, NULL);
    if (!path) return 0;

    struct whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    cparams.flash_attn = true;
    struct whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    (*env)->ReleaseStringUTFChars(env, modelPath, path);

    if (!ctx) {
        LOGE("whisper_init_from_file_with_params failed");
        return 0;
    }
    LOGI("Whisper context initialized (ARM64 -O3 FP16+dotprod+flash_attn)");
    return (jlong) (intptr_t) ctx;
}

JNIEXPORT void JNICALL
Java_it_disint_voce_WhisperNative_freeContext(JNIEnv *env, jobject thiz, jlong ctxPtr) {
    (void) env;
    (void) thiz;
    if (ctxPtr != 0) {
        struct whisper_context *ctx = (struct whisper_context *) (intptr_t) ctxPtr;
        whisper_free(ctx);
    }
}

JNIEXPORT jbyteArray JNICALL
Java_it_disint_voce_WhisperNative_transcribeTimedUtf8(
        JNIEnv *env,
        jobject thiz,
        jlong ctxPtr,
        jint numThreads,
        jstring langStr,
        jfloatArray audioData,
        jobject callbackObj
) {
    (void) thiz;
    if (ctxPtr == 0 || audioData == NULL) {
        return (*env)->NewByteArray(env, 0);
    }

    int mySession = atomic_fetch_add(&g_active_session, 1) + 1;

    struct whisper_context *ctx = (struct whisper_context *) (intptr_t) ctxPtr;
    const char *lang = langStr ? (*env)->GetStringUTFChars(env, langStr, NULL) : "it";
    jfloat *samples = (*env)->GetFloatArrayElements(env, audioData, NULL);
    jsize nSamples = (*env)->GetArrayLength(env, audioData);

    CallbackBridge bridge = { env, callbackObj, NULL, NULL, mySession };
    if (callbackObj != NULL) {
        jclass cls = (*env)->GetObjectClass(env, callbackObj);
        bridge.onProgressMid = (*env)->GetMethodID(env, cls, "onProgress", "(I)V");
        bridge.onSegmentBytesMid = (*env)->GetMethodID(env, cls, "onSegmentBytes", "([B)V");
        (*env)->DeleteLocalRef(env, cls);
    }

    double audioSec = (double) nSamples / 16000.0;

    struct whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = (lang && strlen(lang) > 0) ? lang : "it";
    params.n_threads = numThreads > 0 ? numThreads : 4;
    params.offset_ms = 0;
    params.no_context = true;
    params.no_timestamps = false;
    params.single_segment = false;
    params.greedy.best_of = 1;
    params.temperature = 0.0f;
    params.temperature_inc = 0.0f;
    params.suppress_blank = true;
    params.abort_callback = abort_cb;
    params.abort_callback_user_data = &bridge;

    int maxCtx = whisper_n_audio_ctx(ctx);
    if (audioSec > 0.05 && audioSec < 20.0 && maxCtx >= 1500) {
        int needed = (int) (nSamples / 320) + 96;
        int aligned = ((needed + 255) / 256) * 256;
        if (aligned < 256) aligned = 256;
        if (aligned < 1280) {
            params.audio_ctx = aligned;
        } else {
            params.audio_ctx = 0;
        }
    } else {
        params.audio_ctx = 0;
    }

    LOGI("Transcribe start (sess=%d): %.2fs (%d samples), threads=%d, audio_ctx=%d",
         mySession, audioSec, (int) nSamples, params.n_threads, params.audio_ctx);

    if (callbackObj != NULL) {
        params.progress_callback = progress_cb;
        params.progress_callback_user_data = &bridge;
        params.new_segment_callback = new_segment_cb;
        params.new_segment_callback_user_data = &bridge;
    }

    int rc = whisper_full(ctx, params, samples, (int) nSamples);

    (*env)->ReleaseFloatArrayElements(env, audioData, samples, JNI_ABORT);
    if (langStr && lang) {
        (*env)->ReleaseStringUTFChars(env, langStr, lang);
    }

    if (rc != 0 || is_session_aborted(mySession)) {
        LOGI("whisper_full stopped (sess=%d, rc=%d, aborted=%d)",
             mySession, rc, is_session_aborted(mySession) ? 1 : 0);
        return (*env)->NewByteArray(env, 0);
    }

    // Serializza ogni segmento come "startMs\tendMs\ttext\n" in UTF-8 puro
    int nSegments = whisper_full_n_segments(ctx);
    size_t totalLen = 1;
    for (int i = 0; i < nSegments; i++) {
        const char *seg = whisper_full_get_segment_text(ctx, i);
        if (seg) totalLen += strlen(seg) + 48;
    }

    char *out = (char *) calloc(totalLen, 1);
    if (!out) {
        return (*env)->NewByteArray(env, 0);
    }

    size_t pos = 0;
    for (int i = 0; i < nSegments; i++) {
        const char *seg = whisper_full_get_segment_text(ctx, i);
        if (!seg || seg[0] == '\0') continue;
        int64_t t0Ms = (int64_t) whisper_full_get_segment_t0(ctx, i) * 10LL;
        int64_t t1Ms = (int64_t) whisper_full_get_segment_t1(ctx, i) * 10LL;
        int written = snprintf(out + pos, totalLen - pos, "%lld\t%lld\t",
                               (long long) t0Ms, (long long) t1Ms);
        if (written > 0 && pos + (size_t) written < totalLen) {
            pos += (size_t) written;
        }
        for (const char *p = seg; *p && pos + 2 < totalLen; p++) {
            char ch = (*p == '\n' || *p == '\r' || *p == '\t') ? ' ' : *p;
            out[pos++] = ch;
        }
        if (pos + 1 < totalLen) {
            out[pos++] = '\n';
        }
    }
    out[pos] = '\0';

    jbyteArray result = make_utf8_bytes(env, out);
    memset(out, 0, totalLen);
    free(out);
    return result;
}
