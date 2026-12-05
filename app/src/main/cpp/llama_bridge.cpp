#include <android/log.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <mutex>
#include <sstream>
#include <string>
#include <vector>

#include "chat.h"
#include "common.h"
#include "json.h"
#include "llama.h"
#include "sampling.h"

#define LOG_TAG "EdgeBridgeLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct LlamaModelHolder {
    llama_model * model = nullptr;
    common_chat_templates_ptr chat_templates;
    int32_t n_ctx = 4096;
    int32_t n_threads = 4;
    std::atomic<bool> cancelled{false};
    std::mutex infer_mutex;
};

std::once_flag g_backend_init_once;

void ensure_backend_initialized() {
    std::call_once(g_backend_init_once, []() {
        llama_backend_init();
        LOGI("llama_backend_init() completed.");
    });
}

bool is_valid_utf8(const char * str) {
    if (!str) return true;
    const auto * bytes = reinterpret_cast<const unsigned char *>(str);
    while (*bytes != 0x00) {
        int num = 0;
        if ((*bytes & 0x80) == 0x00) num = 1;
        else if ((*bytes & 0xE0) == 0xC0) num = 2;
        else if ((*bytes & 0xF0) == 0xE0) num = 3;
        else if ((*bytes & 0xF8) == 0xF0) num = 4;
        else return false;
        bytes++;
        for (int i = 1; i < num; ++i) {
            if ((*bytes & 0xC0) != 0x80) return false;
            bytes++;
        }
    }
    return true;
}

std::string build_prompt_from_json(
    const LlamaModelHolder * holder,
    const std::string & messages_json_str
) {
    std::vector<common_chat_msg> msgs;
    try {
        common_json parsed = common_json::parse(messages_json_str);
        if (parsed.is_array()) {
            msgs = common_chat_msgs_parse_oaicompat(parsed);
        }
    } catch (const std::exception & ex) {
        LOGE("Failed parsing promptJson: %s", ex.what());
    }

    if (msgs.empty()) {
        common_chat_msg fallback;
        fallback.role = "user";
        fallback.content = messages_json_str;
        msgs.push_back(fallback);
    }

    if (holder->chat_templates && common_chat_templates_was_explicit(holder->chat_templates.get())) {
        common_chat_templates_inputs inputs;
        inputs.messages = std::move(msgs);
        inputs.add_generation_prompt = true;
        inputs.use_jinja = true;
        inputs.enable_thinking = true;
        auto chat_params = common_chat_templates_apply(holder->chat_templates.get(), inputs);
        return chat_params.prompt.str();
    }

    std::ostringstream oss;
    for (const auto & m : msgs) {
        oss << m.role << ": " << m.content << "\n";
    }
    oss << "assistant: ";
    return oss.str();
}

void emit_error(JNIEnv * env, jobject callback, const std::string & message) {
    jclass cls = env->GetObjectClass(callback);
    jmethodID onError = env->GetMethodID(cls, "onError", "(Ljava/lang/String;)V");
    if (onError) {
        jstring msg = env->NewStringUTF(message.c_str());
        env->CallVoidMethod(callback, onError, msg);
        env->DeleteLocalRef(msg);
    }
}

void emit_completed(
    JNIEnv * env,
    jobject callback,
    jint prompt_tokens,
    jint completion_tokens,
    const char * finish_reason
) {
    jclass cls = env->GetObjectClass(callback);
    jmethodID onCompleted = env->GetMethodID(cls, "onCompleted", "(IILjava/lang/String;)V");
    if (onCompleted) {
        jstring reason = env->NewStringUTF(finish_reason);
        env->CallVoidMethod(callback, onCompleted, prompt_tokens, completion_tokens, reason);
        env->DeleteLocalRef(reason);
    }
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_edgebridge_ai_engine_llamacpp_LlamaNativeBridge_nativeLoadModel(
    JNIEnv * env,
    jobject /* thiz */,
    jstring j_model_path,
    jint context_length,
    jint threads,
    jint gpu_layers
) {
    ensure_backend_initialized();

    const char * model_path = env->GetStringUTFChars(j_model_path, nullptr);
    if (!model_path) return 0L;

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = gpu_layers > 0 ? gpu_layers : 0;

    llama_model * model = llama_model_load_from_file(model_path, mparams);
    env->ReleaseStringUTFChars(j_model_path, model_path);

    if (!model) {
        LOGE("llama_model_load_from_file returned null");
        return 0L;
    }

    auto * holder = new LlamaModelHolder();
    holder->model = model;
    holder->chat_templates = common_chat_templates_init(model, "");
    const int32_t trained_ctx = llama_model_n_ctx_train(model);
    holder->n_ctx = context_length > 0 ? context_length : (trained_ctx > 0 ? std::min(trained_ctx, 8192) : 4096);
    holder->n_threads = std::max(1, std::min(16, (int) threads));

    LOGI("Loaded GGUF model: n_ctx=%d, threads=%d, gpu_layers=%d", holder->n_ctx, holder->n_threads, mparams.n_gpu_layers);
    return reinterpret_cast<jlong>(holder);
}

JNIEXPORT void JNICALL
Java_com_edgebridge_ai_engine_llamacpp_LlamaNativeBridge_nativeFreeModel(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle
) {
    if (handle == 0L) return;
    auto * holder = reinterpret_cast<LlamaModelHolder *>(handle);
    holder->cancelled.store(true);
    std::lock_guard<std::mutex> lock(holder->infer_mutex);
    holder->chat_templates.reset();
    if (holder->model) {
        llama_model_free(holder->model);
        holder->model = nullptr;
    }
    delete holder;
}

JNIEXPORT void JNICALL
Java_com_edgebridge_ai_engine_llamacpp_LlamaNativeBridge_nativeGenerateChat(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handle,
    jstring j_prompt_json,
    jfloat temperature,
    jfloat top_p,
    jint top_k,
    jint max_tokens,
    jint seed,
    jobject callback
) {
    if (handle == 0L) {
        emit_error(env, callback, "Model handle is null.");
        return;
    }
    auto * holder = reinterpret_cast<LlamaModelHolder *>(handle);
    std::lock_guard<std::mutex> lock(holder->infer_mutex);
    holder->cancelled.store(false);

    const char * prompt_raw = env->GetStringUTFChars(j_prompt_json, nullptr);
    std::string prompt_json_str(prompt_raw ? prompt_raw : "[]");
    if (prompt_raw) env->ReleaseStringUTFChars(j_prompt_json, prompt_raw);

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = (uint32_t) holder->n_ctx;
    ctx_params.n_batch = 512;
    ctx_params.n_ubatch = 512;
    ctx_params.n_threads = holder->n_threads;
    ctx_params.n_threads_batch = holder->n_threads;

    llama_context * ctx = llama_init_from_model(holder->model, ctx_params);
    if (!ctx) {
        emit_error(env, callback, "llama_init_from_model failed.");
        return;
    }

    const std::string formatted_prompt = build_prompt_from_json(holder, prompt_json_str);
    auto prompt_tokens = common_tokenize(ctx, formatted_prompt, true, true);
    const int32_t max_prompt = holder->n_ctx - 16;
    if ((int32_t) prompt_tokens.size() > max_prompt && max_prompt > 0) {
        prompt_tokens.erase(prompt_tokens.begin(), prompt_tokens.end() - max_prompt);
    }

    common_batch batch(ctx);
    const int32_t batch_size = 512;
    for (int32_t i = 0; i < (int32_t) prompt_tokens.size(); i += batch_size) {
        if (holder->cancelled.load()) {
            llama_free(ctx);
            emit_completed(env, callback, (jint) prompt_tokens.size(), 0, "stop");
            return;
        }
        const int32_t chunk = std::min((int32_t) prompt_tokens.size() - i, batch_size);
        batch.clear();
        for (int32_t j = 0; j < chunk; ++j) {
            const bool want_logit = (i + j == (int32_t) prompt_tokens.size() - 1);
            batch.add(prompt_tokens[i + j], i + j, 0, want_logit);
        }
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            llama_free(ctx);
            emit_error(env, callback, "llama_process failed during prompt prefill.");
            return;
        }
    }

    common_params_sampling sparams;
    sparams.temp = temperature;
    sparams.top_p = top_p;
    sparams.top_k = top_k > 0 ? top_k : 40;
    sparams.seed = seed != 0 ? (uint32_t) seed : LLAMA_DEFAULT_SEED;
    common_sampler * sampler = common_sampler_init(holder->model, sparams);

    jclass cb_cls = env->GetObjectClass(callback);
    jmethodID on_token = env->GetMethodID(cb_cls, "onToken", "(Ljava/lang/String;)V");

    const llama_vocab * vocab = llama_model_get_vocab(holder->model);
    const int32_t budget = std::min(
        max_tokens > 0 ? (int32_t) max_tokens : 2048,
        std::max(1, holder->n_ctx - (int32_t) prompt_tokens.size() - 1)
    );

    int32_t pos = (int32_t) prompt_tokens.size();
    int32_t generated = 0;
    std::string utf8_pending;
    const char * finish_reason = "stop";

    for (int32_t step = 0; step < budget; ++step) {
        if (holder->cancelled.load()) {
            break;
        }

        const llama_token tok = common_sampler_sample(sampler, ctx, -1);
        common_sampler_accept(sampler, tok, true);

        if (llama_vocab_is_eog(vocab, tok)) {
            finish_reason = "stop";
            break;
        }

        utf8_pending += common_token_to_piece(ctx, tok);
        if (is_valid_utf8(utf8_pending.c_str()) && on_token) {
            jstring piece = env->NewStringUTF(utf8_pending.c_str());
            env->CallVoidMethod(callback, on_token, piece);
            env->DeleteLocalRef(piece);
            utf8_pending.clear();
        }

        batch.clear();
        batch.add(tok, pos, 0, true);
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) {
            common_sampler_free(sampler);
            llama_free(ctx);
            emit_error(env, callback, "llama_process failed during token decode.");
            return;
        }
        pos++;
        generated++;
        if (step + 1 >= budget) {
            finish_reason = "length";
        }
    }

    common_sampler_free(sampler);
    llama_free(ctx);
    emit_completed(env, callback, (jint) prompt_tokens.size(), (jint) generated, finish_reason);
}

JNIEXPORT void JNICALL
Java_com_edgebridge_ai_engine_llamacpp_LlamaNativeBridge_nativeCancel(
    JNIEnv * /* env */,
    jobject /* thiz */,
    jlong handle
) {
    if (handle == 0L) return;
    auto * holder = reinterpret_cast<LlamaModelHolder *>(handle);
    holder->cancelled.store(true);
}

JNIEXPORT jfloatArray JNICALL
Java_com_edgebridge_ai_engine_llamacpp_LlamaNativeBridge_nativeComputeEmbedding(
    JNIEnv * env,
    jobject /* thiz */,
    jlong handle,
    jstring j_text,
    jboolean normalize
) {
    if (handle == 0L) return env->NewFloatArray(0);
    auto * holder = reinterpret_cast<LlamaModelHolder *>(handle);
    std::lock_guard<std::mutex> lock(holder->infer_mutex);

    const char * raw_text = env->GetStringUTFChars(j_text, nullptr);
    std::string text(raw_text ? raw_text : "");
    if (raw_text) env->ReleaseStringUTFChars(j_text, raw_text);

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = (uint32_t) holder->n_ctx;
    ctx_params.n_batch = 512;
    ctx_params.n_ubatch = 512;
    ctx_params.n_threads = holder->n_threads;
    ctx_params.n_threads_batch = holder->n_threads;
    ctx_params.embeddings = true;

    llama_context * ctx = llama_init_from_model(holder->model, ctx_params);
    if (!ctx) return env->NewFloatArray(0);

    auto tokens = common_tokenize(ctx, text, true, true);
    const int32_t max_len = std::min((int32_t) tokens.size(), std::min((int32_t) 512, holder->n_ctx));
    common_batch batch(ctx);
    for (int32_t i = 0; i < max_len; ++i) {
        batch.add(tokens[i], i, 0, i == max_len - 1);
    }

    const enum llama_process_type ptype =
        llama_model_has_decoder(holder->model) ? LLAMA_PROCESS_TYPE_DECODE : LLAMA_PROCESS_TYPE_ENCODE;

    if (llama_process(ctx, ptype, batch.get()) != 0) {
        llama_free(ctx);
        return env->NewFloatArray(0);
    }

    const int32_t n_embd = llama_model_n_embd(holder->model);
    float * raw_emb = llama_get_embeddings_seq(ctx, 0);
    if (!raw_emb) {
        raw_emb = llama_get_embeddings_ith(ctx, -1);
    }
    if (!raw_emb || n_embd <= 0) {
        llama_free(ctx);
        return env->NewFloatArray(0);
    }

    std::vector<float> vec(raw_emb, raw_emb + n_embd);
    if (normalize) {
        double sum_sq = 0.0;
        for (float v : vec) sum_sq += (double) v * (double) v;
        const float norm = (float) std::sqrt(sum_sq);
        if (norm > 1e-12f) {
            for (float & v : vec) v /= norm;
        }
    }

    llama_free(ctx);

    jfloatArray out = env->NewFloatArray(n_embd);
    if (out) {
        env->SetFloatArrayRegion(out, 0, n_embd, vec.data());
    }
    return out;
}

} // extern "C"
