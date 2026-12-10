#include <jni.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>

#if defined(ZIGS_SOL_PROVER_BRIDGE)
extern char *zigs_sol_prover_call(const char *method, const char *args);
extern void zigs_sol_prover_free(char *result);
#define JNI_DISPATCH Java_app_zigs_android_PrivateSolanaProverEngine_dispatch
#define ENGINE_CALL zigs_sol_prover_call
#define ENGINE_FREE zigs_sol_prover_free
#elif defined(ZIGS_SOL_SCAN_BRIDGE)
extern char *zigs_sol_scan_call(const char *method, const char *args);
extern void zigs_sol_scan_free(char *result);
#define JNI_DISPATCH Java_app_zigs_android_PrivateSolanaScanEngine_dispatch
#define ENGINE_CALL zigs_sol_scan_call
#define ENGINE_FREE zigs_sol_scan_free
#elif defined(ZIGS_SOL_BRIDGE)
extern char *zigs_sol_call(const char *method, const char *args);
extern void zigs_sol_free(char *result);
#define JNI_DISPATCH Java_app_zigs_android_SolanaEngine_dispatch
#define ENGINE_CALL zigs_sol_call
#define ENGINE_FREE zigs_sol_free
#else
#include "zigs_core.h"
#define JNI_DISPATCH Java_app_zigs_android_RustEngine_dispatch
#define ENGINE_CALL zf_call
#define ENGINE_FREE zf_free
#endif

static void raise(JNIEnv *env, const char *type, const char *message) {
    jclass exception = (*env)->FindClass(env, type);
    if (exception != NULL) {
        (*env)->ThrowNew(env, exception, message);
    }
}

static char *utf8_copy(JNIEnv *env, jbyteArray input) {
    jsize length = (*env)->GetArrayLength(env, input);
    char *bytes = calloc((size_t)length + 1, 1);
    if (bytes == NULL) {
        raise(env, "java/lang/OutOfMemoryError", "Could not allocate engine input");
        return NULL;
    }
    (*env)->GetByteArrayRegion(env, input, 0, length, (jbyte *)bytes);
    if ((*env)->ExceptionCheck(env)) {
        free(bytes);
        return NULL;
    }
    if (memchr(bytes, 0, (size_t)length) != NULL) {
        free(bytes);
        raise(env, "java/lang/IllegalArgumentException", "Invalid engine input");
        return NULL;
    }
    return bytes;
}

JNIEXPORT jbyteArray JNICALL JNI_DISPATCH(
    JNIEnv *env, jobject engine, jbyteArray method, jbyteArray arguments) {
    (void)engine;
    char *name = utf8_copy(env, method);
    if (name == NULL) {
        return NULL;
    }
    char *args = utf8_copy(env, arguments);
    if (args == NULL) {
        free(name);
        return NULL;
    }

    char *result = ENGINE_CALL(name, args);
    free(args);
    free(name);
    if (result == NULL) {
        raise(env, "java/lang/IllegalStateException", "The wallet engine returned no result");
        return NULL;
    }

    size_t length = strlen(result);
    jbyteArray output = NULL;
    if (length <= INT_MAX) {
        output = (*env)->NewByteArray(env, (jsize)length);
        if (output != NULL) {
            (*env)->SetByteArrayRegion(env, output, 0, (jsize)length, (const jbyte *)result);
        }
    } else {
        raise(env, "java/lang/IllegalStateException", "The wallet engine response is too large");
    }
    ENGINE_FREE(result);
    return output;
}
