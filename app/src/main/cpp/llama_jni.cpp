#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define TAG "ZimuJunLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#if ZIMUJUN_HAS_LLAMA
#include "llama.h"

namespace {
std::mutex g_mutex;
std::atomic<bool> g_cancelled{false};
llama_model * g_model = nullptr;
llama_context * g_ctx = nullptr;
const llama_vocab * g_vocab = nullptr;
int32_t g_n_ctx = 512;
bool g_backend_initialized = false;

void release_locked() {
    if (g_ctx != nullptr) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_vocab = nullptr;
    if (g_backend_initialized) {
        llama_backend_free();
        g_backend_initialized = false;
    }
}

std::string format_prompt_with_template(const std::string & user_prompt) {
    if (g_model == nullptr) {
        return user_prompt;
    }
    const char * tmpl = llama_model_chat_template(g_model, nullptr);
    if (tmpl == nullptr || std::strlen(tmpl) == 0) {
        return user_prompt;
    }

    llama_chat_message msg{};
    msg.role = "user";
    msg.content = user_prompt.c_str();

    std::vector<char> buf(user_prompt.size() * 2 + 512);
    int32_t len = llama_chat_apply_template(tmpl, &msg, 1, true, buf.data(), static_cast<int32_t>(buf.size()));
    if (len > static_cast<int32_t>(buf.size())) {
        buf.resize(static_cast<size_t>(len) + 1);
        len = llama_chat_apply_template(tmpl, &msg, 1, true, buf.data(), static_cast<int32_t>(buf.size()));
    }
    if (len <= 0) {
        return user_prompt;
    }
    return std::string(buf.data(), static_cast<size_t>(len));
}

// 去除尾部不完整的 UTF-8 字节序列，确保 NewStringUTF 安全
void trim_incomplete_utf8_tail(std::string & s) {
    while (!s.empty()) {
        unsigned char c = static_cast<unsigned char>(s.back());
        if ((c & 0x80) == 0) {
            return; // 单字节 ASCII 完整
        }
        // 找到最后一个多字节起始字节
        size_t pos = s.size() - 1;
        size_t cont = 0;
        while (pos > 0 && (static_cast<unsigned char>(s[pos]) & 0xC0) == 0x80) {
            pos--;
            cont++;
        }
        unsigned char lead = static_cast<unsigned char>(s[pos]);
        size_t expected = 1;
        if ((lead & 0xE0) == 0xC0) expected = 2;
        else if ((lead & 0xF0) == 0xE0) expected = 3;
        else if ((lead & 0xF8) == 0xF0) expected = 4;
        if (cont + 1 < expected) {
            s.resize(pos);
        } else {
            return;
        }
    }
}
} // namespace
#endif

extern "C" JNIEXPORT jboolean JNICALL
Java_com_zimujun_app_pipeline_LlamaMtEngine_nativeLoad(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring model_path,
    jint n_threads,
    jint n_ctx
) {
#if ZIMUJUN_HAS_LLAMA
    if (model_path == nullptr) return JNI_FALSE;
    const char * path_cstr = env->GetStringUTFChars(model_path, nullptr);
    if (path_cstr == nullptr) return JNI_FALSE;
    std::string path(path_cstr);
    env->ReleaseStringUTFChars(model_path, path_cstr);

    std::lock_guard<std::mutex> lock(g_mutex);
    release_locked();
    g_cancelled.store(false);

    llama_backend_init();
    g_backend_initialized = true;

    llama_model_params mparams = llama_model_default_params();
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    mparams.n_gpu_layers = 0;

    g_model = llama_model_load_from_file(path.c_str(), mparams);
    if (g_model == nullptr) {
        LOGE("加载 GGUF 模型失败: %s", path.c_str());
        release_locked();
        return JNI_FALSE;
    }
    g_vocab = llama_model_get_vocab(g_model);

    g_n_ctx = n_ctx > 128 ? n_ctx : 512;
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(g_n_ctx);
    cparams.n_batch = static_cast<uint32_t>(g_n_ctx);
    cparams.n_threads = n_threads > 0 ? n_threads : 4;
    cparams.n_threads_batch = cparams.n_threads;

    g_ctx = llama_init_from_model(g_model, cparams);
    if (g_ctx == nullptr) {
        LOGE("创建 llama_context 失败");
        release_locked();
        return JNI_FALSE;
    }

    LOGI("HY-MT 模型加载成功: %s (threads=%d, n_ctx=%d)", path.c_str(), cparams.n_threads, g_n_ctx);
    return JNI_TRUE;
#else
    (void) env;
    (void) model_path;
    (void) n_threads;
    (void) n_ctx;
    LOGE("当前构建未包含 llama.cpp 源码（ZIMUJUN_HAS_LLAMA=0）");
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_zimujun_app_pipeline_LlamaMtEngine_nativeTranslate(
    JNIEnv * env,
    jobject /*thiz*/,
    jstring prompt_jstr,
    jint max_tokens
) {
#if ZIMUJUN_HAS_LLAMA
    if (prompt_jstr == nullptr) return env->NewStringUTF("");
    const char * prompt_cstr = env->GetStringUTFChars(prompt_jstr, nullptr);
    if (prompt_cstr == nullptr) return env->NewStringUTF("");
    std::string raw_prompt(prompt_cstr);
    env->ReleaseStringUTFChars(prompt_jstr, prompt_cstr);

    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_ctx == nullptr || g_model == nullptr || g_vocab == nullptr) {
        return env->NewStringUTF("");
    }
    g_cancelled.store(false);

    // 单句极速模式：每句翻译前清空 KV Cache，避免跨句状态污染与显存增长
    llama_memory_clear(llama_get_memory(g_ctx), true);

    const std::string prompt = format_prompt_with_template(raw_prompt);
    const int n_prompt_est = -llama_tokenize(g_vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (n_prompt_est <= 0 || n_prompt_est >= g_n_ctx - 8) {
        LOGE("Prompt token 数异常或超过上下文上限: %d / %d", n_prompt_est, g_n_ctx);
        return env->NewStringUTF("");
    }

    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt_est));
    const int n_tokens = llama_tokenize(
        g_vocab,
        prompt.c_str(),
        static_cast<int32_t>(prompt.size()),
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        true,
        true
    );
    if (n_tokens <= 0) {
        return env->NewStringUTF("");
    }
    tokens.resize(static_cast<size_t>(n_tokens));

    llama_batch batch = llama_batch_get_one(tokens.data(), n_tokens);
    if (llama_decode(g_ctx, batch) != 0) {
        LOGE("llama_decode(prompt) 失败");
        return env->NewStringUTF("");
    }

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);
    // 贪心采样：在 HY-MT1.5 翻译场景下输出最稳定、无多余发散与随机幻觉
    llama_sampler_chain_add(smpl, llama_sampler_init_greedy());

    std::string output;
    const int limit = max_tokens > 0 ? max_tokens : 128;
    const int max_total = g_n_ctx - n_tokens - 1;
    const int gen_limit = limit < max_total ? limit : max_total;
    char piece_buf[256];

    for (int i = 0; i < gen_limit; ++i) {
        if (g_cancelled.load()) {
            LOGI("翻译任务被新句或停止信号中断");
            break;
        }
        const llama_token next = llama_sampler_sample(smpl, g_ctx, -1);
        if (llama_vocab_is_eog(g_vocab, next)) {
            break;
        }
        const int n_piece = llama_token_to_piece(g_vocab, next, piece_buf, sizeof(piece_buf), 0, true);
        if (n_piece > 0) {
            output.append(piece_buf, static_cast<size_t>(n_piece));
        }

        llama_token single_tok = next;
        llama_batch next_batch = llama_batch_get_one(&single_tok, 1);
        if (llama_decode(g_ctx, next_batch) != 0) {
            LOGE("llama_decode(step=%d) 失败", i);
            break;
        }
    }

    llama_sampler_free(smpl);
    trim_incomplete_utf8_tail(output);
    return env->NewStringUTF(output.c_str());
#else
    (void) prompt_jstr;
    (void) max_tokens;
    return env->NewStringUTF("");
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_zimujun_app_pipeline_LlamaMtEngine_nativeCancel(
    JNIEnv * /*env*/,
    jobject /*thiz*/
) {
#if ZIMUJUN_HAS_LLAMA
    g_cancelled.store(true);
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_zimujun_app_pipeline_LlamaMtEngine_nativeRelease(
    JNIEnv * /*env*/,
    jobject /*thiz*/
) {
#if ZIMUJUN_HAS_LLAMA
    std::lock_guard<std::mutex> lock(g_mutex);
    g_cancelled.store(true);
    release_locked();
    LOGI("HY-MT 模型已释放");
#endif
}
