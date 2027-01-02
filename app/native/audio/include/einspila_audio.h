/* Einspila's audio core (docs/NATIVE.md): plays a project's stems from their files, mixed, at any speed with the
 * pitch kept. C API, so Kotlin reaches it through JNI (desktop, Android) and cinterop (iOS). Not thread-safe: call it
 * from one thread; it runs its own reader and audio threads. */
#ifndef EINSPILA_AUDIO_H
#define EINSPILA_AUDIO_H

#ifdef __cplusplus
extern "C" {
#endif

#if defined(_WIN32)
#define EA_API __declspec(dllexport)
#else
#define EA_API __attribute__((visibility("default")))
#endif

typedef struct ea_player ea_player;

/* Opens the stems (FLAC or WAV, all of one length and rate) and the output device; NULL with the reason in `error`. */
EA_API ea_player *ea_open(const char *const *paths, int count, char *error, int error_size);
EA_API void ea_close(ea_player *player);
EA_API void ea_play(ea_player *player);
EA_API void ea_pause(ea_player *player);
EA_API void ea_seek(ea_player *player, double seconds);
/* 0.25–1.5; 1 plays the stems as they are, other speeds go through Signalsmith Stretch (pitch kept). */
EA_API void ea_set_rate(ea_player *player, double rate);
/* 0–2 for one stem; the change is heard within one audio block at 100 %, within the stretch's latency otherwise. */
EA_API void ea_set_gain(ea_player *player, int stem, float gain);
EA_API double ea_position(ea_player *player);
EA_API double ea_duration(ea_player *player);
/* The output's buffering as the device reports it, in seconds. */
EA_API double ea_output_latency(ea_player *player);
/* A loop from `start` to `end` seconds, played gaplessly; end <= start: none. A position past its end moves into it. */
EA_API void ea_set_loop(ea_player *player, double start, double end);
/* The song's beats in seconds (sorted; count 0: no metronome): a click sounds on each beat as it is heard. */
EA_API void ea_set_beats(ea_player *player, const double *seconds, int count);
/* The clicks' volume, 0–2 (the metronome's and the count-in's; 0.5 is about as loud as a song). */
EA_API void ea_set_click_gain(ea_player *player, float gain);
/* Pauses and prepares a count-in for the next ea_play: clicks at `clicks` seconds after it, the stems from `start`
 * seconds after it. A seek drops it. */
EA_API void ea_count_in(ea_player *player, const double *clicks, int count, double start);
/* One stem's EQ: `count` bands of 4 floats each: type (0 low shelf, 1 bell, 2 high shelf), frequency Hz, gain dB, Q
 * (bells only), as Web Audio's BiquadFilterNode; bands at 0 dB are skipped, count 0 turns it off. */
EA_API void ea_set_eq(ea_player *player, int stem, const float *bands, int count);
/* Tests only: `frames` frames of what the device would play, into `out` (interleaved stereo), without a device
 * (open with EINSPILA_AUDIO_NULL set, do not ea_play). */
EA_API void ea_render(ea_player *player, float *out, int frames);

/* The peak of each of `points` equal parts of a file (0–1, both channels), as the app's waveform files; the count
 * written, or -1 when the file cannot be read. */
EA_API int ea_peaks(const char *path, int points, float *out);

#ifdef __cplusplus
}
#endif

#endif
