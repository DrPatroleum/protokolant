// Most JNI do llama.cpp: wczytanie modelu GGUF, liczenie tokenów i generowanie
// odpowiedzi na parę (instrukcja systemowa, wiadomość użytkownika).
// Tekst przechodzi jako bajty UTF-8, żeby polskie znaki i emoji nie psuły się w JNI.

#include <jni.h>
#include <algorithm>
#include <atomic>
#include <cstring>
#include <string>
#include <vector>

#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "ProtokolantLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#include <cstdio>
#define LOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#define LOGE(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

#if defined(__clang__) || defined(__GNUC__)
#pragma GCC diagnostic ignored "-Wdeprecated-declarations"
#endif

namespace {

struct Handle {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    int n_ctx = 0;
    int n_batch = 512;
    std::atomic<bool> abort{false};
};

std::atomic<bool> g_backendReady{false};

void logCallback(ggml_log_level level, const char *text, void *) {
    if (level < GGML_LOG_LEVEL_WARN || text == nullptr) return;
#ifdef __ANDROID__
    __android_log_print(level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, LOG_TAG, "%s", text);
#else
    fprintf(stderr, "%s", text);
#endif
}

std::string bytesToString(JNIEnv *env, jbyteArray arr) {
    if (arr == nullptr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string out(static_cast<size_t>(n), '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

jbyteArray stringToBytes(JNIEnv *env, const std::string &s) {
    jbyteArray arr = env->NewByteArray(static_cast<jsize>(s.size()));
    if (!s.empty()) env->SetByteArrayRegion(arr, 0, static_cast<jsize>(s.size()), reinterpret_cast<const jbyte *>(s.data()));
    return arr;
}

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool addSpecial, bool parseSpecial) {
    int n = -llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), nullptr, 0, addSpecial, parseSpecial);
    if (n <= 0) n = static_cast<int>(text.size()) + 8;
    std::vector<llama_token> tokens(static_cast<size_t>(n));
    int got = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), n, addSpecial, parseSpecial);
    if (got < 0) {
        tokens.resize(static_cast<size_t>(-got));
        got = llama_tokenize(vocab, text.c_str(), static_cast<int32_t>(text.size()), tokens.data(), -got, addSpecial, parseSpecial);
    }
    tokens.resize(static_cast<size_t>(std::max(got, 0)));
    return tokens;
}

std::string tokenPiece(const llama_vocab *vocab, llama_token token) {
    char buf[256];
    int n = llama_token_to_piece(vocab, token, buf, sizeof(buf), 0, false);
    if (n >= 0) return std::string(buf, static_cast<size_t>(n));
    std::string big(static_cast<size_t>(-n), '\0');
    n = llama_token_to_piece(vocab, token, &big[0], -n, 0, false);
    big.resize(static_cast<size_t>(std::max(n, 0)));
    return big;
}

// Szablon czatu zapisany w modelu; jeśli llama.cpp go nie rozpozna, używamy ChatML,
// z którego korzystają modele Bielik v3.
std::string formatPrompt(const llama_model *model, const std::string &system, const std::string &user) {
    llama_chat_message msgs[2] = {{"system", system.c_str()}, {"user", user.c_str()}};
    const char *tmpl = llama_model_chat_template(model, nullptr);
    if (tmpl != nullptr) {
        std::vector<char> buf(system.size() + user.size() + 1024);
        int n = llama_chat_apply_template(tmpl, msgs, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        if (n > static_cast<int>(buf.size())) {
            buf.resize(static_cast<size_t>(n) + 16);
            n = llama_chat_apply_template(tmpl, msgs, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        }
        if (n > 0) return std::string(buf.data(), static_cast<size_t>(n));
        LOGI("Nieznany szablon czatu, używam ChatML");
    }
    return "<|im_start|>system\n" + system + "<|im_end|>\n<|im_start|>user\n" + user +
           "<|im_end|>\n<|im_start|>assistant\n";
}

bool abortCallback(void *user) {
    auto *h = static_cast<Handle *>(user);
    return h != nullptr && h->abort.load();
}

// Liczba pełnych znaków UTF-8 na początku bufora (resztę zostawiamy na kolejny token).
size_t completeUtf8Prefix(const std::string &s) {
    size_t i = 0, last = 0;
    while (i < s.size()) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        size_t len = 1;
        if (c >= 0xF0) len = 4; else if (c >= 0xE0) len = 3; else if (c >= 0xC0) len = 2;
        if (i + len > s.size()) break;
        i += len;
        last = i;
    }
    return last;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_pl_drpatroleum_protokolant_llama_LlamaNative_load(JNIEnv *env, jobject, jstring jpath, jint nCtx, jint threads) {
    if (!g_backendReady.exchange(true)) {
        llama_log_set(logCallback, nullptr);
        llama_backend_init();
    }
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(path, mparams);
    env->ReleaseStringUTFChars(jpath, path);
    if (model == nullptr) {
        LOGE("Nie udało się wczytać modelu językowego");
        return 0;
    }

    auto *h = new Handle();
    h->model = model;
    h->vocab = llama_model_get_vocab(model);
    const int trained = llama_model_n_ctx_train(model);
    h->n_ctx = std::min(static_cast<int>(nCtx), trained > 0 ? trained : static_cast<int>(nCtx));

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(h->n_ctx);
    cparams.n_batch = static_cast<uint32_t>(h->n_batch);
    cparams.n_ubatch = static_cast<uint32_t>(h->n_batch);
    cparams.n_threads = threads > 0 ? threads : 4;
    cparams.n_threads_batch = cparams.n_threads;
    cparams.abort_callback = abortCallback;
    cparams.abort_callback_data = h;
    h->ctx = llama_init_from_model(model, cparams);
    if (h->ctx == nullptr) {
        LOGE("Nie udało się utworzyć kontekstu");
        llama_model_free(model);
        delete h;
        return 0;
    }
    h->n_ctx = static_cast<int>(llama_n_ctx(h->ctx));
    LOGI("Model wczytany, kontekst %d tokenów, wątki %d", h->n_ctx, cparams.n_threads);
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT void JNICALL
Java_pl_drpatroleum_protokolant_llama_LlamaNative_free(JNIEnv *, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h == nullptr) return;
    if (h->ctx) llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

JNIEXPORT void JNICALL
Java_pl_drpatroleum_protokolant_llama_LlamaNative_abort(JNIEnv *, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h) h->abort.store(true);
}

JNIEXPORT jint JNICALL
Java_pl_drpatroleum_protokolant_llama_LlamaNative_contextSize(JNIEnv *, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    return h ? h->n_ctx : 0;
}

JNIEXPORT jint JNICALL
Java_pl_drpatroleum_protokolant_llama_LlamaNative_countTokens(JNIEnv *env, jobject, jlong ptr, jbyteArray jtext) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h == nullptr) return 0;
    return static_cast<jint>(tokenize(h->vocab, bytesToString(env, jtext), false, false).size());
}

// Zwraca wygenerowany tekst (UTF-8) albo null przy błędzie. listener.onToken(n) jest wołany
// co kilka tokenów; jeśli zwróci false, generowanie się kończy.
JNIEXPORT jbyteArray JNICALL
Java_pl_drpatroleum_protokolant_llama_LlamaNative_generate(
        JNIEnv *env, jobject, jlong ptr, jbyteArray jsystem, jbyteArray juser, jint maxTokens,
        jfloat temperature, jfloat repeatPenalty, jobject listener) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (h == nullptr) return nullptr;
    h->abort.store(false);

    const std::string prompt = formatPrompt(h->model, bytesToString(env, jsystem), bytesToString(env, juser));
    std::vector<llama_token> tokens = tokenize(h->vocab, prompt, true, true);
    const int promptLen = static_cast<int>(tokens.size());
    if (promptLen + 16 >= h->n_ctx) {
        LOGE("Polecenie za długie: %d tokenów przy kontekście %d", promptLen, h->n_ctx);
        return nullptr;
    }
    const int budget = std::min(static_cast<int>(maxTokens), h->n_ctx - promptLen - 4);

    jmethodID onToken = nullptr;
    if (listener != nullptr) {
        jclass cls = env->GetObjectClass(listener);
        onToken = env->GetMethodID(cls, "onToken", "(I)Z");
        env->DeleteLocalRef(cls);
    }

    llama_memory_clear(llama_get_memory(h->ctx), true);

    for (int i = 0; i < promptLen; i += h->n_batch) {
        const int n = std::min(h->n_batch, promptLen - i);
        if (llama_decode(h->ctx, llama_batch_get_one(tokens.data() + i, n)) != 0) {
            LOGE("Błąd przetwarzania polecenia");
            return nullptr;
        }
        if (h->abort.load()) return nullptr;
        if (onToken != nullptr) {
            // Ujemna liczba = postęp czytania polecenia (ile tokenów przeczytano).
            const jboolean go = env->CallBooleanMethod(listener, onToken, static_cast<jint>(-(i + n)));
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (!go) return nullptr;
        }
    }

    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    llama_sampler *smpl = llama_sampler_chain_init(sp);
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(h->vocab), 256, repeatPenalty, 0.0f, 0.0f));
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_min_p(0.05f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    std::string out;
    std::string pending;
    int generated = 0;
    bool ok = true;
    while (generated < budget) {
        if (h->abort.load()) { ok = false; break; }
        llama_token tok = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(h->vocab, tok)) break;
        pending += tokenPiece(h->vocab, tok);
        const size_t full = completeUtf8Prefix(pending);
        if (full > 0) {
            out.append(pending, 0, full);
            pending.erase(0, full);
        }
        generated++;
        if (onToken != nullptr && generated % 8 == 0) {
            const jboolean go = env->CallBooleanMethod(listener, onToken, static_cast<jint>(generated));
            if (env->ExceptionCheck()) env->ExceptionClear();
            if (!go) break;
        }
        if (llama_decode(h->ctx, llama_batch_get_one(&tok, 1)) != 0) {
            LOGE("Błąd generowania");
            ok = false;
            break;
        }
    }
    out += pending;
    llama_sampler_free(smpl);
    if (!ok && h->abort.load()) return nullptr;
    return stringToBytes(env, out);
}

} // extern "C"
