// ea_peaks on a generated 16-bit WAV with a Cyrillic name (Windows opens it through UTF-16): one second at 0.5,
// one at 0.25, so two peaks are those levels. No output device is needed. Exit code 0 when right.
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <vector>

#include "einspila_audio.h"

int main() {
    const int rate = 44100, frames = 2 * rate;
    auto path = std::filesystem::temp_directory_path() / std::filesystem::u8path(u8"Тест — stem.wav");
    {
        std::ofstream file(path, std::ios::binary);
        auto u32 = [&](uint32_t v) { file.write((const char *)&v, 4); };
        auto u16 = [&](uint16_t v) { file.write((const char *)&v, 2); };
        file.write("RIFF", 4); u32(36 + frames * 4); file.write("WAVEfmt ", 8); u32(16); u16(1); u16(2);
        u32(rate); u32(rate * 4); u16(4); u16(16); file.write("data", 4); u32(frames * 4);
        for (int i = 0; i < frames; i++) {
            double level = i < rate ? 0.5 : 0.25;
            auto sample = (int16_t)std::lround(level * 32767 * std::sin(2 * 3.14159265358979 * 441 * i / rate));
            file.write((const char *)&sample, 2);
            file.write((const char *)&sample, 2);
        }
    }
    std::vector<float> peaks(2);
    int count = ea_peaks(path.u8string().c_str(), 2, peaks.data());
    std::filesystem::remove(path);
    std::printf("peaks %d: %.4f %.4f\n", count, count > 0 ? peaks[0] : -1.0f, count > 1 ? peaks[1] : -1.0f);
    return count == 2 && std::fabs(peaks[0] - 0.5f) < 0.001f && std::fabs(peaks[1] - 0.25f) < 0.001f ? 0 : 1;
}
