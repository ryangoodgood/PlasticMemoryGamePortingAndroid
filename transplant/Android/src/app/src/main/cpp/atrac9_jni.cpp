#include <jni.h>
#include <vector>
#include <cstring>
#include <cstdint>
#include <cmath>
#include <algorithm>

extern "C" {
#include "libavcodec/avcodec.h"
#include "libavutil/mem.h"
#include "libavutil/frame.h"
#include "libavutil/channel_layout.h"
}

static uint32_t rd32(const uint8_t* p) { return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24); }
static uint16_t rd16(const uint8_t* p) { return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8)); }

static int g_channels = 1;

static void appendFrame(AVFrame* f, std::vector<int16_t>& out) {
    const int ch = f->ch_layout.nb_channels;
    const int ns = f->nb_samples;
    if (ch <= 0 || ns <= 0) return;
    g_channels = ch;                  // BGM 是立体声、语音是单声道 —— 交给 Kotlin 决定 AudioTrack 通道数
    for (int i = 0; i < ns; i++) {
        for (int c = 0; c < ch; c++) {
            float v = ((const float*)f->data[c])[i];
            int s = (int)lrintf(v * 32767.0f);
            out.push_back((int16_t)std::max(-32768, std::min(32767, s)));
        }
    }
}

static int g_sampleRate = 48000;

// 上一次解码使用的采样率（ATRAC9 音源可能是 44.1k 或 48k）
extern "C" JNIEXPORT jint JNICALL
Java_com_plamemo_player_Atrac9_nativeLastSampleRate(JNIEnv*, jobject) { return g_sampleRate; }

// 上一次解码的声道数（1 = 单声道语音，2 = 立体声 BGM/SE）
extern "C" JNIEXPORT jint JNICALL
Java_com_plamemo_player_Atrac9_nativeLastChannels(JNIEnv*, jobject) { return g_channels; }

// 输入: 一整段 RIFF/WAVE（ATRAC9），返回交错 S16 PCM
extern "C" JNIEXPORT jshortArray JNICALL
Java_com_plamemo_player_Atrac9_nativeDecode(JNIEnv* env, jobject, jbyteArray wavArr) {
    if (!wavArr) return nullptr;
    const jsize n = env->GetArrayLength(wavArr);
    if (n < 44) return nullptr;
    std::vector<uint8_t> wav((size_t)n);
    env->GetByteArrayRegion(wavArr, 0, n, reinterpret_cast<jbyte*>(wav.data()));
    const uint8_t* p = wav.data();
    if (memcmp(p, "RIFF", 4) != 0 || memcmp(p + 8, "WAVE", 4) != 0) return nullptr;

    int blockAlign = 0;
    const uint8_t* extra = nullptr;
    int extraSize = 0;
    uint32_t dataOff = 0, dataSize = 0;

    uint32_t off = 12;
    while (off + 8 <= (uint32_t)n) {
        const uint8_t* ck = p + off;
        const uint32_t sz = rd32(ck + 4);
        if (memcmp(ck, "fmt ", 4) == 0) {
            if (sz < 18) return nullptr;
            const uint8_t* f = ck + 8;
            const uint16_t tag = rd16(f);
            blockAlign = rd16(f + 12);
            if (tag == 0xFFFE && sz >= 18 + 22) {
                extraSize = (int)sz - 18 - 22;
                if (extraSize > 0) extra = f + 18 + 22;
            }
        } else if (memcmp(ck, "data", 4) == 0) {
            dataOff = off + 8;
            dataSize = sz;
            if (dataOff + dataSize > (uint32_t)n) dataSize = (uint32_t)n - dataOff;
        }
        off += 8 + sz + (sz & 1);
    }
    if (blockAlign <= 0 || extra == nullptr || extraSize != 12 || dataSize == 0) return nullptr;

    const AVCodec* dec = avcodec_find_decoder(AV_CODEC_ID_ATRAC9);
    if (!dec) return nullptr;
    AVCodecContext* ctx = avcodec_alloc_context3(dec);
    if (!ctx) return nullptr;
    ctx->block_align = blockAlign;
    ctx->extradata = (uint8_t*)av_mallocz((size_t)extraSize + AV_INPUT_BUFFER_PADDING_SIZE);
    if (!ctx->extradata) { avcodec_free_context(&ctx); return nullptr; }
    memcpy(ctx->extradata, extra, (size_t)extraSize);
    ctx->extradata_size = extraSize;

    if (avcodec_open2(ctx, dec, nullptr) < 0) { avcodec_free_context(&ctx); return nullptr; }
    if (ctx->sample_rate > 0) g_sampleRate = ctx->sample_rate;

    std::vector<int16_t> out;
    AVPacket* pkt = av_packet_alloc();
    AVFrame* frame = av_frame_alloc();

    for (uint32_t pos = 0; pos < dataSize && pkt; pos += (uint32_t)blockAlign) {
        int len = (int)std::min<uint32_t>((uint32_t)blockAlign, dataSize - pos);
        if (av_new_packet(pkt, len) < 0) break;
        memcpy(pkt->data, p + dataOff + pos, (size_t)len);
        if (avcodec_send_packet(ctx, pkt) < 0) { av_packet_unref(pkt); break; }
        av_packet_unref(pkt);
        while (frame && avcodec_receive_frame(ctx, frame) == 0) {
            appendFrame(frame, out);
            av_frame_unref(frame);
        }
    }
    if (pkt && frame) {
        avcodec_send_packet(ctx, nullptr);
        while (avcodec_receive_frame(ctx, frame) == 0) {
            appendFrame(frame, out);
            av_frame_unref(frame);
        }
    }

    av_frame_free(&frame);
    av_packet_free(&pkt);
    avcodec_free_context(&ctx);

    jshortArray res = env->NewShortArray((jsize)out.size());
    if (res && !out.empty()) env->SetShortArrayRegion(res, 0, (jsize)out.size(), out.data());
    return res;
}
