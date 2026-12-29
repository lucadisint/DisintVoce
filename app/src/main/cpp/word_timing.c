#include "word_timing.h"

#include <math.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// ---------- testo in uscita ----------

typedef struct {
    char *buf;
    size_t len;
    size_t cap;
    bool failed;
} StrBuf;

static bool sb_ensure(StrBuf *b, size_t extra) {
    if (b->failed) return false;
    size_t need = b->len + extra + 1;
    if (need <= b->cap) return true;
    size_t cap = b->cap ? b->cap : 4096;
    while (cap < need) cap *= 2;
    char *p = (char *) realloc(b->buf, cap);
    if (!p) {
        b->failed = true;
        return false;
    }
    b->buf = p;
    b->cap = cap;
    return true;
}

// Una riga "tipo\tinizio\tfine\ttesto\n"; a capo e tab nel testo diventano spazi
static void sb_line(StrBuf *b, const char *kind, int64_t t0, int64_t t1, const char *text) {
    char head[64];
    int n = snprintf(head, sizeof(head), "%s\t%lld\t%lld\t", kind, (long long) t0, (long long) t1);
    size_t tl = strlen(text);
    if (n <= 0 || !sb_ensure(b, (size_t) n + tl + 1)) return;
    memcpy(b->buf + b->len, head, (size_t) n);
    b->len += (size_t) n;
    for (size_t i = 0; i < tl; i++) {
        char ch = text[i];
        b->buf[b->len++] = (ch == '\n' || ch == '\r' || ch == '\t') ? ' ' : ch;
    }
    b->buf[b->len++] = '\n';
    b->buf[b->len] = '\0';
}

// ---------- pause nell'audio ----------

#define FRAME_MS 10
#define FRAME_SAMPLES 160           // 10 ms a 16 kHz
#define MIN_PAUSE_MS 200            // pause piu' brevi fanno parte del parlato normale

typedef struct {
    int64_t t0;
    int64_t t1;
} Pause;

static int cmp_float(const void *a, const void *b) {
    float x = *(const float *) a, y = *(const float *) b;
    return (x > y) - (x < y);
}

// Trova i tratti di silenzio. La soglia si adatta al rumore di fondo e al volume della voce.
static Pause *find_pauses(const float *samples, int nSamples, int *count) {
    *count = 0;
    int nf = nSamples / FRAME_SAMPLES;
    if (!samples || nf < 20) return NULL;
    float *rms = (float *) malloc(sizeof(float) * (size_t) nf);
    float *sorted = (float *) malloc(sizeof(float) * (size_t) nf);
    Pause *out = (Pause *) malloc(sizeof(Pause) * (size_t) (nf / (MIN_PAUSE_MS / FRAME_MS) + 1));
    if (!rms || !sorted || !out) {
        free(rms);
        free(sorted);
        free(out);
        return NULL;
    }
    for (int i = 0; i < nf; i++) {
        double s = 0;
        for (int j = 0; j < FRAME_SAMPLES; j++) {
            float v = samples[i * FRAME_SAMPLES + j];
            s += (double) v * v;
        }
        rms[i] = (float) sqrt(s / FRAME_SAMPLES);
    }
    memcpy(sorted, rms, sizeof(float) * (size_t) nf);
    qsort(sorted, (size_t) nf, sizeof(float), cmp_float);
    float noise = sorted[nf / 10];
    float voice = sorted[(int) ((double) nf * 0.90)];
    float thr = noise * 2.5f;
    if (thr < voice * 0.04f) thr = voice * 0.04f;
    if (thr > voice * 0.20f) thr = voice * 0.20f;

    int n = 0, start = -1;
    for (int i = 0; i <= nf; i++) {
        bool quiet = i < nf && rms[i] < thr;
        if (quiet && start < 0) start = i;
        if (!quiet && start >= 0) {
            if ((i - start) * FRAME_MS >= MIN_PAUSE_MS) {
                out[n].t0 = (int64_t) start * FRAME_MS;
                out[n].t1 = (int64_t) i * FRAME_MS;
                n++;
            }
            start = -1;
        }
    }
    free(rms);
    free(sorted);
    *count = n;
    return out;
}

// ---------- parole ----------

typedef struct {
    char text[256];
    size_t len;
    int64_t t0;
    int64_t t1;
} Word;

// Toglie le pause dai bordi della parola: il modello le attacca all'una o all'altra parola vicina
static void trim_pauses(Word *w, const Pause *p, int n) {
    for (int i = 0; i < n; i++) {
        if (p[i].t1 <= w->t0) continue;
        if (p[i].t0 >= w->t1) break;
        int64_t before = p[i].t0 - w->t0;   // parlato della parola prima della pausa
        int64_t after = w->t1 - p[i].t1;    // e dopo
        if (after > before) {
            w->t0 = p[i].t1;
        } else {
            if (before > 0) w->t1 = p[i].t0;
            else w->t0 = p[i].t1;           // parola tutta dentro la pausa: aspetta la voce
            break;
        }
    }
    if (w->t1 < w->t0 + 40) w->t1 = w->t0 + 40;
}

static void flush_word(StrBuf *out, Word *w, const Pause *p, int nP) {
    if (w->len == 0) return;
    w->text[w->len] = '\0';
    trim_pauses(w, p, nP);
    sb_line(out, "W", w->t0, w->t1, w->text);
    w->len = 0;
}

char *voce_serialize_result(struct whisper_context *ctx, const float *samples, int nSamples) {
    StrBuf out = {0};
    int nPauses = 0;
    Pause *pauses = find_pauses(samples, nSamples, &nPauses);
    whisper_token eot = whisper_token_eot(ctx);
    int nSeg = whisper_full_n_segments(ctx);
    int64_t cursor = 0;     // fine del token precedente = inizio del prossimo

    for (int i = 0; i < nSeg; i++) {
        const char *seg = whisper_full_get_segment_text(ctx, i);
        if (!seg || !seg[0]) continue;
        sb_line(&out, "S", whisper_full_get_segment_t0(ctx, i) * 10, whisper_full_get_segment_t1(ctx, i) * 10, seg);

        Word w = {0};
        int nTok = whisper_full_n_tokens(ctx, i);
        for (int j = 0; j < nTok; j++) {
            whisper_token_data td = whisper_full_get_token_data(ctx, i, j);
            if (td.id >= eot) continue;
            const char *t = whisper_full_get_token_text(ctx, i, j);
            if (!t || !t[0]) continue;

            // In whisper.cpp t_dtw e' l'istante in cui il token FINISCE; -1 = non calcolato
            int64_t start = cursor, end;
            if (td.t_dtw >= 0) {
                end = td.t_dtw * 10;
            } else {
                if (td.t0 * 10 > start) start = td.t0 * 10;
                end = td.t1 * 10;
            }
            if (end < start) end = start;
            cursor = end;

            bool newWord = t[0] == ' ' || t[0] == '\n' || t[0] == '\t';
            while (*t == ' ' || *t == '\n' || *t == '\t') t++;
            if (!*t) continue;
            if (newWord) flush_word(&out, &w, pauses, nPauses);
            if (w.len == 0) w.t0 = start;
            w.t1 = end;
            size_t add = strlen(t);
            if (w.len + add < sizeof(w.text)) {
                memcpy(w.text + w.len, t, add);
                w.len += add;
            }
        }
        flush_word(&out, &w, pauses, nPauses);
    }
    free(pauses);
    if (out.failed) {
        free(out.buf);
        return NULL;
    }
    return out.buf;
}
