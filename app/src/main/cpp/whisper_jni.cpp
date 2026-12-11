#include <jni.h>
#include <string>
#include <vector>
#include "whisper.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_elena_kodi_Whisper_nInit(JNIEnv *env, jclass, jstring path) {
    const char *p = env->GetStringUTFChars(path, nullptr);
    whisper_context_params cp = whisper_context_default_params();
    cp.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cp);
    env->ReleaseStringUTFChars(path, p);
    return (jlong) ctx;
}

extern "C" JNIEXPORT void JNICALL
Java_com_elena_kodi_Whisper_nFree(JNIEnv *, jclass, jlong c) {
    if (c) whisper_free((whisper_context *) c);
}

// Returns UTF-8 lines "startMs\tendMs\ttext\n" (first line: "#lang\t<code>")
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_elena_kodi_Whisper_nTranscribe(JNIEnv *env, jclass, jlong c, jfloatArray pcm, jstring lang,
                                       jboolean translate, jint threads) {
    auto *ctx = (whisper_context *) c;
    jsize n = env->GetArrayLength(pcm);
    std::vector<float> buf(n);
    env->GetFloatArrayRegion(pcm, 0, n, buf.data());
    const char *l = env->GetStringUTFChars(lang, nullptr);
    std::string ls(l);
    env->ReleaseStringUTFChars(lang, l);

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads;
    p.translate = translate;
    p.language = ls.c_str();
    p.detect_language = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.no_context = true;
    // speed: no repeated "try again hotter" passes and a single greedy candidate
    p.temperature_inc = 0.0f;
    p.greedy.best_of = 1;
    p.suppress_blank = true;
    p.single_segment = false;

    std::string out;
    if (whisper_full(ctx, p, buf.data(), n) == 0) {
        int li = whisper_full_lang_id(ctx);
        out += "#lang\t";
        out += (li >= 0 ? whisper_lang_str(li) : "");
        out += "\n";
        int ns = whisper_full_n_segments(ctx);
        for (int i = 0; i < ns; i++) {
            std::string t = whisper_full_get_segment_text(ctx, i);
            for (auto &ch : t) if (ch == '\n' || ch == '\t' || ch == '\r') ch = ' ';
            out += std::to_string(whisper_full_get_segment_t0(ctx, i) * 10) + "\t" +
                   std::to_string(whisper_full_get_segment_t1(ctx, i) * 10) + "\t" + t + "\n";
        }
    }
    jbyteArray arr = env->NewByteArray((jsize) out.size());
    env->SetByteArrayRegion(arr, 0, (jsize) out.size(), (const jbyte *) out.data());
    return arr;
}
