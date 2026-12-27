// SPDX-License-Identifier: GPL-3.0-or-later
// Мост Java -> tinyasr (github.com/dkaraush/tinyasr, include/tinyasr.h). JSON отдаём байтами:
// NewStringUTF ждёт «модифицированный UTF-8», а байты Java декодирует сама.
#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "tinyasr.h"

#define FN(name) Java_ru_autopasha_app_Asr_##name

static jbyteArray bytes(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    jsize n = (jsize) strlen(s);
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out != NULL) (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *) s);
    return out;
}

JNIEXPORT jlong JNICALL FN(load)(JNIEnv *env, jclass cls, jstring asr, jstring vad, jint threads) {
    const char *a = (*env)->GetStringUTFChars(env, asr, NULL);
    const char *v = (*env)->GetStringUTFChars(env, vad, NULL);
    char err[256];
    tinyasr_models *m = (a && v) ? tinyasr_load_file(a, v, err, sizeof err) : NULL;
    if (a) (*env)->ReleaseStringUTFChars(env, asr, a);
    if (v) (*env)->ReleaseStringUTFChars(env, vad, v);
    if (m != NULL) tinyasr_set_threads(m, (uint32_t) threads);
    return (jlong) (intptr_t) m;
}

JNIEXPORT jlong JNICALL FN(open)(JNIEnv *env, jclass cls, jlong models, jstring lang) {
    const char *l = (*env)->GetStringUTFChars(env, lang, NULL);
    if (l == NULL) return 0;
    // beam 1 и low_cpu 1: телефон, текст нужен сразу; точную расшифровку потом делает сервер.
    tinyasr_session *s = tinyasr_session_new((const tinyasr_models *) (intptr_t) models, l, NULL, 1, 1, NULL, 0);
    (*env)->ReleaseStringUTFChars(env, lang, l);
    return (jlong) (intptr_t) s;
}

JNIEXPORT jbyteArray JNICALL FN(push)(JNIEnv *env, jclass cls, jlong session, jfloatArray pcm, jint n) {
    if (n <= 0 || n > (*env)->GetArrayLength(env, pcm)) return NULL;
    jfloat *p = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (p == NULL) return NULL;
    const char *json = tinyasr_session_push((tinyasr_session *) (intptr_t) session, p, (size_t) n);
    (*env)->ReleaseFloatArrayElements(env, pcm, p, JNI_ABORT);
    return bytes(env, json);
}

JNIEXPORT void JNICALL FN(close)(JNIEnv *env, jclass cls, jlong session) {
    tinyasr_session_free((tinyasr_session *) (intptr_t) session);
}
