#include <jni.h>
#include <string>
#include "whisper.h"

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_example_thaisubs_Whisper_nativeLoad(JNIEnv *env, jobject, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    struct whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    struct whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT jbyteArray JNICALL
Java_com_example_thaisubs_Whisper_nativeRun(JNIEnv *env, jobject, jlong ctxPtr,
                                            jfloatArray audio, jint threads) {
    struct whisper_context *ctx = reinterpret_cast<struct whisper_context *>(ctxPtr);
    jsize n = env->GetArrayLength(audio);
    jfloat *data = env->GetFloatArrayElements(audio, nullptr);

    struct whisper_full_params wp = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wp.language = "th";
    wp.translate = false;
    wp.detect_language = false;
    wp.n_threads = threads;
    wp.no_context = true;
    wp.single_segment = true;
    wp.no_timestamps = true;
    wp.print_progress = false;
    wp.print_realtime = false;
    wp.print_special = false;
    wp.print_timestamps = false;
    wp.audio_ctx = 400;

    int rc = whisper_full(ctx, wp, data, n);
    env->ReleaseFloatArrayElements(audio, data, JNI_ABORT);

    std::string out;
    if (rc == 0) {
        int segs = whisper_full_n_segments(ctx);
        for (int i = 0; i < segs; i++) {
            const char *t = whisper_full_get_segment_text(ctx, i);
            if (t) out += t;
        }
    }
    jbyteArray res = env->NewByteArray(static_cast<jsize>(out.size()));
    env->SetByteArrayRegion(res, 0, static_cast<jsize>(out.size()),
                            reinterpret_cast<const jbyte *>(out.data()));
    return res;
}

JNIEXPORT void JNICALL
Java_com_example_thaisubs_Whisper_nativeFree(JNIEnv *, jobject, jlong ctxPtr) {
    if (ctxPtr != 0) whisper_free(reinterpret_cast<struct whisper_context *>(ctxPtr));
}

}
