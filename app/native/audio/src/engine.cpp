// The stems are decoded by a reader thread into a ring buffer each (about 3 s), so memory stays a few MB per stem
// whatever the song's length; the audio callback mixes them with their gains and, at other speeds, stretches the mix
// once (one Signalsmith Stretch for all stems, where the page runs one per stem). Pause, seek and speed stop the
// device first: the callback never sees a half-changed state. A loop is read gaplessly (the reader jumps back at its
// end); the metronome's clicks, the count-in and each stem's EQ are made in the callback, to the sample. What changes
// while playing (beats, EQ) is handed over by try_lock: the callback never waits.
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
#include <cstdlib>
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

// One band of a stem's EQ: the Web Audio BiquadFilterNode's formulas (the page's EQ plugin), transposed direct form II.
struct Biquad {
    float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
};
constexpr int kBands = 5;
struct Eq {
    int count = 0;  // 0: flat, the stem plays without it
    Biquad bands[kBands];
};

struct Stem {
    ma_decoder decoder{};
    ma_pcm_rb ring{};
    std::atomic<float> gain{1.0f};
    bool decoderOpen = false, ringOpen = false;
    Eq eq, eqNext;                 // eq: the callback's; eqNext: set by ea_set_eq, taken when it is free
    std::mutex eqLock;
    bool eqChanged = false;
    float z[kBands][2][2] = {};    // each band's state per channel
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
    // the loop, in source frames; changed only while the device is stopped, under `decoding`
    bool looping = false;
    ma_uint64 loopStart = 0, loopEnd = 0;
    // the metronome: the song's beats in source frames (the callback's and the next ones), its clicks' gain
    std::vector<double> beats, beatsNext;
    std::mutex beatsLock;
    bool beatsChanged = false;
    std::atomic<float> clickGain{0.5f};
    size_t nextBeat = 0;
    double lastHeard = -1e18;             // the source frame heard at the last output frame (-1e18: look it up)
    std::atomic<bool> clicksReset{false};
    long clickAge = -1;                   // output frames into the sounding click, -1 when none
    // the count-in: output frames of silence before the stems start, and its clicks' output frames from its start
    ma_uint64 countInLeft = 0, countInAt = 0;
    std::vector<ma_uint64> countInClicks;
    size_t countInNext = 0;
};

namespace {
void fill(ea_player *p) {
    while (p->running.load()) {
        bool wrote = false;
        {
            std::lock_guard<std::mutex> guard(p->decoding);
            ma_uint32 space = kRingFrames;
            for (auto &stem : p->stems) space = std::min(space, ma_pcm_rb_available_write(&stem->ring));
            if (p->looping && p->readFrame.load() >= p->loopEnd) {  // the loop's end: on from its start, gaplessly
                for (auto &stem : p->stems) ma_decoder_seek_to_pcm_frame(&stem->decoder, p->loopStart);
                p->readFrame = p->loopStart;
            }
            ma_uint64 left = (p->looping ? p->loopEnd : p->frames) - p->readFrame.load();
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

// One sample through a stem's EQ bands.
inline float equalize(Stem &stem, int channel, float x) {
    for (int b = 0; b < stem.eq.count; b++) {
        const Biquad &f = stem.eq.bands[b];
        float *z = stem.z[b][channel];
        float y = f.b0 * x + z[0];
        z[0] = f.b1 * x - f.a1 * y + z[1];
        z[1] = f.b2 * x - f.a2 * y;
        x = y;
    }
    return x;
}

// Adds up to `count` frames of every stem, with its gain, to `left`/`right`; returns the frames all stems had.
ma_uint32 mix(ea_player *p, float *left, float *right, ma_uint32 count) {
    ma_uint32 ready = count;
    for (auto &stem : p->stems) ready = std::min(ready, ma_pcm_rb_available_read(&stem->ring));
    std::fill(left, left + count, 0.0f);
    std::fill(right, right + count, 0.0f);
    for (auto &stem : p->stems) {
        if (stem->eqChanged && stem->eqLock.try_lock()) {
            if (stem->eqNext.count != stem->eq.count) std::fill(&stem->z[0][0][0], &stem->z[0][0][0] + kBands * 4, 0.0f);
            stem->eq = stem->eqNext;
            stem->eqChanged = false;
            stem->eqLock.unlock();
        }
        float gain = stem->gain.load();
        bool flat = stem->eq.count == 0;
        ma_uint32 done = 0;
        while (done < ready) {
            ma_uint32 part = ready - done;
            void *buffer = nullptr;
            ma_pcm_rb_acquire_read(&stem->ring, &part, &buffer);
            const float *in = (const float *)buffer;
            if (flat) {
                for (ma_uint32 i = 0; i < part; i++) {
                    left[done + i] += in[2 * i] * gain;
                    right[done + i] += in[2 * i + 1] * gain;
                }
            } else {
                for (ma_uint32 i = 0; i < part; i++) {
                    left[done + i] += equalize(*stem, 0, in[2 * i]) * gain;
                    right[done + i] += equalize(*stem, 1, in[2 * i + 1]) * gain;
                }
            }
            ma_pcm_rb_commit_read(&stem->ring, part);
            done += part;
        }
    }
    ma_uint64 played = p->played.load() + ready;
    if (p->looping && played >= p->loopEnd) played = p->loopStart + (played - p->loopStart) % (p->loopEnd - p->loopStart);
    p->played = played;
    return ready;
}

// The click of the page's metronome: 1200 Hz, 2 ms up, down to 0.001 at 50 ms, over at 60 ms.
inline float click(long age, ma_uint32 rate) {
    double t = (double)age / rate;
    double envelope = t < 0.002 ? t / 0.002 : t < 0.05 ? std::exp(std::log(0.001) * (t - 0.002) / 0.048) : 0.001;
    return (float)(envelope * std::sin(2 * 3.14159265358979 * 1200 * t));
}

// The source frame heard `ahead` output frames after the block's start (the stretch delays what is heard).
double heardAt(ea_player *p, ma_uint64 played, ma_uint32 ahead) {
    double heard = (double)played + ahead * p->rate;
    if (p->rate != 1.0) heard -= p->stretch.inputLatency() + p->stretch.outputLatency() * p->rate;
    // shortcut: just after the loop's jump back at other speeds the stretch still plays its end; those clicks come late
    if (p->looping && heard >= (double)p->loopEnd) heard -= (double)(p->loopEnd - p->loopStart);
    return heard;
}

// The stems, at the speed, into out (interleaved), with the metronome's clicks on the song's beats.
void music(ea_player *p, float *out, ma_uint32 count) {
    ma_uint64 played = p->played.load();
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
    if (p->beatsChanged && p->beatsLock.try_lock()) {
        std::swap(p->beats, p->beatsNext);  // no allocation here: the old list goes back to be freed by the setter
        p->beatsChanged = false;
        p->beatsLock.unlock();
        p->lastHeard = -1e18;
    }
    if (p->clicksReset.exchange(false)) {  // a seek: a click still sounding from the old place stops
        p->lastHeard = -1e18;
        p->clickAge = -1;
    }
    float gain = p->clickGain.load();
    if (p->beats.empty()) return;
    for (ma_uint32 i = 0; i < count; i++) {
        double heard = heardAt(p, played, i);
        // a jump (seek, the loop's start, a new list): on from the first beat in the step that reached here
        if (heard < p->lastHeard - 1 || heard > p->lastHeard + p->sampleRate) {
            double from = heard - p->rate - 1e-6;
            p->nextBeat = (size_t)(std::lower_bound(p->beats.begin(), p->beats.end(), from) - p->beats.begin());
        }
        p->lastHeard = heard;
        while (p->nextBeat < p->beats.size() && p->beats[p->nextBeat] <= heard) {
            if (!p->looping || p->beats[p->nextBeat] < (double)p->loopEnd - 1) p->clickAge = 0;
            p->nextBeat++;
        }
        if (p->clickAge >= 0) {
            float sample = click(p->clickAge, p->sampleRate) * gain;
            out[2 * i] += sample;
            out[2 * i + 1] += sample;
            if (++p->clickAge > (long)(0.06 * p->sampleRate)) p->clickAge = -1;
        }
    }
}

void render(ea_player *p, float *out, ma_uint32 count) {
    ma_uint32 silent = (ma_uint32)std::min<ma_uint64>(count, p->countInLeft);
    if (silent > 0) {  // the count-in: its clicks over silence, then the stems from where it ends
        std::fill(out, out + silent * kChannels, 0.0f);
        float gain = p->clickGain.load();
        for (ma_uint32 i = 0; i < silent; i++, p->countInAt++) {
            if (p->countInNext < p->countInClicks.size() && p->countInClicks[p->countInNext] <= p->countInAt) {
                p->clickAge = 0;
                p->countInNext++;
            }
            if (p->clickAge >= 0) {
                float sample = click(p->clickAge, p->sampleRate) * gain;
                out[2 * i] += sample;
                out[2 * i + 1] += sample;
                if (++p->clickAge > (long)(0.06 * p->sampleRate)) p->clickAge = -1;
            }
        }
        p->countInLeft -= silent;
    }
    if (silent < count) music(p, out + silent * kChannels, count - silent);
}

void callback(ma_device *device, void *output, const void *, ma_uint32 count) {
    auto *p = (ea_player *)device->pUserData;
    float *out = (float *)output;
    if (p->mixLeft.size() < count * 2 + 8) {  // a device block larger than planned: silence (never expected)
        std::fill(out, out + count * kChannels, 0.0f);
        return;
    }
    render(p, out, count);
}

// RBJ's cookbook as Web Audio has it: shelves with slope 1 (their Q unused), bells with their Q.
Biquad biquad(int type, double frequency, double gain, double q, double rate) {
    double a = std::pow(10.0, gain / 40), w = 2 * 3.14159265358979 * std::clamp(frequency, 10.0, rate * 0.49) / rate;
    double c = std::cos(w), sn = std::sin(w), b0, b1, b2, a0, a1, a2;
    if (type == 1) {
        double alpha = sn / (2 * std::max(q, 0.01));
        b0 = 1 + alpha * a; b1 = -2 * c; b2 = 1 - alpha * a; a0 = 1 + alpha / a; a1 = -2 * c; a2 = 1 - alpha / a;
    } else {
        double k = 2 * std::sqrt(a) * sn / 2 * std::sqrt(2.0);
        if (type == 0) {
            b0 = a * ((a + 1) - (a - 1) * c + k); b1 = 2 * a * ((a - 1) - (a + 1) * c); b2 = a * ((a + 1) - (a - 1) * c - k);
            a0 = (a + 1) + (a - 1) * c + k; a1 = -2 * ((a - 1) + (a + 1) * c); a2 = (a + 1) + (a - 1) * c - k;
        } else {
            b0 = a * ((a + 1) + (a - 1) * c + k); b1 = -2 * a * ((a - 1) + (a + 1) * c); b2 = a * ((a + 1) + (a - 1) * c - k);
            a0 = (a + 1) - (a - 1) * c + k; a1 = 2 * ((a - 1) - (a + 1) * c); a2 = (a + 1) - (a - 1) * c - k;
        }
    }
    return {(float)(b0 / a0), (float)(b1 / a0), (float)(b2 / a0), (float)(a1 / a0), (float)(a2 / a0)};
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
    // EINSPILA_AUDIO_NULL: miniaudio's null device (the core's check renders without a sound card)
    static ma_context null;
    static bool nullReady = false;
    if (std::getenv("EINSPILA_AUDIO_NULL") && !nullReady) {
        ma_backend backends[] = {ma_backend_null};
        nullReady = ma_context_init(backends, 1, nullptr, &null) == MA_SUCCESS;
    }
    if (ma_device_init(nullReady ? &null : nullptr, &config, &p->device) != MA_SUCCESS) { copyError(error, error_size, "no output device"); return nullptr; }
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
        ma_uint64 frame = std::min<ma_uint64>((ma_uint64)std::llround(std::max(0.0, seconds * p->sampleRate)), p->frames);
        if (p->looping && frame >= p->loopEnd) frame = p->loopStart + (frame - p->loopStart) % (p->loopEnd - p->loopStart);
        for (auto &stem : p->stems) {
            ma_decoder_seek_to_pcm_frame(&stem->decoder, frame);
            ma_pcm_rb_reset(&stem->ring);
        }
        p->readFrame = frame;
        p->played = frame;
    }
    p->stretch.reset();
    p->carry = 0.0;
    p->clicksReset = true;
    p->countInLeft = 0;
    if (was) ea_play(p);
}

void ea_set_loop(ea_player *p, double start, double end) {
    bool was = p->playing;
    ea_pause(p);
    double position = ea_position(p);
    {
        std::lock_guard<std::mutex> guard(p->decoding);
        ma_uint64 from = (ma_uint64)std::llround(std::max(0.0, start * p->sampleRate));
        ma_uint64 to = std::min<ma_uint64>((ma_uint64)std::llround(std::max(0.0, end * p->sampleRate)), p->frames);
        p->looping = to > from;
        p->loopStart = from;
        p->loopEnd = to;
    }
    ea_seek(p, position);  // the ring holds frames past the new end: read again from here (wrapped into the loop)
    if (was) ea_play(p);
}

void ea_set_beats(ea_player *p, const double *seconds, int count) {
    std::vector<double> frames((size_t)std::max(0, count));
    for (int i = 0; i < count; i++) frames[(size_t)i] = seconds[i] * p->sampleRate;
    std::lock_guard<std::mutex> guard(p->beatsLock);
    p->beatsNext = std::move(frames);
    p->beatsChanged = true;
    if (!p->playing) {  // nothing runs the callback: hand it over now
        std::swap(p->beats, p->beatsNext);
        p->beatsChanged = false;
        p->lastHeard = -1e18;
    }
}

void ea_set_click_gain(ea_player *p, float gain) { p->clickGain = std::clamp(gain, 0.0f, 2.0f); }

void ea_count_in(ea_player *p, const double *clicks, int count, double start) {
    ea_pause(p);
    p->countInClicks.clear();
    for (int i = 0; i < count; i++) p->countInClicks.push_back((ma_uint64)std::llround(std::max(0.0, clicks[i] * p->sampleRate)));
    p->countInNext = 0;
    p->countInAt = 0;
    p->countInLeft = (ma_uint64)std::llround(std::max(0.0, start * p->sampleRate));
    p->clickAge = -1;
}

void ea_set_eq(ea_player *p, int stem, const float *bands, int count) {
    if (stem < 0 || stem >= (int)p->stems.size()) return;
    Eq eq;
    for (int i = 0; i < count && eq.count < kBands; i++) {
        const float *band = bands + 4 * i;  // type (0 low shelf, 1 bell, 2 high shelf), frequency, gain dB, Q
        if (std::fabs(band[2]) < 0.01f) continue;  // a band at 0 dB changes nothing
        eq.bands[eq.count++] = biquad((int)band[0], band[1], band[2], band[3], p->sampleRate);
    }
    Stem &s = *p->stems[(size_t)stem];
    std::lock_guard<std::mutex> guard(s.eqLock);
    s.eqNext = eq;
    s.eqChanged = true;
}

void ea_render(ea_player *p, float *out, int frames) {
    ma_uint32 done = 0;
    while (done < (ma_uint32)frames) {
        ma_uint32 part = std::min<ma_uint32>((ma_uint32)frames - done, 512);
        for (int tries = 0; tries < 2000; tries++) {  // the reader fills the rings: wait for it as a device would not
            ma_uint32 ready = part;
            for (auto &stem : p->stems) ready = std::min(ready, ma_pcm_rb_available_read(&stem->ring));
            ma_uint64 left = (p->looping ? p->loopEnd : p->frames) - std::min(p->readFrame.load(), p->looping ? p->loopEnd : p->frames);
            if (ready >= part || (left == 0 && !p->looping)) break;
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
        }
        render(p, out + done * kChannels, part);
        done += part;
    }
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
