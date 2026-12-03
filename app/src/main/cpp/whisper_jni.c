#include <jni.h>
#include <android/log.h>
#include <stdlib.h>
#include <string.h>
#include "whisper.h"

#define TAG "DisintVoceJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

typedef struct {
    JNIEnv *env;
    jobject callbackObj;
    jmethodID onProgressMid;
    jmethodID onSegmentMid;
} CallbackBridge;

static void progress_cb(struct whisper_context *ctx, struct whisper_state *state, int progress, void *user_data) {
    (void) ctx;
    (void) state;
    CallbackBridge *b = (CallbackBridge *) user_data;
    if (b && b->callbackObj && b->onProgressMid) {
        (*b->env)->CallVoidMethod(b->env, b->callbackObj, b->onProgressMid, (jint) progress);
    }
}

static void new_segment_cb(struct whisper_context *ctx, struct whisper_state *state, int n_new, void *user_data) {
    (void) state;
    CallbackBridge *b = (CallbackBridge *) user_data;
    if (!b || !b->callbackObj || !b->onSegmentMid) return;

    int n_segments = whisper_full_n_segments(ctx);
    int start = n_segments - n_new;
    if (start < 0) start = 0;

    for (int i = start; i < n_segments; i++) {
        const char *seg = whisper_full_get_segment_text(ctx, i);
        if (seg && seg[0] != '\0') {
            jstring jseg = (*b->env)->NewStringUTF(b->env, seg);
            if (jseg) {
                (*b->env)->CallVoidMethod(b->env, b->callbackObj, b->onSegmentMid, jseg);
                (*b->env)->DeleteLocalRef(b->env, jseg);
            }
        }
    }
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

JNIEXPORT jstring JNICALL
Java_it_disint_voce_WhisperNative_transcribe(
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
        return (*env)->NewStringUTF(env, "");
    }

    struct whisper_context *ctx = (struct whisper_context *) (intptr_t) ctxPtr;
    const char *lang = langStr ? (*env)->GetStringUTFChars(env, langStr, NULL) : "it";
    jfloat *samples = (*env)->GetFloatArrayElements(env, audioData, NULL);
    jsize nSamples = (*env)->GetArrayLength(env, audioData);

    CallbackBridge bridge = { env, callbackObj, NULL, NULL };
    if (callbackObj != NULL) {
        jclass cls = (*env)->GetObjectClass(env, callbackObj);
        bridge.onProgressMid = (*env)->GetMethodID(env, cls, "onProgress", "(I)V");
        bridge.onSegmentMid = (*env)->GetMethodID(env, cls, "onSegment", "(Ljava/lang/String;)V");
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
    params.no_timestamps = true;
    params.single_segment = (audioSec <= 20.0);
    params.greedy.best_of = 1;
    params.temperature = 0.0f;
    params.temperature_inc = 0.0f;
    params.suppress_blank = true;

    // OTTIMIZZAZIONE CRITICA AUDIO BREVI:
    // Di default Whisper elabora SEMPRE 30 secondi (audio_ctx = 1500 frame, O(N^2)!)
    // anche per un vocale di 3-4 secondi.
    // Riducendo audio_ctx (multiplo di 256 per flash_attn, con margine +2s) per audio < 20s
    // l'encoder diventa 3x-6x più veloce mantenendo la stessa identica precisione!
    int maxCtx = whisper_n_audio_ctx(ctx);
    if (audioSec > 0.05 && audioSec < 20.0 && maxCtx >= 1500) {
        int needed = (int) (nSamples / 320) + 96; // 50 frame/s + ~2s margine sicurezza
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

    LOGI("Transcribe start: %.2fs (%d samples), threads=%d, audio_ctx=%d",
         audioSec, (int) nSamples, params.n_threads, params.audio_ctx);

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

    if (rc != 0) {
        LOGE("whisper_full failed with code %d", rc);
        return (*env)->NewStringUTF(env, "");
    }

    int nSegments = whisper_full_n_segments(ctx);
    size_t totalLen = 1;
    for (int i = 0; i < nSegments; i++) {
        const char *seg = whisper_full_get_segment_text(ctx, i);
        if (seg) totalLen += strlen(seg) + 1;
    }

    char *out = (char *) calloc(totalLen, 1);
    if (!out) {
        return (*env)->NewStringUTF(env, "");
    }

    for (int i = 0; i < nSegments; i++) {
        const char *seg = whisper_full_get_segment_text(ctx, i);
        if (seg) strcat(out, seg);
    }

    jstring result = (*env)->NewStringUTF(env, out);
    memset(out, 0, totalLen);
    free(out);
    return result;
}
