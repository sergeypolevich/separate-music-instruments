// The core without a sound card (ctest): ea_peaks on a 16-bit WAV with a Cyrillic name (Windows opens it through
// UTF-16), then players on miniaudio's null device rendered by ea_render: a loop read gaplessly, the metronome's clicks
// on the beats, a count-in, a stem's EQ. Exit code 0 when all are right.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <functional>
#include <string>
#include <vector>

#include "einspila_audio.h"

namespace {
const int kRate = 44100;
const double kPi = 3.14159265358979;
int failures = 0;

void expect(bool ok, const char *what) {
    std::printf("%s %s\n", ok ? "ok  " : "FAIL", what);
    if (!ok) failures++;
}

// A stereo 32-bit float WAV of `frames` frames, both channels `sample(i)`.
std::filesystem::path wav(const std::string &name, int frames, const std::function<float(int)> &sample) {
    auto path = std::filesystem::temp_directory_path() / std::filesystem::u8path(name);
    std::ofstream file(path, std::ios::binary);
    auto u32 = [&](uint32_t v) { file.write((const char *)&v, 4); };
    auto u16 = [&](uint16_t v) { file.write((const char *)&v, 2); };
    file.write("RIFF", 4); u32(36 + frames * 8); file.write("WAVEfmt ", 8); u32(16); u16(3); u16(2);
    u32(kRate); u32(kRate * 8); u16(8); u16(32); file.write("data", 4); u32(frames * 8);
    for (int i = 0; i < frames; i++) {
        float v = sample(i);
        file.write((const char *)&v, 4);
        file.write((const char *)&v, 4);
    }
    return path;
}

ea_player *open(const std::filesystem::path &path) {
    std::string name = path.u8string();
    const char *paths[] = {name.c_str()};
    char error[256] = {0};
    ea_player *player = ea_open(paths, 1, error, sizeof error);
    if (!player) std::printf("open failed: %s\n", error);
    return player;
}

std::vector<float> render(ea_player *player, int frames) {
    std::vector<float> out((size_t)frames * 2);
    ea_render(player, out.data(), frames);
    return out;
}

int firstSound(const std::vector<float> &out, int from) {
    for (size_t i = (size_t)std::max(0, from); i < out.size() / 2; i++)
        if (std::fabs(out[2 * i]) > 1e-4f) return (int)i;
    return -1;
}

void peaks() {
    const int frames = 2 * kRate;
    auto path = std::filesystem::temp_directory_path() / std::filesystem::u8path(u8"Тест — stem.wav");
    {
        std::ofstream file(path, std::ios::binary);
        auto u32 = [&](uint32_t v) { file.write((const char *)&v, 4); };
        auto u16 = [&](uint16_t v) { file.write((const char *)&v, 2); };
        file.write("RIFF", 4); u32(36 + frames * 4); file.write("WAVEfmt ", 8); u32(16); u16(1); u16(2);
        u32(kRate); u32(kRate * 4); u16(4); u16(16); file.write("data", 4); u32(frames * 4);
        for (int i = 0; i < frames; i++) {
            double level = i < kRate ? 0.5 : 0.25;
            auto sample = (int16_t)std::lround(level * 32767 * std::sin(2 * kPi * 441 * i / kRate));
            file.write((const char *)&sample, 2);
            file.write((const char *)&sample, 2);
        }
    }
    std::vector<float> values(2);
    int count = ea_peaks(path.u8string().c_str(), 2, values.data());
    std::filesystem::remove(path);
    std::printf("peaks %d: %.4f %.4f\n", count, count > 0 ? values[0] : -1.0f, count > 1 ? values[1] : -1.0f);
    expect(count == 2 && std::fabs(values[0] - 0.5f) < 0.001f && std::fabs(values[1] - 0.25f) < 0.001f, "peaks");
}

void loop() {
    // each frame's value is its own time, so what plays shows where it was read from
    auto path = wav("einspila-ramp.wav", kRate, [](int i) { return (float)i / kRate; });
    ea_player *player = open(path);
    if (!player) { expect(false, "loop: open"); return; }
    ea_set_loop(player, 0.5, 0.6);
    ea_seek(player, 0.7);  // past the end: moves into the loop
    auto out = render(player, kRate / 2);
    bool inside = true, gapless = true;
    int jumps = 0;
    for (size_t i = 0; i < out.size() / 2; i++) {
        float v = out[2 * i];
        if (v < 0.5f - 1e-4f || v >= 0.6f) inside = false;
        if (i > 0) {
            float step = v - out[2 * i - 2];
            if (step < 0) { jumps++; if (std::fabs(v - 0.5f) > 1e-4f || std::fabs(out[2 * i - 2] - (0.6f - 1.0f / kRate)) > 1e-4f) gapless = false; }
            else if (std::fabs(step - 1.0f / kRate) > 1e-5f) gapless = false;
        }
    }
    std::printf("loop: first %.5f, jumps %d\n", out[0], jumps);
    expect(inside, "loop: every frame comes from inside the loop");
    expect(gapless && jumps == 4, "loop: from its last frame straight to its first, four times in 0.5 s");
    ea_set_loop(player, 0, 0);
    ea_seek(player, 0.9);
    out = render(player, kRate / 20);
    expect(std::fabs(out[0] - 0.9f) < 1e-4f && std::fabs(out[out.size() - 2] - (0.95f - 1.0f / kRate)) < 1e-4f, "loop: off again, plays on");
    ea_close(player);
    std::filesystem::remove(path);
}

void metronome() {
    auto path = wav("einspila-silence.wav", kRate, [](int) { return 0.0f; });
    ea_player *player = open(path);
    if (!player) { expect(false, "metronome: open"); return; }
    double beats[] = {0.1, 0.2, 0.3};
    ea_set_beats(player, beats, 3);
    ea_set_click_gain(player, 1.0f);
    auto out = render(player, kRate / 4);
    int first = firstSound(out, 0), second = firstSound(out, 7100);  // after the first click's 60 ms
    std::printf("clicks at %d, %d\n", first, second);
    expect(first >= 4410 && first <= 4412, "metronome: the first click on the first beat, to the sample");
    expect(second >= 8820 && second <= 8822, "metronome: the next on the next");
    float loudest = 0;
    for (float v : out) loudest = std::max(loudest, std::fabs(v));
    expect(loudest > 0.8f && loudest <= 1.0f, "metronome: at its gain");
    ea_set_loop(player, 0.1, 0.2);  // a loop one beat long: its start's click every time round
    ea_seek(player, 0.15);
    out = render(player, kRate / 5);
    int a = firstSound(out, 0), b = firstSound(out, a + 2700);  // after its 60 ms
    std::printf("loop clicks at %d, %d\n", a, b);
    expect(a >= 2205 && a <= 2207 && b >= 6615 && b <= 6617, "metronome: in a loop, on its first beat each time round");
    ea_set_loop(player, 0, 0);
    ea_set_beats(player, nullptr, 0);
    ea_seek(player, 0);
    expect(firstSound(render(player, kRate / 4), 0) == -1, "metronome: off, no clicks");
    ea_close(player);
    std::filesystem::remove(path);
}

void countIn() {
    auto path = wav("einspila-level.wav", kRate, [](int) { return 0.25f; });
    ea_player *player = open(path);
    if (!player) { expect(false, "count-in: open"); return; }
    double clicks[] = {0.02};
    ea_count_in(player, clicks, 1, 0.1);
    auto out = render(player, kRate / 5);
    int click = firstSound(out, 0);
    bool quiet = true;
    for (int i = 3800; i < 4410; i++) if (out[2 * (size_t)i] != 0.0f) quiet = false;
    std::printf("count-in click at %d\n", click);
    expect(click >= 882 && click <= 884, "count-in: its click where asked");
    expect(quiet, "count-in: silence after the click until the stems start");
    expect(std::fabs(out[2 * 4410] - 0.25f) < 1e-4f && std::fabs(out[2 * 4409]) < 1e-6f, "count-in: the stems from its end, to the sample");
    ea_close(player);
    std::filesystem::remove(path);
}

void eq() {
    auto path = wav("einspila-sine.wav", kRate, [](int i) { return 0.25f * (float)std::sin(2 * kPi * 1000 * i / kRate); });
    ea_player *player = open(path);
    if (!player) { expect(false, "eq: open"); return; }
    auto peak = [&](int frames) {
        auto out = render(player, frames);
        float top = 0;
        for (size_t i = out.size() / 2; i < out.size(); i++) top = std::max(top, std::fabs(out[i]));  // the settled half
        return top;
    };
    float flat = peak(kRate / 10);
    float bell[] = {1, 1000, 6.0206f, 1};  // +6 dB at 1 kHz: twice as loud there
    ea_set_eq(player, 0, bell, 1);
    float boosted = peak(kRate / 10);
    float shelf[] = {0, 50, -12, 0.7f};  // a low shelf far below changes 1 kHz hardly at all
    ea_set_eq(player, 0, shelf, 1);
    float shelved = peak(kRate / 10);
    ea_set_eq(player, 0, nullptr, 0);
    float off = peak(kRate / 10);
    std::printf("eq: flat %.4f, bell %.4f, shelf %.4f, off %.4f\n", flat, boosted, shelved, off);
    expect(std::fabs(flat - 0.25f) < 0.002f, "eq: flat plays as it is");
    expect(std::fabs(boosted - 0.5f) < 0.01f, "eq: a bell's gain at its frequency");
    expect(std::fabs(shelved - 0.25f) < 0.01f, "eq: a low shelf leaves the highs");
    expect(std::fabs(off - 0.25f) < 0.002f, "eq: off again");
    ea_close(player);
    std::filesystem::remove(path);
}
void slowClicks() {
    // At half speed the stretch delays what is heard: a click on a beat must sound with the music's hit on it. The
    // stretch smears the hit, so both are placed by their energy's centre: the click's own centre comes from speed 1.
    auto hit = wav("einspila-hit.wav", kRate, [](int i) { return i >= 4410 && i < 4410 + 441 ? 0.5f * (float)std::sin(2 * kPi * 2000 * i / kRate) : 0.0f; });
    auto quiet = wav("einspila-quiet.wav", kRate, [](int) { return 0.0f; });
    ea_player *music = open(hit), *metronome = open(quiet);
    if (!music || !metronome) { expect(false, "slow clicks: open"); return; }
    auto centre = [](const std::vector<float> &out) {
        double weight = 0, sum = 0;
        for (size_t i = 0; i < out.size() / 2; i++) { double e = (double)out[2 * i] * out[2 * i]; weight += e; sum += e * (double)i; }
        return weight > 0 ? sum / weight : -1.0;
    };
    double beats[] = {0.1};
    ea_set_beats(metronome, beats, 1);
    ea_set_click_gain(metronome, 1.0f);
    double clickCentre = centre(render(metronome, kRate / 2)) - 4410;  // its centre after its start
    ea_set_rate(music, 0.5);
    ea_set_rate(metronome, 0.5);
    ea_seek(metronome, 0);
    double song = centre(render(music, kRate / 2)) - 441;  // the 10 ms hit lasts 20 ms at half speed: its start
    double click = centre(render(metronome, kRate / 2)) - clickCentre;
    std::printf("slow: the hit from %.0f, its click from %.0f\n", song, click);
    expect(song > 0 && click > 0 && std::fabs(song - click) < 441, "slow clicks: with the music at half speed, within 10 ms");
    ea_close(music);
    ea_close(metronome);
    std::filesystem::remove(hit);
    std::filesystem::remove(quiet);
}
}  // namespace

int main() {
#ifdef _WIN32
    _putenv_s("EINSPILA_AUDIO_NULL", "1");
#else
    setenv("EINSPILA_AUDIO_NULL", "1", 1);
#endif
    peaks();
    loop();
    metronome();
    countIn();
    eq();
    slowClicks();
    std::printf("%s\n", failures ? "FAILED" : "all right");
    return failures ? 1 : 0;
}
