// The stems are decoded by a reader thread into a ring buffer each (about 3 s), so memory stays a few MB per stem
// whatever the song's length; the audio callback mixes them with their gains and, at other speeds, stretches the mix
// once (one Signalsmith Stretch for all stems, where the page runs one per stem). Pause, seek and speed stop the
// device first: the callback never sees a half-changed state.
#define MINIAUDIO_IMPLEMENTATION
#define MA_NO_ENCODING
#define MA_NO_MP3
#define MA_NO_GENERATION
#include "miniaudio.h"
#include "signalsmith-stretch/signalsmith-stretch.h"

#include "einspila_audio.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#endif

namespace {
constexpr ma_uint32 kChannels = 2;
constexpr ma_uint32 kRingFrames = 1u << 17;  // ~3 s at 44.1 kHz
constexpr ma_uint32 kChunk = 4096;

struct Stem {
    ma_decoder decoder{};
    ma_pcm_rb ring{};
    std::atomic<float> gain{1.0f};
    bool decoderOpen = false, ringOpen = false;
    ~Stem() {
        if (ringOpen) ma_pcm_rb_uninit(&ring);
        if (decoderOpen) ma_decoder_uninit(&decoder);
    }
};
}  // namespace

struct ea_player {
    std::vector<std::unique_ptr<Stem>> stems;
    ma_uint32 sampleRate = 0;
    ma_uint64 frames = 0;
    ma_device device{};
    bool deviceOpen = false, playing = false;
    std::thread reader;
    std::atomic<bool> running{true};
    std::mutex decoding;                 // the reader's decoding against a seek
    std::atomic<ma_uint64> readFrame{0};  // the next frame the reader decodes
    std::atomic<ma_uint64> played{0};     // source frames the callback has taken
    double rate = 1.0;                    // changed only while the device is stopped
    double carry = 0.0;                   // the input frames' fraction the next block takes
    signalsmith::stretch::SignalsmithStretch<float> stretch;
    std::vector<float> mixLeft, mixRight, outLeft, outRight;
};

namespace {
void fill(ea_player *p) {
    while (p->running.load()) {
        bool wrote = false;
        {
            std::lock_guard<std::mutex> guard(p->decoding);
            ma_uint32 space = kRingFrames;
            for (auto &stem : p->stems) space = std::min(space, ma_pcm_rb_available_write(&stem->ring));
            ma_uint64 left = p->frames - p->readFrame.load();
            ma_uint32 count = (ma_uint32)std::min<ma_uint64>(std::min(space, kChunk), left);
            if (count >= std::min<ma_uint64>(kChunk, left) && count > 0) {
                for (auto &stem : p->stems) {
                    ma_uint32 done = 0;
                    while (done < count) {  // the ring may hand out two parts where it wraps
                        ma_uint32 part = count - done;
                        void *buffer = nullptr;
                        ma_pcm_rb_acquire_write(&stem->ring, &part, &buffer);
                        ma_uint64 got = 0;
                        ma_decoder_read_pcm_frames(&stem->decoder, buffer, part, &got);
                        if (got < part) std::fill((float *)buffer + got * kChannels, (float *)buffer + part * kChannels, 0.0f);
                        ma_pcm_rb_commit_write(&stem->ring, part);
                        done += part;
                    }
                }
                p->readFrame += count;
                wrote = true;
            }
        }
        if (!wrote) std::this_thread::sleep_for(std::chrono::milliseconds(3));
    }
}

// Adds up to `count` frames of every stem, with its gain, to `left`/`right`; returns the frames all stems had.
ma_uint32 mix(ea_player *p, float *left, float *right, ma_uint32 count) {
    ma_uint32 ready = count;
    for (auto &stem : p->stems) ready = std::min(ready, ma_pcm_rb_available_read(&stem->ring));
    std::fill(left, left + count, 0.0f);
    std::fill(right, right + count, 0.0f);
    for (auto &stem : p->stems) {
        float gain = stem->gain.load();
        ma_uint32 done = 0;
        while (done < ready) {
            ma_uint32 part = ready - done;
            void *buffer = nullptr;
            ma_pcm_rb_acquire_read(&stem->ring, &part, &buffer);
            const float *in = (const float *)buffer;
            for (ma_uint32 i = 0; i < part; i++) {
                left[done + i] += in[2 * i] * gain;
                right[done + i] += in[2 * i + 1] * gain;
            }
            ma_pcm_rb_commit_read(&stem->ring, part);
            done += part;
        }
    }
    p->played += ready;
    return ready;
}

void callback(ma_device *device, void *output, const void *, ma_uint32 count) {
    auto *p = (ea_player *)device->pUserData;
    float *out = (float *)output;
    if (p->mixLeft.size() < count * 2 + 8) {  // a device block larger than planned: silence (never expected)
        std::fill(out, out + count * kChannels, 0.0f);
        return;
    }
    if (p->rate == 1.0) {
        mix(p, p->outLeft.data(), p->outRight.data(), count);
    } else {
        double wanted = count * p->rate + p->carry;
        ma_uint32 input = (ma_uint32)wanted;
        p->carry = wanted - input;
        mix(p, p->mixLeft.data(), p->mixRight.data(), input);
        float *inputs[2] = {p->mixLeft.data(), p->mixRight.data()};
        float *outputs[2] = {p->outLeft.data(), p->outRight.data()};
        p->stretch.process(inputs, (int)input, outputs, (int)count);
    }
    for (ma_uint32 i = 0; i < count; i++) {
        out[2 * i] = p->outLeft[i];
        out[2 * i + 1] = p->outRight[i];
    }
}

// Paths are UTF-8; Windows opens them as UTF-16 (its char* functions take the ANSI code page: no Cyrillic titles).
ma_result openDecoder(const char *path, const ma_decoder_config *config, ma_decoder *decoder) {
#ifdef _WIN32
    int length = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path, -1, nullptr, 0);
    if (length <= 0) return MA_INVALID_ARGS;
    std::wstring wide((size_t)length, L'\0');
    MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path, -1, wide.data(), length);
    return ma_decoder_init_file_w(wide.c_str(), config, decoder);
#else
    return ma_decoder_init_file(path, config, decoder);
#endif
}

void copyError(char *error, int size, const char *text) {
    if (error && size > 0) std::snprintf(error, (size_t)size, "%s", text);
}
}  // namespace

extern "C" {

ea_player *ea_open(const char *const *paths, int count, char *error, int error_size) {
    auto p = std::make_unique<ea_player>();
    if (count < 1) { copyError(error, error_size, "no stems"); return nullptr; }
    for (int i = 0; i < count; i++) {
        auto stem = std::make_unique<Stem>();
        ma_decoder_config config = ma_decoder_config_init(ma_format_f32, kChannels, 0);
        if (openDecoder(paths[i], &config, &stem->decoder) != MA_SUCCESS) {
            copyError(error, error_size, paths[i]);
            return nullptr;
        }
        stem->decoderOpen = true;
        ma_format format; ma_uint32 channels, rate;
        ma_decoder_get_data_format(&stem->decoder, &format, &channels, &rate, nullptr, 0);
        ma_uint64 length = 0;
        ma_decoder_get_length_in_pcm_frames(&stem->decoder, &length);
        if (i == 0) { p->sampleRate = rate; p->frames = length; }
        else if (rate != p->sampleRate) { copyError(error, error_size, "stems of different rates"); return nullptr; }
        else p->frames = std::max(p->frames, length);
        if (ma_pcm_rb_init(ma_format_f32, kChannels, kRingFrames, nullptr, nullptr, &stem->ring) != MA_SUCCESS) {
            copyError(error, error_size, "no memory for the ring buffer");
            return nullptr;
        }
        stem->ringOpen = true;
        p->stems.push_back(std::move(stem));
    }
    ma_device_config config = ma_device_config_init(ma_device_type_playback);
    config.playback.format = ma_format_f32;
    config.playback.channels = kChannels;
    config.sampleRate = p->sampleRate;
    config.performanceProfile = ma_performance_profile_low_latency;
    config.dataCallback = callback;
    config.pUserData = p.get();
    if (ma_device_init(nullptr, &config, &p->device) != MA_SUCCESS) { copyError(error, error_size, "no output device"); return nullptr; }
    p->deviceOpen = true;
    // the largest block the device may ask for, with room for the slowest speed's input (1.5×)
    ma_uint32 block = std::max<ma_uint32>(p->device.playback.internalPeriodSizeInFrames * 4, 8192);
    p->mixLeft.assign(block * 2, 0.0f); p->mixRight.assign(block * 2, 0.0f);
    p->outLeft.assign(block * 2, 0.0f); p->outRight.assign(block * 2, 0.0f);
    p->stretch.presetDefault((int)kChannels, (float)p->sampleRate);
    ea_player *raw = p.get();
    p->reader = std::thread(fill, raw);
    return p.release();
}

void ea_close(ea_player *p) {
    if (!p) return;
    if (p->deviceOpen) ma_device_uninit(&p->device);
    p->running = false;
    if (p->reader.joinable()) p->reader.join();
    delete p;
}

void ea_play(ea_player *p) {
    if (!p->playing && ma_device_start(&p->device) == MA_SUCCESS) p->playing = true;
}

void ea_pause(ea_player *p) {
    if (p->playing) ma_device_stop(&p->device);
    p->playing = false;
}

void ea_seek(ea_player *p, double seconds) {
    bool was = p->playing;
    ea_pause(p);
    {
        std::lock_guard<std::mutex> guard(p->decoding);
        ma_uint64 frame = std::min<ma_uint64>((ma_uint64)std::max(0.0, seconds * p->sampleRate), p->frames);
        for (auto &stem : p->stems) {
            ma_decoder_seek_to_pcm_frame(&stem->decoder, frame);
            ma_pcm_rb_reset(&stem->ring);
        }
        p->readFrame = frame;
        p->played = frame;
    }
    p->stretch.reset();
    p->carry = 0.0;
    if (was) ea_play(p);
}

void ea_set_rate(ea_player *p, double rate) {
    bool was = p->playing;
    ea_pause(p);
    p->rate = std::clamp(rate, 0.25, 1.5);
    p->stretch.reset();
    p->carry = 0.0;
    if (was) ea_play(p);
}

void ea_set_gain(ea_player *p, int stem, float gain) {
    if (stem >= 0 && stem < (int)p->stems.size()) p->stems[stem]->gain = std::clamp(gain, 0.0f, 2.0f);
}

double ea_position(ea_player *p) {
    double heard = (double)p->played.load();
    if (p->rate != 1.0) heard -= p->stretch.inputLatency() + p->stretch.outputLatency() * p->rate;
    return std::max(0.0, heard) / p->sampleRate;
}

double ea_duration(ea_player *p) { return (double)p->frames / p->sampleRate; }

double ea_output_latency(ea_player *p) {
    const auto &out = p->device.playback;
    return (double)out.internalPeriodSizeInFrames * out.internalPeriods / (out.internalSampleRate ? out.internalSampleRate : p->sampleRate);
}

int ea_peaks(const char *path, int points, float *out) {
    ma_decoder decoder;
    ma_decoder_config config = ma_decoder_config_init(ma_format_f32, kChannels, 0);
    if (points < 1 || openDecoder(path, &config, &decoder) != MA_SUCCESS) return -1;
    ma_uint64 frames = 0;
    ma_decoder_get_length_in_pcm_frames(&decoder, &frames);
    int buckets = (int)std::min<ma_uint64>((ma_uint64)points, frames);
    std::fill(out, out + buckets, 0.0f);
    std::vector<float> block(kChunk * kChannels);
    ma_uint64 at = 0;
    while (at < frames) {
        ma_uint64 got = 0;
        ma_decoder_read_pcm_frames(&decoder, block.data(), kChunk, &got);
        if (got == 0) break;
        for (ma_uint64 i = 0; i < got; i++) {
            // the bucket whose range [b·frames/buckets, (b+1)·frames/buckets) holds this frame, as Worker.waveform
            int b = (int)(((at + i + 1) * (ma_uint64)buckets + frames - 1) / frames - 1);
            float peak = std::min(1.0f, std::max(std::fabs(block[2 * i]), std::fabs(block[2 * i + 1])));
            if (peak > out[b]) out[b] = peak;
        }
        at += got;
    }
    ma_decoder_uninit(&decoder);
    return buckets;
}
}
