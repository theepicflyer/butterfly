/* JNI for io.github.theepicflyer.butterfly.lm.NativeLm (see lm.h). */
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

#include "lm.h"

typedef struct {
    lm *m;
    float *out;
} handle;

static void throw_state(JNIEnv *env, const char *msg) {
    jclass c = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (c) (*env)->ThrowNew(env, c, msg);
}

JNIEXPORT jlong JNICALL Java_io_github_theepicflyer_butterfly_lm_NativeLm_open(JNIEnv *env, jclass cls, jstring path) {
    (void)cls;
    const char *p = (*env)->GetStringUTFChars(env, path, NULL);
    if (!p) return 0;
    char err[256] = "";
    lm *m = lm_open(p, err, sizeof err);
    (*env)->ReleaseStringUTFChars(env, path, p);
    if (!m) {
        throw_state(env, err);
        return 0;
    }
    handle *h = calloc(1, sizeof(handle));
    if (h) h->out = malloc((size_t)lm_vocab(m) * sizeof(float));
    if (!h || !h->out) {
        if (h) free(h);
        lm_close(m);
        throw_state(env, "out of memory");
        return 0;
    }
    h->m = m;
    return (jlong)(intptr_t)h;
}

JNIEXPORT void JNICALL Java_io_github_theepicflyer_butterfly_lm_NativeLm_close(JNIEnv *env, jclass cls, jlong ptr) {
    (void)env, (void)cls;
    handle *h = (handle *)(intptr_t)ptr;
    if (!h) return;
    lm_close(h->m);
    free(h->out);
    free(h);
}

JNIEXPORT jint JNICALL Java_io_github_theepicflyer_butterfly_lm_NativeLm_vocab(JNIEnv *env, jclass cls, jlong ptr) {
    (void)env, (void)cls;
    return lm_vocab(((handle *)(intptr_t)ptr)->m);
}

JNIEXPORT jint JNICALL Java_io_github_theepicflyer_butterfly_lm_NativeLm_kernel(JNIEnv *env, jclass cls, jlong ptr) {
    (void)env, (void)cls;
    return lm_kernel(((handle *)(intptr_t)ptr)->m);
}

JNIEXPORT jint JNICALL Java_io_github_theepicflyer_butterfly_lm_NativeLm_setKernel(JNIEnv *env, jclass cls, jlong ptr, jint k) {
    (void)env, (void)cls;
    return lm_set_kernel(((handle *)(intptr_t)ptr)->m, k);
}

JNIEXPORT void JNICALL Java_io_github_theepicflyer_butterfly_lm_NativeLm_run(JNIEnv *env, jclass cls, jlong ptr, jintArray tokens,
                                                                         jint n, jint pos, jfloatArray out) {
    (void)cls;
    handle *h = (handle *)(intptr_t)ptr;
    int vocab = lm_vocab(h->m);
    if (n < 0 || n > (*env)->GetArrayLength(env, tokens) || (*env)->GetArrayLength(env, out) < vocab) {
        throw_state(env, "bad arguments");
        return;
    }
    jint *t = malloc((size_t)(n ? n : 1) * sizeof(jint));
    if (!t) {
        throw_state(env, "out of memory");
        return;
    }
    (*env)->GetIntArrayRegion(env, tokens, 0, n, t);
    char err[256] = "";
    int rc = lm_run(h->m, (const int *)t, n, pos, h->out, err, sizeof err);
    free(t);
    if (rc != 0) {
        throw_state(env, err);
        return;
    }
    (*env)->SetFloatArrayRegion(env, out, 0, vocab, h->out);
}
