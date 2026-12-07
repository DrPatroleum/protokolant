// Most JNI do whisper.cpp: wczytanie modelu, transkrypcja próbek 16 kHz mono,
// odczyt segmentów, postęp i przerywanie.

#include <jni.h>
#include <atomic>
#include <cstring>
#include <string>
#include <vector>

#include "whisper.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "ProtokolantWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#define LOGE(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

namespace {

struct Handle {
    whisper_context *ctx = nullptr;
    std::atomic<bool> abort{false};
};

struct CallbackData {
    JNIEnv *env = nullptr;
    jobject listener = nullptr;
    jmethodID onProgress = nullptr;
    Handle *handle = nullptr;
    int last = -1;
};

std::string bytesToString(JNIEnv *env, jbyteArray arr) {
    if (arr == nullptr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

jbyteArray stringToBytes(JNIEnv *env, const char *s) {
    const size_t n = s ? strlen(s) : 0;
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(n));
    if (n > 0) env->SetByteArrayRegion(arr, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte *>(s));
    return arr;
}

void progressCallback(whisper_context *, whisper_state *, int progress, void *user) {
    auto *cb = static_cast<CallbackData *>(user);
    if (cb == nullptr || cb->listener == nullptr || progress == cb->last) return;
    cb->last = progress;
    cb->env->CallVoidMethod(cb->listener, cb->onProgress, static_cast<jint>(progress));
    if (cb->env->ExceptionCheck()) cb->env->ExceptionClear();
}

bool abortCallback(void *user) {
    auto *h = static_cast<Handle *>(user);
    return h != nullptr && h->abort.load();
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_init(JNIEnv *env, jobject, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(path, cparams);
    env->ReleaseStringUTFChars(jpath, path);
    if (ctx == nullptr) {
        LOGE("Nie udało się wczytać modelu whisper");
        return 0;
    }
    auto *h = new Handle();
    h->ctx = ctx;
    LOGI("%s", whisper_print_system_info());
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT void JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_free(JNIEnv *, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h == nullptr) return;
    if (h->ctx) whisper_free(h->ctx);
    delete h;
}

JNIEXPORT void JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_abort(JNIEnv *, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h) h->abort.store(true);
}

// Zwraca liczbę segmentów albo liczbę ujemną przy błędzie (-2 = przerwano).
JNIEXPORT jint JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_transcribe(
        JNIEnv *env, jobject, jlong ptr, jfloatArray jsamples, jstring jlang, jint threads,
        jint beamSize, jstring jvadPath, jbyteArray jprompt, jobject listener) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h == nullptr || h->ctx == nullptr) return -1;
    h->abort.store(false);

    const jsize n = env->GetArrayLength(jsamples);
    std::vector<float> samples(static_cast<size_t>(n));
    if (n > 0) env->GetFloatArrayRegion(jsamples, 0, n, samples.data());

    const char *lang = env->GetStringUTFChars(jlang, nullptr);
    std::string language(lang);
    env->ReleaseStringUTFChars(jlang, lang);

    std::string vadPath;
    if (jvadPath != nullptr) {
        const char *v = env->GetStringUTFChars(jvadPath, nullptr);
        vadPath = v;
        env->ReleaseStringUTFChars(jvadPath, v);
    }
    const std::string prompt = bytesToString(env, jprompt);

    const bool beam = beamSize > 1;
    whisper_full_params p = whisper_full_default_params(beam ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads > 0 ? threads : 4;
    p.language = language.c_str();
    p.detect_language = false;
    p.translate = false;
    p.no_timestamps = false;
    p.single_segment = false;
    p.print_special = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.suppress_nst = true;
    if (beam) {
        p.beam_search.beam_size = beamSize;
    } else {
        p.greedy.best_of = 5;
    }
    if (!prompt.empty()) p.initial_prompt = prompt.c_str();
    if (!vadPath.empty()) {
        p.vad = true;
        p.vad_model_path = vadPath.c_str();
        p.vad_params = whisper_vad_default_params();
    }

    CallbackData cb;
    cb.env = env;
    cb.listener = listener;
    cb.handle = h;
    if (listener != nullptr) {
        jclass cls = env->GetObjectClass(listener);
        cb.onProgress = env->GetMethodID(cls, "onProgress", "(I)V");
        env->DeleteLocalRef(cls);
        if (cb.onProgress != nullptr) {
            p.progress_callback = progressCallback;
            p.progress_callback_user_data = &cb;
        }
    }
    p.abort_callback = abortCallback;
    p.abort_callback_user_data = h;

    const int rc = whisper_full(h->ctx, p, samples.data(), static_cast<int>(samples.size()));
    if (h->abort.load()) return -2;
    if (rc != 0) {
        LOGE("whisper_full zwrócił %d", rc);
        return -1;
    }
    return whisper_full_n_segments(h->ctx);
}

JNIEXPORT jlong JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_segmentT0(JNIEnv *, jobject, jlong ptr, jint i) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    return h ? whisper_full_get_segment_t0(h->ctx, i) * 10 : 0; // setki sekundy -> ms
}

JNIEXPORT jlong JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_segmentT1(JNIEnv *, jobject, jlong ptr, jint i) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    return h ? whisper_full_get_segment_t1(h->ctx, i) * 10 : 0;
}

JNIEXPORT jfloat JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_segmentNoSpeech(JNIEnv *, jobject, jlong ptr, jint i) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    return h ? whisper_full_get_segment_no_speech_prob(h->ctx, i) : 0.0f;
}

JNIEXPORT jbyteArray JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_segmentText(JNIEnv *env, jobject, jlong ptr, jint i) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    return stringToBytes(env, h ? whisper_full_get_segment_text(h->ctx, i) : "");
}

JNIEXPORT jstring JNICALL
Java_pl_drpatroleum_protokolant_whisper_WhisperNative_systemInfo(JNIEnv *env, jobject) {
    return env->NewStringUTF(whisper_print_system_info());
}

} // extern "C"
