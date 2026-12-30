// JNI bridge between LlamaBridge.kt and llama.cpp. Calls for one handle are serialised by the Kotlin side;
// only nativeAbort may arrive from another thread.
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <exception>
#include <string>
#include <vector>

#include "chat.h"
#include "ggml-backend.h"
#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_ERROR(text) __android_log_print(ANDROID_LOG_WARN, "llama", "%s", text)
#else
#include <cstdio>
#define LOG_ERROR(text) fputs(text, stderr)
#endif

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    llama_batch_ext * batch = nullptr;
    common_chat_templates_ptr templates;  // the chat format stored in the model file
    std::vector<llama_token> cached;  // tokens whose state is in the context memory
    std::atomic<bool> abort{false};

    ~Session() {
        if (batch) llama_batch_ext_free(batch);
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

void raise(JNIEnv * env, const char * message) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message);
}

std::string utf8(JNIEnv * env, jbyteArray bytes) {
    std::string s(env->GetArrayLength(bytes), '\0');
    env->GetByteArrayRegion(bytes, 0, (jsize) s.size(), reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

// Length of the longest prefix that does not end inside a multi-byte character.
size_t complete_utf8(const std::string & s) {
    size_t i = s.size();
    for (int back = 0; i > 0 && back < 4; back++) {
        const unsigned char c = s[--i];
        if ((c & 0xC0) == 0x80) continue;
        const size_t need = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 1;
        return i + need <= s.size() ? s.size() : i;
    }
    return s.size();
}

struct Turn { std::string role, content; };

void tokenize(const llama_vocab * vocab, const std::string & text, bool first, bool special, std::vector<llama_token> & out) {
    const int32_t n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, first, special);
    if (n <= 0) return;
    const size_t at = out.size();
    out.resize(at + n);
    llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), out.data() + at, n, first, special);
}

// Renders the conversation in the model's own format. Control tokens are recognised only in the template's text, so a
// message or a web page that contains them cannot pose as another speaker.
void render(const Session * s, const std::vector<Turn> & turns, std::vector<llama_token> & out) {
    const llama_vocab * vocab = llama_model_get_vocab(s->model);
    out.clear();
    if (s->templates) {
        try {
            common_chat_templates_inputs in;
            for (const auto & t : turns) {
                common_chat_msg m;
                m.role = t.role;
                m.content = t.content;
                in.messages.push_back(std::move(m));
            }
            in.enable_thinking = false;  // small models on a phone answer sooner and more reliably without it
            in.force_pure_content = true;
            const common_chat_params r = common_chat_templates_apply(s->templates.get(), in);
            for (const auto & part : r.prompt.parts) {
                std::vector<llama_token> tokens;
                tokenize(vocab, part.text, out.empty(), !part.is_input(), tokens);
                // Many templates write the start token themselves.
                if (out.empty() && tokens.size() > 1 && tokens[0] == llama_vocab_bos(vocab) && tokens[1] == tokens[0]) tokens.erase(tokens.begin());
                out.insert(out.end(), tokens.begin(), tokens.end());
            }
            if (!out.empty()) return;
        } catch (const std::exception & e) {
            LOG_ERROR(e.what());
        }
        out.clear();
    }
    // No usable template: ChatML is the most widely understood format.
    for (const auto & t : turns) {
        tokenize(vocab, "<|im_start|>" + t.role + "\n", out.empty(), true, out);
        tokenize(vocab, t.content, false, false, out);
        tokenize(vocab, "<|im_end|>\n", false, true, out);
    }
    tokenize(vocab, "<|im_start|>assistant\n", false, true, out);
}

// Appends tokens to the context memory; logits are produced for the last one only.
int decode(Session * s, const llama_token * tokens, int32_t n, bool last) {
    llama_batch_ext_clear(s->batch);
    for (int32_t i = 0; i < n; i++) {
        const int32_t at = llama_batch_ext_add_token(s->batch, 0, tokens[i]);
        if (at < 0) return -1;
        const llama_pos pos = (llama_pos) s->cached.size() + i;
        llama_batch_ext_set_pos(s->batch, at, &pos);
        if (last && i == n - 1) llama_batch_ext_set_output_logits(s->batch, at, true);
    }
    const int result = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch);
    if (result == 0) s->cached.insert(s->cached.end(), tokens, tokens + n);
    return result;
}

void forget(Session * s) {
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached.clear();
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_com_sultan_aiaagent_llama_LlamaBridge_nativeInit(JNIEnv * env, jobject, jbyteArray backend_dir) {
    llama_log_set([](ggml_log_level level, const char * text, void *) {
        if (level == GGML_LOG_LEVEL_ERROR) LOG_ERROR(text);
    }, nullptr);
    // With GGML_BACKEND_DL the CPU backend best suited to this processor is chosen from the library folder.
    const std::string dir = utf8(env, backend_dir);
    if (ggml_backend_dev_count() == 0 && !dir.empty()) ggml_backend_load_all_from_path(dir.c_str());
    llama_backend_init();
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_sultan_aiaagent_llama_LlamaBridge_nativeLoad(JNIEnv * env, jobject, jbyteArray path, jint n_ctx, jint n_threads) {
    if (ggml_backend_dev_count() == 0) { raise(env, "No inference backend is available for this processor"); return 0; }
    auto * s = new Session();
    s->model = llama_model_load_from_file(utf8(env, path).c_str(), llama_model_default_params());
    if (!s->model) { delete s; raise(env, "The model could not be loaded. It may be damaged or of an unsupported type."); return 0; }

    llama_context_params p = llama_context_default_params();
    const int32_t trained = llama_model_n_ctx_train(s->model);
    p.n_ctx = trained > 0 ? std::min(n_ctx, trained) : n_ctx;
    p.n_batch = 512;
    p.n_ubatch = 512;
    p.n_threads = n_threads;
    p.n_threads_batch = n_threads;
    p.abort_callback = [](void * data) { return static_cast<Session *>(data)->abort.load(); };
    p.abort_callback_data = s;
    s->ctx = llama_init_from_model(s->model, p);
    if (s->ctx) s->batch = llama_batch_ext_init(s->ctx);
    if (!s->batch) { delete s; raise(env, "Not enough memory for this model and context size"); return 0; }
    try {
        if (llama_model_chat_template(s->model, nullptr)) s->templates = common_chat_templates_init(s->model, "");
    } catch (const std::exception & e) {
        LOG_ERROR(e.what());
    }
    return reinterpret_cast<jlong>(s);
}

// Returns {prompt tokens, generated tokens, truncated, reused prompt tokens, prompt microseconds, generation microseconds}.
extern "C" JNIEXPORT jlongArray JNICALL
Java_com_sultan_aiaagent_llama_LlamaBridge_nativeGenerate(JNIEnv * env, jobject, jlong handle, jobjectArray roles, jobjectArray contents,
        jint max_tokens, jfloat temperature, jfloat top_p, jobject sink) {
    auto * s = reinterpret_cast<Session *>(handle);
    s->abort = false;
    const jmethodID on_token = env->GetMethodID(env->GetObjectClass(sink), "onToken", "([B)V");
    if (!on_token) return nullptr;
    const llama_vocab * vocab = llama_model_get_vocab(s->model);
    const int32_t n_ctx = (int32_t) llama_n_ctx(s->ctx);

    std::vector<Turn> turns;
    for (jsize i = 0; i < env->GetArrayLength(roles); i++) {
        auto role = (jbyteArray) env->GetObjectArrayElement(roles, i);
        auto content = (jbyteArray) env->GetObjectArrayElement(contents, i);
        turns.push_back({utf8(env, role), utf8(env, content)});
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
    }

    // Drop the oldest turns after the system message until prompt and answer fit.
    const int32_t reserve = std::min<int32_t>(max_tokens, n_ctx / 4);
    std::vector<llama_token> prompt;
    while (true) {
        render(s, turns, prompt);
        if ((int32_t) prompt.size() + reserve <= n_ctx) break;
        if (turns.size() <= 2) { raise(env, "The message is too long for this model's context size"); return nullptr; }
        turns.erase(turns.begin() + 1);
    }
    if (prompt.empty()) { raise(env, "The message is empty"); return nullptr; }

    // Keep the part of the previous prompt that is unchanged; at least one token must be evaluated.
    size_t keep = 0;
    while (keep < s->cached.size() && keep + 1 < prompt.size() && s->cached[keep] == prompt[keep]) keep++;
    if (keep < s->cached.size()) {
        if (keep > 0 && llama_memory_seq_rm(llama_get_memory(s->ctx), 0, (llama_pos) keep, -1)) s->cached.resize(keep);
        else { forget(s); keep = 0; }
    }

    const int64_t t0 = llama_time_us();
    for (size_t i = keep; i < prompt.size(); i += 512) {
        const int32_t n = (int32_t) std::min<size_t>(512, prompt.size() - i);
        const int r = decode(s, prompt.data() + i, n, i + n == prompt.size());
        if (r != 0) {
            forget(s);
            raise(env, s->abort ? "Stopped" : "The model failed while reading the prompt");
            return nullptr;
        }
    }
    const int64_t t1 = llama_time_us();

    llama_sampler * sampler = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(sampler, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(sampler, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(sampler, llama_sampler_init_top_p(top_p, 1));
        llama_sampler_chain_add(sampler, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(sampler, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    std::string pending;
    const auto emit = [&](size_t n) {
        if (n == 0) return;
        jbyteArray bytes = env->NewByteArray((jsize) n);
        if (!bytes) return;
        env->SetByteArrayRegion(bytes, 0, (jsize) n, reinterpret_cast<const jbyte *>(pending.data()));
        env->CallVoidMethod(sink, on_token, bytes);
        env->DeleteLocalRef(bytes);
        pending.erase(0, n);
    };

    int32_t generated = 0;
    bool truncated = true;
    const char * failure = nullptr;
    while (generated < max_tokens && (int32_t) s->cached.size() < n_ctx) {
        if (s->abort) { failure = "Stopped"; break; }
        const llama_token token = llama_sampler_sample(sampler, s->ctx, -1);
        if (llama_vocab_is_eog(vocab, token)) { truncated = false; break; }
        char piece[256];
        const int32_t n = llama_token_to_piece(vocab, token, piece, sizeof(piece), 0, false);
        if (n > 0) pending.append(piece, n);
        generated++;
        emit(complete_utf8(pending));
        if (env->ExceptionCheck()) break;
        if (decode(s, &token, 1, true) != 0) {
            failure = s->abort ? "Stopped" : "The model failed while generating";
            break;
        }
    }
    llama_sampler_free(sampler);
    if (failure) { forget(s); raise(env, failure); }
    if (env->ExceptionCheck()) return nullptr;
    emit(pending.size());
    if (env->ExceptionCheck()) return nullptr;

    const jlong stats[6] = {(jlong) prompt.size(), generated, truncated, (jlong) keep, t1 - t0, llama_time_us() - t1};
    jlongArray out = env->NewLongArray(6);
    if (out) env->SetLongArrayRegion(out, 0, 6, stats);
    return out;
}

extern "C" JNIEXPORT void JNICALL
Java_com_sultan_aiaagent_llama_LlamaBridge_nativeAbort(JNIEnv *, jobject, jlong handle) {
    reinterpret_cast<Session *>(handle)->abort = true;
}

extern "C" JNIEXPORT void JNICALL
Java_com_sultan_aiaagent_llama_LlamaBridge_nativeFree(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Session *>(handle);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_sultan_aiaagent_llama_LlamaBridge_nativeSystemInfo(JNIEnv * env, jobject) {
    std::string info;
    for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
        if (i) info += ", ";
        info += ggml_backend_dev_description(ggml_backend_dev_get(i));
    }
    return env->NewStringUTF((info.empty() ? std::string("none") : info).c_str());
}
