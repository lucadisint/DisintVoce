#include <jni.h>
#include <android/log.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "whisper.h"
#include "word_timing.h"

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
    int emittedSegments;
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

static void new_segment_cb(struct whisper_context *ctx, struct whisper_state *state, int n_new, void *user_data);

static void progress_cb(struct whisper_context *ctx, struct whisper_state *state, int progress, void *user_data) {
    CallbackBridge *b = (CallbackBridge *) user_data;
    if (!b || is_session_aborted(b->sessionId)) return;
    new_segment_cb(ctx, state, 0, user_data);
    if (b->callbackObj && b->onProgressMid) {
        (*b->env)->CallVoidMethod(b->env, b->callbackObj, b->onProgressMid, (jint) progress);
    }
}

static void new_segment_cb(struct whisper_context *ctx, struct whisper_state *state, int n_new, void *user_data) {
    (void) state;
    CallbackBridge *b = (CallbackBridge *) user_data;
    if (!b || is_session_aborted(b->sessionId) || !b->callbackObj || !b->onSegmentBytesMid) return;

    int n_segments = whisper_full_n_segments(ctx);
    // Con DTW attivo n_new non e' affidabile: si tiene il conto dei segmenti gia' mostrati
    (void) n_new;
    while (b->emittedSegments < n_segments) {
        int i = b->emittedSegments++;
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
    // DTW: tempi reali delle parole per il Karaoke. Non e' compatibile con flash_attn.
    cparams.flash_attn = false;
    cparams.dtw_token_timestamps = true;
    cparams.dtw_aheads_preset = WHISPER_AHEADS_SMALL;
    struct whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    (*env)->ReleaseStringUTFChars(env, modelPath, path);

    if (!ctx) {
        LOGE("whisper_init_from_file_with_params failed");
        return 0;
    }
    LOGI("Whisper context initialized (ARM64 -O3 FP16+dotprod, DTW)");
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

    CallbackBridge bridge = { env, callbackObj, NULL, NULL, mySession, 0 };
    if (callbackObj != NULL) {
        jclass cls = (*env)->GetObjectClass(env, callbackObj);
        bridge.onProgressMid = (*env)->GetMethodID(env, cls, "onProgress", "(I)V");
        bridge.onSegmentBytesMid = (*env)->GetMethodID(env, cls, "onSegmentBytes", "([B)V");
        (*env)->DeleteLocalRef(env, cls);
    }

    double audioSec = (double) nSamples / 16000.0;
    bool isItalian = (!lang || lang[0] == '\0' || strcmp(lang, "it") == 0);

    struct whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_timestamps = false;
    params.print_special = false;
    params.translate = false;
    params.language = (lang && strlen(lang) > 0) ? lang : "it";
    params.n_threads = numThreads > 0 ? numThreads : 4;
    params.offset_ms = 0;
    // Qualità migliorata per voci difficili: contesto attivo + fallback temperatura + best_of=2 + prompt italiano
    params.no_context = false;
    params.no_timestamps = false;
    params.token_timestamps = true;
    params.single_segment = false;
    params.greedy.best_of = 2;
    params.temperature = 0.0f;
    params.temperature_inc = 0.2f;
    params.entropy_thold = 2.4f;
    params.logprob_thold = -1.0f;
    params.suppress_blank = true;
    if (isItalian) {
        params.initial_prompt = "Trascrizione fedele in italiano di un messaggio vocale WhatsApp con punteggiatura corretta.";
    }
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

    LOGI("Transcribe start (sess=%d): %.2fs (%d samples), threads=%d, audio_ctx=%d, token_ts=1",
         mySession, audioSec, (int) nSamples, params.n_threads, params.audio_ctx);

    if (callbackObj != NULL) {
        params.progress_callback = progress_cb;
        params.progress_callback_user_data = &bridge;
        params.new_segment_callback = new_segment_cb;
        params.new_segment_callback_user_data = &bridge;
    }

    int rc = whisper_full(ctx, params, samples, (int) nSamples);

    if (langStr && lang) {
        (*env)->ReleaseStringUTFChars(env, langStr, lang);
    }

    if (rc != 0 || is_session_aborted(mySession)) {
        LOGI("whisper_full stopped (sess=%d, rc=%d, aborted=%d)",
             mySession, rc, is_session_aborted(mySession) ? 1 : 0);
        (*env)->ReleaseFloatArrayElements(env, audioData, samples, JNI_ABORT);
        return (*env)->NewByteArray(env, 0);
    }

    // Segmenti e parole con i tempi reali (vedi word_timing.h)
    char *out = voce_serialize_result(ctx, samples, (int) nSamples);
    (*env)->ReleaseFloatArrayElements(env, audioData, samples, JNI_ABORT);
    jbyteArray result = make_utf8_bytes(env, out ? out : "");
    if (out) {
        memset(out, 0, strlen(out));
        free(out);
    }
    return result;
}
