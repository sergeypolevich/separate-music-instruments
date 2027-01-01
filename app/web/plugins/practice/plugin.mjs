// Practice (version 24): play your part along with the song. A target button in a stem row picks the stem you
// play (you mute it yourself with M); a mixer row «You» under that stem (ctx.addTrack) shows your audio input on
// the stems' time scale, drawn as it arrives, and plays your last take through its own volume, S, M and EQ.
// The stems play through the decoded engine while practising, so a captured frame's AudioContext time maps to the
// song second heard then (ctx.songTimeAt); the input is placed earlier by the measured latency (the latency tuner).

export const PEAK = 0.001;  // the take's peaks: one a millisecond of song
export const COLUMN = 2;  // screen pixels between points of the take's outline (version 26: bars of 1 or 4 looked busy or coarse)

// A latency per input and output name; lastLatency, the last measured or set, for a pair never measured.
export function choice(settings = {}) {
  const latency = settings.latency && typeof settings.latency === "object" ? settings.latency : {};
  const last = Number.isFinite(settings.lastLatency) ? settings.lastLatency : null;
  const old = Object.values(latency).filter(Number.isFinite);
  return {
    input: typeof settings.input === "string" ? settings.input : "",
    // before version 26 the keys held the output's group, a new number each session: only the last value is kept
    latency: last === null ? {} : latency,
    lastLatency: last === null && old.length ? old[old.length - 1] : last,
  };
}

export function latencyOf(settings, key) {
  return Number.isFinite(settings.latency[key]) ? settings.latency[key] : settings.lastLatency;
}

// The song seconds a captured block covers: it was heard `lag` (the measured latency) before the AudioContext saw it.
// null when the song was not playing on (paused, a seek or the loop's jump back).
export function blockTimes(frame, length, rate, lag, songTimeAt) {
  const from = songTimeAt(frame / rate - lag), to = songTimeAt((frame + length) / rate - lag);
  return from === null || to === null || !(to > from) || to - from > 1 ? null : { from, to };
}

// The loudest peak under each of `width` columns showing song seconds view.start to view.end (-1: nothing heard).
export function columnPeaks(peaks, step, view, width) {
  const out = new Float32Array(width).fill(-1), perColumn = (view.end - view.start) / width;
  for (let x = 0; x < width; x++) {
    const from = Math.max(0, Math.floor((view.start + x * perColumn) / step));
    const to = Math.min(peaks.length, Math.max(from + 1, Math.ceil((view.start + (x + 1) * perColumn) / step)));
    for (let i = from; i < to; i++) if (peaks[i] > out[x]) out[x] = peaks[i];
  }
  return out;
}

// The columns of `step` pixels over a canvas `width` wide showing song seconds view.start to view.end, on a grid fixed
// in song time (version 31): while the view follows the playhead by fractions of a pixel, each column keeps its
// milliseconds, so its peak does not change from frame to frame. `left`: the first column's place in pixels (≤ 0).
export function columnGrid(view, width, step) {
  const perColumn = ((view.end - view.start) * step) / width, first = Math.floor(view.start / perColumn);
  const count = Math.ceil(width / step) + 1, start = first * perColumn;
  return { view: { start, end: start + count * perColumn }, count, left: ((start - view.start) / perColumn) * step };
}

// The take's outline: a filled shape, symmetric around `mid`, through one point every `step` pixels from `left`
// (columns[x] its height), smooth between them by quadratic curves through the midpoints; a column with nothing heard
// (-1) breaks it.
export function outline(context2d, columns, step, mid, size, left = 0) {
  let run = [];
  const close = () => {
    if (!run.length) return;
    const half = (i) => size(run[i][1]);
    context2d.beginPath();
    context2d.moveTo(run[0][0], mid - half(0));
    for (let i = 1; i < run.length; i++) context2d.quadraticCurveTo(run[i - 1][0], mid - half(i - 1), (run[i - 1][0] + run[i][0]) / 2, mid - (half(i - 1) + half(i)) / 2);
    const end = run.length - 1;
    context2d.lineTo(run[end][0], mid - half(end));
    context2d.lineTo(run[end][0], mid + half(end));
    for (let i = end; i > 0; i--) context2d.quadraticCurveTo(run[i][0], mid + half(i), (run[i][0] + run[i - 1][0]) / 2, mid + (half(i) + half(i - 1)) / 2);
    context2d.lineTo(run[0][0], mid + half(0));
    context2d.fill();
    run = [];
  };
  for (let x = 0; x < columns.length; x++) {
    if (columns[x] < 0) close();
    else run.push([left + x * step + step / 2, columns[x]]);
  }
  close();
}

// A block of input heard from song second `from` to `to` raises the peaks of the buckets it covers (-1: nothing yet).
export function addPeaks(peaks, bucket, from, to, samples) {
  const step = (to - from) / samples.length;
  let index = -1;
  for (let i = 0; i < samples.length; i++) {
    const at = Math.floor((from + i * step) / bucket);
    if (at < 0 || at >= peaks.length) continue;
    if (at !== index) {
      index = at;
      if (peaks[at] < 0) peaks[at] = 0;
    }
    const value = Math.abs(samples[i]);
    if (value > peaks[at]) peaks[at] = value;
  }
}

// Runs of input in song time: a block that follows the last one at the same speed goes on its run, else (a seek, a
// speed change) starts a new one, so each run is stretched to song time by one factor.
export function addToRuns(runs, from, to, samples) {
  const last = runs[runs.length - 1], step = (to - from) / samples.length;
  if (last && Math.abs(from - last.to) < 0.005 && Math.abs(step / last.step - 1) < 0.01) {
    last.chunks.push(samples);
    last.to = to;
  } else runs.push({ from, to, step, chunks: [samples] });
}

// A run's samples in one array (a loaded take has them already).
export function samplesOf(run) {
  if (run.samples) return run.samples;
  const samples = new Float32Array(run.chunks.reduce((sum, chunk) => sum + chunk.length, 0));
  let at = 0;
  for (const chunk of run.chunks) { samples.set(chunk, at); at += chunk.length; }
  return samples;
}

// A take's run as a 16-bit mono WAV file, and back.
export function wavBytes(samples, rate) {
  const bytes = new ArrayBuffer(44 + samples.length * 2), view = new DataView(bytes);
  const text = (at, value) => [...value].forEach((char, i) => view.setUint8(at + i, char.charCodeAt(0)));
  text(0, "RIFF"); view.setUint32(4, 36 + samples.length * 2, true); text(8, "WAVE");
  text(12, "fmt "); view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, 1, true);
  view.setUint32(24, rate, true); view.setUint32(28, rate * 2, true); view.setUint16(32, 2, true); view.setUint16(34, 16, true);
  text(36, "data"); view.setUint32(40, samples.length * 2, true);
  samples.forEach((value, i) => view.setInt16(44 + i * 2, Math.round(Math.max(-1, Math.min(1, value)) * 32767), true));
  return bytes;
}

export function wavSamples(bytes) {
  const view = new DataView(bytes), count = Math.floor((bytes.byteLength - 44) / 2), samples = new Float32Array(count);
  for (let i = 0; i < count; i++) samples[i] = view.getInt16(44 + i * 2, true) / 32767;
  return samples;
}

// One gain for the whole take (version 31): the stem's level over the take's where the take is heard (50 ms windows
// above -54 dBFS), so a raw microphone is as loud as the mastered song. Never lowered, at most +30 dB.
export function matchGain(take, stem, rate) {
  const size = Math.max(1, Math.round(0.05 * rate));
  let ours = 0, theirs = 0;
  for (let at = 0; at + size <= take.length; at += size) {
    let a = 0, b = 0;
    for (let i = at; i < at + size; i++) {
      a += take[i] * take[i];
      b += (stem[i] || 0) * (stem[i] || 0);
    }
    if (a / size < 0.002 ** 2) continue;
    ours += a;
    theirs += b;
  }
  return ours && theirs ? Math.min(31.6, Math.max(1, Math.sqrt(theirs / ours))) : 1;
}

// The take as heard (version 31): raised by `gain`, through the compressor when it is on (threshold -24 dB, ratio 4,
// attack 10 ms, release 200 ms, +10 dB make-up), then a limiter at -1 dBFS. Computed on the recorded sound, which is
// known ahead, so neither moves it in time (a live DynamicsCompressorNode delays its output by about 6 ms).
export function processTake(samples, rate, gain, compress) {
  const out = new Float32Array(samples.length);
  const attack = Math.exp(-1 / (0.01 * rate)), release = Math.exp(-1 / (0.2 * rate));
  const threshold = 10 ** (-24 / 20), makeup = 10 ** (10 / 20);
  let level = 0;
  for (let i = 0; i < samples.length; i++) {
    let value = samples[i] * gain;
    if (compress) {
      const size = Math.abs(value);
      level = size > level ? attack * level + (1 - attack) * size : release * level + (1 - release) * size;
      value *= (level > threshold ? threshold * Math.sqrt(Math.sqrt(level / threshold)) / level : 1) * makeup;
    }
    out[i] = value;
  }
  return limit(out, rate);
}

// A look-ahead limiter: the gain each sample needs to stay under the ceiling, the least of it within 5 ms either side,
// averaged over 5 ms (so it falls before a peak and never rises above what the peak needs), rising back over 100 ms.
export function limit(samples, rate, ceilingDb = -1) {
  const ceiling = 10 ** (ceilingDb / 20), ahead = Math.max(1, Math.round(0.005 * rate)), n = samples.length;
  const least = new Float32Array(n), queue = new Int32Array(n);
  let head = 0, tail = 0;
  for (let i = 0; i < n + ahead; i++) {  // the loudest sample over [i - ahead, i + ahead], a monotonic queue
    if (i < n) {
      const size = Math.abs(samples[i]);
      while (tail > head && Math.abs(samples[queue[tail - 1]]) <= size) tail--;
      queue[tail++] = i;
    }
    const at = i - ahead;
    if (at < 0) continue;
    while (queue[head] < at - ahead) head++;
    const peak = Math.abs(samples[queue[head]]);
    least[at] = peak > ceiling ? ceiling / peak : 1;
  }
  const back = Math.exp(-1 / (0.1 * rate));
  let sum = 0, gain = 1;
  for (let i = 0; i < n; i++) {
    sum += least[i] - (i >= ahead ? least[i - ahead] : 1);  // the mean of the last `ahead` values (1 before the start)
    const target = Math.min(1, (sum + ahead) / ahead);
    gain = target < gain ? target : back * gain + (1 - back) * target;
    samples[i] *= gain;
  }
  return samples;
}

// The input and output a latency belongs to: another interface or headphones need their own measurement.
export function latencyKey(input, output) {
  return `${input || "default"}>${output || "default"}`;
}

// Samples at another rate, by straight lines between them (enough for finding notes; the take as heard is not this).
export function resampled(samples, from, to) {
  if (from === to) return samples;
  const out = new Float32Array(Math.round((samples.length * to) / from)), ratio = from / to;
  for (let i = 0; i < out.length; i++) {
    const x = i * ratio, k = Math.floor(x), a = samples[k] || 0, b = samples[Math.min(samples.length - 1, k + 1)] || 0;
    out[i] = a + (b - a) * (x - k);
  }
  return out;
}

// Version 33: a judged take (accuracy.mjs) on the page.
const NAMES = ["C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B"];
export const noteName = (midi) => `${NAMES[((midi % 12) + 12) % 12]}${Math.floor(midi / 12) - 1}`;

// What a stretch of a judged take ({notes, missed}) says: notes played, the share on time, their mean offset in real
// ms (ahead < 0 < behind), the original notes missed, and the wrong ones.
export function spanScore({ notes, missed }, start, end) {
  const inside = notes.filter((n) => n.at >= start && n.at < end), good = inside.filter((n) => n.grade === "good").length;
  return {
    played: inside.length,
    onTime: inside.length ? good / inside.length : null,
    meanMs: inside.length ? inside.reduce((sum, n) => sum + n.ms, 0) / inside.length : 0,
    missed: missed.filter((m) => m.at >= start && m.at < end).length,
    wrong: inside.filter((n) => n.pitch && n.pitch.verdict === "wrong"),
  };
}

// The three worst stretches of whole bars lasting 4-8 s (6 s windows without bars) between `from` and `to`, none
// overlapping, in song order: a note off, missed or wrong counts 1, a little off 1/2, over the notes there (4 at least).
export function workOn(score, bars, from, to) {
  const windows = [];
  for (let i = 0; i + 1 < bars.length; i++) {
    let j = i + 1;
    while (j + 1 < bars.length && bars[j] - bars[i] < 4) j++;
    if (bars[j] - bars[i] >= 4 && bars[j] - bars[i] <= 8) windows.push([bars[i], bars[j]]);
  }
  if (!windows.length) for (let t = from; t + 6 <= to + 0.001; t += 1) windows.push([t, t + 6]);
  const rated = windows.filter(([a, b]) => a >= from - 0.5 && b <= to + 0.5).map(([start, end]) => {
    const span = spanScore(score, start, end), count = span.played + span.missed;
    const bad = span.missed + score.notes.filter((n) => n.at >= start && n.at < end)
      .reduce((sum, n) => sum + (n.grade === "off" ? 1 : n.grade === "near" ? 0.5 : 0) + (n.pitch?.verdict === "wrong" ? 1 : 0), 0);
    return { start, end, bad: count >= 4 ? bad / count : 0, ...span };
  }).filter((w) => w.bad > 0).sort((a, b) => b.bad - a.bad);
  const out = [];
  for (const w of rated) if (out.length < 3 && out.every((o) => w.end <= o.start || w.start >= o.end)) out.push(w);
  return out.sort((a, b) => a.start - b.start);
}

import { openTuner } from "./tuner.mjs";
import { judgeTake } from "./accuracy.mjs";
import { localDay, openProgress } from "./progress.mjs";

const TARGET = '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><circle cx="12" cy="12" r="8"/><circle cx="12" cy="12" r="3"/><path d="M12 2v3M12 19v3M2 12h3M19 12h3"/></svg>';
const ICONS = {
  record: '<svg class="icon" viewBox="0 0 24 24" aria-hidden="true" focusable="false"><circle cx="12" cy="12" r="6" fill="currentColor"/></svg>',
  latency: '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M10 2h4M12 14l3-3"/><circle cx="12" cy="14" r="8"/></svg>',
  // two arrows pressing a wave's height together
  compressor: '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M12 2v6M9 5l3 3 3-3M12 22v-6M9 19l3-3 3 3M3 12h18"/></svg>',
  save: '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M12 15V3M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5"/></svg>',
  progress: '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M4 20V10M10 20V4M16 20v-7M22 20H2"/></svg>',
  takes: '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><path d="M9 6h11M9 12h11M9 18h11M4 6h.01M4 12h.01M4 18h.01"/></svg>',
};
const captureModules = new WeakMap();  // AudioContext → the worklet module, added once
let openStreams = 0;  // inputs this plugin holds open now: a second one on the same device may fail

// After a failed start, what does open (each closed at once), so the log tells the device from the settings asked.
async function probeInputs(input) {
  const tries = [["same_input_plain", input ? { deviceId: { exact: input } } : true], ["default_plain", true]];
  const results = {};
  for (const [name, audio] of tries) {
    const started = performance.now();
    try {
      const stream = await navigator.mediaDevices.getUserMedia({ audio });
      const track = stream.getAudioTracks()[0];
      results[name] = { ok: true, label: track ? track.label : null, ms: Math.round(performance.now() - started),
        rate: (track && track.getSettings().sampleRate) || null };
      stream.getTracks().forEach((item) => item.stop());
    } catch (error) {
      results[name] = { ok: false, error: String((error && error.name) || "Error"), message: String((error && error.message) || error) };
    }
  }
  return results;
}

// The microphone permission as the browser has it now: granted, prompt (it will ask), denied, or unknown.
async function micPermission() {
  try {
    return (await navigator.permissions.query({ name: "microphone" })).state;
  } catch (_error) {
    return "unknown";
  }
}

// The inputs the browser lists; without the permission it hides their names (and often all but the default).
async function inputDevices() {
  try {
    return (await navigator.mediaDevices.enumerateDevices()).filter((device) => device.kind === "audioinput")
      .map((device) => ({ id: device.deviceId.slice(0, 8), label: device.label || null, group: device.groupId.slice(0, 8) }));
  } catch (error) {
    return String((error && error.name) || error);
  }
}

// The audio engine as it is: a suspended one plays nothing and its clock stands still.
const engineState = (audio) => ({ state: audio.state, rate: audio.sampleRate, time: Math.round(audio.currentTime * 1000) / 1000,
  base_ms: Math.round((audio.baseLatency || 0) * 10000) / 10, output_ms: Math.round((audio.outputLatency || 0) * 10000) / 10 });

function stylesheet(parent, add) {
  return add(parent, Object.assign(document.createElement("link"), { rel: "stylesheet", href: "plugins/practice/plugin.css" }));
}

// The chosen input's and the system's output's names: the latency changes with them (speakers, headphones), and
// unlike the device and group ids they stay the same from one session to the next.
async function deviceKey(input) {
  try {
    const devices = await navigator.mediaDevices.enumerateDevices();
    const name = (kind, id) => {
      const device = devices.find((item) => item.kind === kind && item.deviceId === id) || devices.find((item) => item.kind === kind);
      return (device && device.label) || "";
    };
    return latencyKey(name("audioinput", input || "default"), name("audiooutput", "default"));
  } catch (_error) {
    return latencyKey("", "");
  }
}

export async function project(ctx) {
  stylesheet(document.head, ctx.add);
  const track = ctx.addTrack({ name: "practice", label: ctx.t("You") });  // under the chosen stem
  track.place(-1);
  const lane = track.wave;
  lane.classList.add("practice-lane");
  const canvas = lane.appendChild(document.createElement("canvas"));
  canvas.setAttribute("aria-hidden", "true");
  track.left.classList.add("practice-left");
  const bar = track.left.insertBefore(document.createElement("div"), track.left.firstChild);  // a line over the name, S, M and EQ
  bar.className = "practice-bar";
  const record = bar.appendChild(document.createElement("button"));
  record.type = "button";
  record.className = "practice-record";
  record.dataset.action = "practice-record";
  record.setAttribute("aria-pressed", "false");
  record.innerHTML = ICONS.record;  // icons, the names for screen readers and in the tooltip
  record.title = ctx.t("Record your input while the song plays");
  record.setAttribute("aria-label", ctx.t("Record"));
  const measure = bar.appendChild(document.createElement("button"));
  measure.type = "button";
  measure.className = "practice-record practice-latency";
  measure.dataset.action = "practice-latency";
  const list = bar.appendChild(document.createElement("button"));  // last: on a narrow phone only it goes to a second line
  list.type = "button";
  list.className = "practice-record";
  list.dataset.action = "practice-takes";
  list.innerHTML = ICONS.takes;
  list.title = ctx.t("Your takes and what to work on");
  list.setAttribute("aria-label", ctx.t("Takes"));
  list.hidden = true;  // shown with a take
  // Version 26: one button in the take's waveform's top right corner, once there is a take, saves two FLAC files in
  // Music/Exports/ under one number: the song with the take as heard, and the take alone as recorded.
  const corner = lane.appendChild(document.createElement("div"));
  corner.className = "practice-exports";
  const keep = corner.appendChild(document.createElement("button"));
  keep.type = "button";
  keep.className = "practice-record";
  keep.dataset.action = "practice-save";
  keep.innerHTML = ICONS.save;
  keep.title = ctx.t("Save the song with your take, and your take alone as recorded, as FLAC files");
  keep.setAttribute("aria-label", ctx.t("Save as FLAC"));
  const haveTake = (has) => {
    corner.hidden = !has;
    list.hidden = !has;
    if (has) hear();
  };
  haveTake(false);
  const status = lane.appendChild(document.createElement("span"));  // over the waveform, only while it says something
  status.className = "practice-status";
  status.setAttribute("aria-live", "polite");
  // Version 33: how the shown take went, under the status; a tap on a bar of the take tells that bar (the card); the
  // takes, what to work on and the sections in a window (the list button)
  const scoreLine = lane.appendChild(document.createElement("div"));
  scoreLine.className = "practice-score";
  scoreLine.setAttribute("aria-live", "polite");
  const card = ctx.add(document.body, document.createElement("div"));  // over the page: the lane is too low for it
  card.className = "practice-bar-card";
  card.hidden = true;

  let settings = choice(ctx.settings);
  ctx.onSettings((values) => {
    settings = choice(values);
    if (measure.isConnected) showLatency();
  });
  const data = (await ctx.loadData()) || {};
  if (!ctx.current) return undefined;
  let stem = ctx.stems.findIndex((item) => item.name === data.stem);
  let take = null, takeMax = 0.05;  // the take's peaks (PEAK apart, made once the song's length is known)
  let capture = null;  // the recording's input: {key, close()}
  let measuredKey = null;  // the input and output of the last recording or measurement
  let runs = [];  // the take being recorded: [{from, to, chunks}]
  const takes = Array.isArray(data.takes) ? data.takes : [];  // saved: [{stem, at, runs: [{file, from, to}]}]
  let lastRuns = [];  // the last take of the chosen stem, to hear again: [{from, to, samples}]
  let shownRuns = null;  // the runs whose peaks the lane shows
  let takeLatency = 0, recordedLatency = 0;  // the latency the shown take was placed with; the recording's
  let shown = null;  // the saved take (an entry of `takes`) the lane shows, null for one not saved
  let score = null, scoring = 0;  // the shown take judged: {notes, missed, summary}; the last judging asked for
  let bars = [], beats = [];
  if (ctx.beats) ctx.beats().then((found) => { bars = (found && found.downbeats) || []; beats = (found && found.beats) || []; }).catch(() => {});
  // Practice time (version 33): the seconds the song plays, and of them recorded, sent every 30 s and on a pause.
  const progress = ctx.addHeader(document.createElement("button"));
  progress.type = "button";
  progress.className = "settings-link practice-progress-button";
  progress.dataset.action = "practice-progress";
  progress.innerHTML = ICONS.progress;
  progress.title = ctx.t("Practice time and progress");
  progress.setAttribute("aria-label", ctx.t("Progress"));
  ctx.on(progress, "click", () => openProgress(ctx, ctx.add));
  const counted = { playing: 0, recording: 0 };
  let tick = performance.now(), sentAt = tick;
  const sendPractice = (take = null, day = localDay()) => {
    const today = day === localDay(), tenth = (v) => (today ? Math.round(v * 10) / 10 : 0);  // a take of another day: its numbers alone
    const entry = { day, playing: tenth(counted.playing), recording: tenth(counted.recording) };
    sentAt = performance.now();
    if (!take && !entry.playing && !entry.recording) return;
    if (today) counted.playing = counted.recording = 0;
    ctx.practice.add(take ? { ...entry, take } : entry)
      .catch((error) => ctx.log("practice_time_failed", { message: String((error && error.message) || error) }, "warning"));
  };
  const counter = window.setInterval(() => {
    const now = performance.now(), seconds = Math.min(5, (now - tick) / 1000);  // a sleeping device adds nothing
    tick = now;
    if (ctx.playing) counted[capture ? "recording" : "playing"] += seconds;
    if (now - sentAt >= 30000 || (!ctx.playing && (counted.playing || counted.recording))) sendPractice();
  }, 1000);


  const buttons = ctx.stems.map((item, index) => {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "mixer-toggle practice-target";
    button.dataset.control = "practice";
    button.innerHTML = TARGET;
    button.setAttribute("aria-pressed", "false");
    const label = ctx.t("Practice with {stem}", { stem: item.label });
    button.title = label;
    button.setAttribute("aria-label", label);
    ctx.addStemControl(index, button);
    ctx.on(button, "click", () => {
      const next = stem === index ? -1 : index;
      data.stem = next < 0 ? null : ctx.stems[next].name;
      ctx.saveData(data);
      choose(next);
    });
    return button;
  });

  async function choose(index) {
    stem = index;
    runs = [];
    lastRuns = [];
    stopPlayer();
    haveTake(false);
    buttons.forEach((button, at) => button.setAttribute("aria-pressed", String(at === index)));
    track.place(index);
    ctx.setFollowLead(index >= 0 ? 0.6 : null);  // the take behind the playhead stays in sight while zoomed
    take = null;
    shown = null;
    score = null;
    scoring++;
    showScore();
    if (index < 0) {
      stopRecording();
      return;
    }
    takeMax = 0.05;
    shownRuns = null;
    loadLastTake(index);
  }

  async function loadLastTake(index) {
    const last = takes.filter((item) => item.stem === ctx.stems[index].name).at(-1);
    if (last) loadTake(last, index, false);
  }

  // A saved take onto the lane (`replace`: over the one shown, a take chosen in the list), then its judgement.
  async function loadTake(entry, index, replace) {
    if (!ctx.files) return;
    try {
      const loaded = [];
      for (const run of entry.runs) {
        const bytes = await ctx.files.load(run.file);
        loaded.push({ from: run.from, to: run.to, samples: wavSamples(bytes), rate: new DataView(bytes).getUint32(24, true) });
      }
      if (!ctx.current || stem !== index || (!replace && lastRuns.length)) return;  // another stem, or a newer take recorded meanwhile
      lastRuns = loaded;
      shown = entry;
      if (take) take.fill(-1);  // the next frame adds this take's peaks
      takeMax = 0.05;
      takeLatency = Number.isFinite(entry.latency) ? entry.latency : settings.lastLatency || 0;  // before version 26: the last one
      haveTake(true);
      showJudgement(entry, loaded, index);
    } catch (error) {
      ctx.log("take_load_failed", { message: String((error && error.message) || error) }, "warning");  // a file removed by hand
    }
  }

  // A take's judgement: kept with it once made (its numbers in the take's entry, the notes in a file), else made now.
  async function showJudgement(entry, runs, index) {
    if (entry && entry.score && entry.notes) {
      const ticket = ++scoring;
      try {
        const kept = JSON.parse(new TextDecoder().decode(await ctx.files.load(entry.notes)));
        if (ticket !== scoring || !ctx.current) return;
        score = { notes: kept.notes, missed: kept.missed, summary: entry.score };
        showScore();
        return;
      } catch (_error) {
        // its notes are gone: judged again
      }
    }
    judgeAndShow(entry, runs, index);
  }

  // The take judged in a worker against the chosen stem around it, on the beats pulled to the drums (when the song has
  // drums and they are not the part played).
  async function judgeAndShow(entry, runs, index) {
    const ticket = ++scoring, started = performance.now();
    score = null;
    showScore();
    scoreLine.textContent = ctx.t("Checking your take…");
    try {
      if (!(await ctx.precise())) return;
      const rate = ctx.audioContext.sampleRate, part = ctx.stems[index].name;
      const from = Math.max(0, Math.min(...runs.map((run) => run.from)) - 2), to = Math.max(...runs.map((run) => run.to)) + 2;
      const around = (samples) => ({ samples: samples.slice(Math.floor(from * rate), Math.ceil(to * rate)), rate, start: Math.floor(from * rate) / rate });
      const drums = ctx.stems.findIndex((item) => item.name === "drums");
      const input = {
        part,
        // at the stem's rate: the detectors' frames are counted in samples (a take kept from another device's rate)
        runs: runs.map((run) => {
          const samples = resampled(run.samples, run.rate || rate, rate);
          return { samples, rate, from: run.from, step: (run.to - run.from) / samples.length };
        }),
        stem: around(await ctx.stemSamples(index)),
        beats,
        drums: drums >= 0 && drums !== index ? around(await ctx.stemSamples(drums)) : null,
      };
      const result = await judgeAway(input);
      const s = result.summary, round = (v) => (v === null ? null : Math.round(v * 1000) / 1000);
      ctx.log("take_judged", { part, notes: result.notes.length, missed: result.missed.length, on_time: round(s.onTime), right_notes: round(s.rightNotes),
        all_played: round(s.allPlayed), shift_ms: Math.round(s.shiftMs), spread_ms: Math.round(s.spreadMs), steady: s.steady, ms: Math.round(performance.now() - started) });
      if (entry && ctx.files) {
        entry.notes = entry.notes || entry.runs[0].file.replace(/\.wav$/, "-notes.json");
        await ctx.files.save(entry.notes, new TextEncoder().encode(JSON.stringify({ notes: result.notes, missed: result.missed })));
        entry.score = s;
        await ctx.saveData(data);
        sendPractice({ at: entry.at, part, on_time: round(s.onTime), right_notes: round(s.rightNotes), all_played: round(s.allPlayed) }, localDay(new Date(entry.at)));
      }
      if (ticket !== scoring || !ctx.current) return;
      score = result;
      showScore();
    } catch (error) {
      ctx.log("take_judge_failed", { message: String((error && error.message) || error) }, "error");
      if (ticket === scoring && ctx.current) scoreLine.textContent = ctx.t("Your take could not be checked");
    }
  }

  const workers = new Set();
  function judgeAway(input) {
    const here = (reason) => {
      ctx.log("judge_worker_failed", { message: String((reason && reason.message) || reason) }, "warning");
      return judgeTake(input);  // an old WebView without module workers: on the page, which stops meanwhile
    };
    return new Promise((resolve, reject) => {
      let worker;
      try {
        worker = new Worker(new URL("./accuracy-worker.mjs", import.meta.url), { type: "module" });
      } catch (error) {
        resolve(here(error));
        return;
      }
      workers.add(worker);
      const done = () => { worker.terminate(); workers.delete(worker); };
      worker.onmessage = ({ data: out }) => { done(); resolve(out); };
      worker.onerror = (event) => {
        done();
        try { resolve(here(event.message || "worker error")); } catch (error) { reject(error); }
      };
      worker.postMessage(input);
    });
  }

  const percent = (value) => (value === null || value === undefined ? "–" : `${Math.round(value * 100)}%`);
  // The numbers of a judgement in a line; `numbers`: the summary.
  const scoreText = (numbers) => [ctx.t("On time {percent}", { percent: percent(numbers.onTime) }),
    ...(numbers.rightNotes === null ? [] : [ctx.t("Right notes {percent}", { percent: percent(numbers.rightNotes) })]),
    ctx.t("All played {percent}", { percent: percent(numbers.allPlayed) })].join(" · ");
  // A whole take early or late by much the same: the latency was likely measured with another setup.
  function steadyHint(numbers) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "practice-steady";
    const ms = Math.round(Math.abs(numbers.shiftMs));
    button.textContent = numbers.shiftMs < 0
      ? ctx.t("Everything is on average {ms} ms early. Measure the latency again", { ms })
      : ctx.t("Everything is on average {ms} ms late. Measure the latency again", { ms });
    button.addEventListener("click", () => measure.click());
    return button;
  }
  function showScore() {
    scoreLine.replaceChildren();
    card.hidden = true;
    if (!score) return;
    scoreLine.append(Object.assign(document.createElement("span"), { textContent: scoreText(score.summary) }));
    if (score.summary.steady) scoreLine.append(steadyHint(score.summary));
  }

  // The take's peaks, once the song's length is known (the stems' metadata).
  const takePeaks = () => {
    if (!take && stem >= 0 && ctx.duration > 0) take = new Float32Array(Math.ceil(ctx.duration / PEAK) + 1).fill(-1);
    return take;
  };
  const latency = () => (capture ? Number(latencyOf(settings, capture.key)) || 0 : 0);

  function onBlock({ data: block }) {
    const peaks = takePeaks();
    if (!peaks || !ctx.playing) return;
    const times = blockTimes(block.frame, block.samples.length, ctx.audioContext.sampleRate, latency(), ctx.songTimeAt);
    if (!times) return;
    const { from, to } = times;
    if (!runs.length) {  // a new take (each play while recording is on): the lane shows only what is recorded now
      peaks.fill(-1);
      takeMax = 0.05;
    }
    addPeaks(peaks, PEAK, from, to, block.samples);
    addToRuns(runs, from, to, block.samples);
    for (const value of block.samples) if (Math.abs(value) > takeMax) takeMax = Math.abs(value);
  }

  // The audio input in blocks of {frame, samples} (capture.js) on the AudioContext the song plays on, without the
  // browser's echo cancellation, noise suppression and gain control (they delay and change the sound).
  // Each step is logged (logs/app.jsonl, events practice_input_*): the permission before and after the browser
  // was asked, how long it took, the device asked for and the one opened, the engine's state.
  async function openInput(onBlock, why) {
    const audio = ctx.audioContext, started = performance.now();
    const asked = { why, input: settings.input ? settings.input.slice(0, 8) : "default", permission: await micPermission(), engine: engineState(audio) };
    ctx.log("input_requested", asked);
    let stream, step = "worklet";
    const constraints = { deviceId: settings.input ? { exact: settings.input } : undefined,
      echoCancellation: false, noiseSuppression: false, autoGainControl: false, channelCount: 1 };
    try {
      if (!captureModules.has(audio)) captureModules.set(audio, audio.audioWorklet.addModule("plugins/practice/capture.js"));
      await captureModules.get(audio);
      step = "getUserMedia";
      stream = await navigator.mediaDevices.getUserMedia({ audio: constraints });
    } catch (error) {
      if (step === "worklet") captureModules.delete(audio);  // a failed module load is tried again next time
      const name = String((error && error.name) || "Error");
      ctx.log("input_failed", { why, step, error: name, message: String((error && error.message) || error),
        constraint: (error && error.constraint) || null, ms: Math.round(performance.now() - started),
        asked: { ...constraints, deviceId: settings.input ? settings.input.slice(0, 8) : "default" }, open_streams: openStreams,
        permission: await micPermission(), devices: await inputDevices(), engine: engineState(audio),
        probes: step === "getUserMedia" && name !== "NotAllowedError" && name !== "SecurityError" ? await probeInputs(settings.input) : null }, "error");
      throw error;
    }
    openStreams++;
    const key = await deviceKey(settings.input);
    const track = stream.getAudioTracks()[0], got = (track && track.getSettings && track.getSettings()) || {};
    ctx.log("input_opened", { why, ms: Math.round(performance.now() - started), permission: await micPermission(),
      label: track ? track.label : null, device: (got.deviceId || "").slice(0, 8), rate: got.sampleRate || null,
      channels: got.channelCount || null, latency_ms: got.latency ? Math.round(got.latency * 10000) / 10 : null,
      echo: got.echoCancellation ?? null, noise: got.noiseSuppression ?? null, gain: got.autoGainControl ?? null,
      open_streams: openStreams, muted: track ? track.muted : null, state: track ? track.readyState : null, engine: engineState(audio), devices: await inputDevices() });
    if (track) {
      track.addEventListener("ended", () => ctx.log("input_ended", { why, label: track.label }, "warning"));
      track.addEventListener("mute", () => ctx.log("input_muted", { why, label: track.label }, "warning"));
      track.addEventListener("unmute", () => ctx.log("input_unmuted", { why, label: track.label }));
    }
    const source = audio.createMediaStreamSource(stream);
    const node = new AudioWorkletNode(audio, "practice-capture");
    const sink = audio.createGain();  // silent: Chrome runs a worklet only while it leads to the output
    sink.gain.value = 0;
    source.connect(node).connect(sink).connect(audio.destination);
    node.port.onmessage = onBlock;
    measuredKey = key;
    showLatency();
    let closed = false;
    return {
      key,
      close() {
        if (closed) return;
        closed = true;
        openStreams--;
        ctx.log("input_closed", { why, seconds: Math.round(performance.now() - started) / 1000, open_streams: openStreams, engine: engineState(audio) });
        node.port.onmessage = null;
        source.disconnect();
        node.disconnect();
        sink.disconnect();
        stream.getTracks().forEach((track) => track.stop());
      },
    };
  }

  async function startRecording() {
    record.setAttribute("aria-pressed", "true");
    silence.gain.value = 0;  // the last take is not heard while recording
    status.textContent = ctx.t("Preparing…");
    try {
      ctx.log("recording_requested", { stem: stem >= 0 ? ctx.stems[stem].name : null, playing: ctx.playing, engine: engineState(ctx.audioContext) });
      const precise = await ctx.precise();
      if (!precise || !ctx.current) {
        ctx.log("recording_not_started", { precise: Boolean(precise), current: Boolean(ctx.current) }, "warning");
        return;
      }
      const opened = await openInput(onBlock, "recording");
      if (!ctx.current || record.getAttribute("aria-pressed") !== "true") {
        opened.close();
        return;
      }
      capture = opened;
      scoreLine.hidden = true;  // the shown take's judgement waits under the new recording
      card.hidden = true;
      recordedLatency = latency();
      if (take) take.fill(-1);  // a new take starts on an empty lane; the last one is silent and hidden meanwhile
      takeMax = 0.05;
      shownRuns = lastRuns;
      showStatus();
    } catch (error) {
      ctx.log("recording_failed", { error: String((error && error.name) || "Error"), message: String((error && error.message) || error) }, "error");
      record.setAttribute("aria-pressed", "false");
      silence.gain.value = 1;
      status.textContent = error && error.name === "NotAllowedError"
        ? ctx.t("The browser did not allow the audio input")
        : ctx.t("The audio input did not start: {error}", { error: (error && error.message) || error });
    }
  }

  function stopRecording() {
    record.setAttribute("aria-pressed", "false");
    silence.gain.value = 1;
    if (capture) capture.close();
    capture = null;
    scoreLine.hidden = false;
    status.textContent = "";
    finishTake();
    if (take) take.fill(-1);  // the last take shows again (the next frame adds its peaks)
    takeMax = 0.05;
    shownRuns = null;
  }

  // A take ends when the song stops or recording is turned off: kept to hear again, saved and judged.
  function finishTake() {
    const recorded = runs, chosen = stem;
    runs = [];
    if (chosen >= 0) ctx.log("take_ended", { stem: ctx.stems[chosen].name, runs: recorded.length,
      seconds: Math.round(recorded.reduce((sum, run) => sum + run.to - run.from, 0) * 100) / 100, peak: Math.round(takeMax * 1000) / 1000 });
    if (!recorded.length || chosen < 0) return;
    lastRuns = recorded.map((run) => ({ from: run.from, to: run.to, samples: samplesOf(run), rate: ctx.audioContext.sampleRate }));
    takeLatency = recordedLatency;
    shownRuns = lastRuns;
    shown = null;
    haveTake(true);
    const judged = lastRuns;
    saveTake(judged, ctx.stems[chosen].name).then((entry) => {
      if (entry && lastRuns === judged) shown = entry;
      if (lastRuns === judged && stem === chosen) judgeAndShow(entry, judged, chosen);
    });
  }
  let wasPlaying = false;

  // The take's runs as WAV files; older takes go when the plugin's space (100 MB a project) would overflow, except
  // those kept with ★. Resolves the take's entry, or null.
  async function saveTake(saved, stemName) {
    if (!ctx.files) return null;
    const stamp = Date.now();
    const files = saved.map((run, k) => ({ name: `take-${stamp}-${k}.wav`, bytes: wavBytes(run.samples, Math.round(run.rate || ctx.audioContext.sampleRate)) }));
    const size = files.reduce((sum, file) => sum + file.bytes.byteLength, 0);
    try {
      const { files: stored, limit_bytes: limit } = await ctx.files.list();
      if (size > limit) throw new Error("too large");
      let used = stored.reduce((sum, file) => sum + file.bytes, 0);
      const sizes = Object.fromEntries(stored.map((file) => [file.name, file.bytes]));
      while (used + size > limit) {
        const oldest = takes.findIndex((item) => !item.keep);
        if (oldest < 0) throw new Error("the kept takes fill the space");
        const [gone] = takes.splice(oldest, 1);
        for (const name of [...gone.runs.map((run) => run.file), gone.notes].filter((name) => name && sizes[name] !== undefined)) {
          used -= sizes[name];
          await ctx.files.remove(name);
        }
      }
      for (const file of files) await ctx.files.save(file.name, file.bytes);
      const longest = saved.reduce((a, b) => (b.to - b.from > a.to - a.from ? b : a));
      const entry = { stem: stemName, at: new Date(stamp).toISOString(), latency: recordedLatency,
        speed: (longest.to - longest.from) / (longest.samples.length / (longest.rate || ctx.audioContext.sampleRate)),
        runs: saved.map((run, k) => ({ file: files[k].name, from: run.from, to: run.to })) };
      takes.push(entry);
      data.takes = takes;
      await ctx.saveData(data);
      ctx.log("take_saved", { files: files.length, bytes: size, kept: takes.length });
      return entry;
    } catch (error) {
      ctx.log("take_save_failed", { bytes: size, message: String((error && error.message) || error) }, "error");
      if (ctx.current) status.textContent = ctx.t("The take could not be saved");
      return null;
    }
  }

  // The last take plays with the stems on their decoded engines (version 31): a run recorded at another speed is first
  // stretched to song time, so it keeps its pitch at every speed. Silent while recording; the row's M silences it.
  let along = null, sound = null, hearing = 0, heard = Promise.resolve();  // sound: {song, gain, heard} of the last take
  const silence = ctx.audioContext.createGain();
  silence.connect(track.input);  // the row's volume, S, M and EQ, then the master
  function stopPlayer() {
    hearing++;
    if (along) along.stop();
    along = null;
    sound = null;
  }
  function hear() {
    stopPlayer();
    const ticket = hearing, runs = lastRuns, index = stem;
    if (!runs.length || index < 0) return;
    heard = (async () => {
      try {
        await ctx.precise();
        const song = await ctx.songTake(runs);
        const gain = matchGain(song, await ctx.stemSamples(index), ctx.audioContext.sampleRate);
        if (ticket !== hearing || !ctx.current) return undefined;
        sound = { song, gain };
        ctx.log("take_level", { db: Math.round(200 * Math.log10(gain)) / 10, compressor: Boolean(data.compress) });
        await play(ticket);
      } catch (error) {
        ctx.log("take_play_failed", { message: String((error && error.message) || error) }, "warning");
      }
      return undefined;
    })();
  }
  // The take as heard now (its level, the compressor, the limiter) on the engines; the one before goes once it plays.
  // Computed in a worker, so the page never stops; only the last asked for (the compressor pressed twice) plays.
  // Where a module worker cannot start (an old phone WebView), on the page as before: a second's pause, same sound.
  let asking = 0;
  function processAway(song, gain, compress) {
    const rate = ctx.audioContext.sampleRate, here = (reason) => {
      ctx.log("take_worker_failed", { message: String((reason && reason.message) || reason) }, "warning");
      return processTake(song, rate, gain, compress);
    };
    return new Promise((resolve) => {
      let worker;
      try {
        worker = new Worker(new URL("./take-worker.mjs", import.meta.url), { type: "module" });
      } catch (error) {
        resolve(here(error));
        return;
      }
      worker.onmessage = ({ data: out }) => { worker.terminate(); resolve(out); };
      worker.onerror = (event) => { worker.terminate(); resolve(here(event.message || "worker error")); };
      worker.postMessage({ song, rate, gain, compress });
    });
  }
  async function play(ticket) {
    const asked = ++asking, current = sound;
    const out = await processAway(current.song, current.gain, Boolean(data.compress));
    if (ticket !== hearing || asked !== asking || !ctx.current) return undefined;
    current.heard = out;
    const handle = await ctx.playAlong(out, silence);
    if (ticket !== hearing || asked !== asking || !ctx.current) return handle && handle.stop();
    const before = along;
    along = handle;
    if (before) before.stop();
    return undefined;
  }

  // The compressor (version 31): a button on the «You» row, off until pressed, kept with the project.
  const squeeze = document.createElement("button");
  squeeze.type = "button";
  squeeze.className = "mixer-toggle practice-compressor";
  squeeze.dataset.control = "compressor";
  squeeze.innerHTML = ICONS.compressor;
  squeeze.title = ctx.t("Compressor");
  squeeze.setAttribute("aria-label", ctx.t("Compressor: {stem}", { stem: ctx.t("You") }));
  squeeze.setAttribute("aria-pressed", String(Boolean(data.compress)));
  ctx.addStemControl(track.index, squeeze);
  ctx.on(squeeze, "click", () => {
    data.compress = !data.compress;
    squeeze.setAttribute("aria-pressed", String(data.compress));
    ctx.saveData(data);
    if (sound) heard = play(hearing).catch((error) => ctx.log("take_play_failed", { message: String((error && error.message) || error) }, "warning"));
  });

  // Another latency moves the take shown: what was placed `lag` earlier goes where the new value puts it, also on disk.
  // shortcut: exact for a take recorded at 100 % speed (slower, it moves by the change in song seconds at that speed).
  function moveTake(value) {
    const delta = takeLatency - value;
    takeLatency = value;
    if (!delta || !lastRuns.length || stem < 0) return;
    lastRuns = lastRuns.map((run) => ({ ...run, from: run.from + delta, to: run.to + delta }));
    if (take) take.fill(-1);  // the next frame adds the moved runs' peaks
    hear();
    const saved = shown;
    if (saved) {
      saved.runs.forEach((run) => { run.from += delta; run.to += delta; });
      saved.latency = value;
      delete saved.score;  // judged again where it now is
      ctx.saveData(data);
    }
    judgeAndShow(saved, lastRuns, stem);
  }

  function showStatus() {
    if (!capture) return;
    status.textContent = latencyOf(settings, capture.key) === null ? ctx.t("Latency not measured") : "";
  }

  // The latency of the input and output in use (known after the first recording or measurement).
  function showLatency() {
    const value = measuredKey && latencyOf(settings, measuredKey);
    measure.innerHTML = ICONS.latency;
    measure.toggleAttribute("data-measured", Boolean(value));
    if (value) measure.append(`${ctx.formatDecimal(Math.round(value * 10000) / 10)} ms`);
    measure.title = ctx.t("Measure the delay of your input and output");
    measure.setAttribute("aria-label", value
      ? ctx.t("Latency {latency}", { latency: `${ctx.formatDecimal(Math.round(value * 10000) / 10)} ms` })
      : ctx.t("Measure latency"));
  }
  showLatency();
  deviceKey(settings.input).then((key) => {  // the key before any recording: the chosen input and the system's output now
    if (measuredKey === null && ctx.current) measuredKey = key;
    showLatency();
  });
  ctx.on(measure, "click", () => {
    stopRecording();
    openTuner(ctx, {
      openInput: (onBlock) => openInput(onBlock, "tuner"),
      engineState,
      known: measuredKey ? latencyOf(settings, measuredKey) : null,
      key: measuredKey || latencyKey("", ""),
      save: (key, seconds) => {
        const value = Math.round(seconds * 100000) / 100000;
        settings.latency = { ...settings.latency, [key]: value };
        settings.lastLatency = value;
        ctx.saveSettings({ ...settings });
        moveTake(value);
        showLatency();
      },
    });
  });

  // The mix as heard, then the take as recorded under the mix's number, rendered by the app and kept as FLAC; the
  // folder opens once, at the take; what happened shows over the lane.
  async function exportTake() {
    if (!lastRuns.length || keep.disabled) return;
    keep.disabled = true;
    const say = (text) => {
      status.textContent = text;
      window.setTimeout(() => { if (status.textContent === text) status.textContent = ""; }, 8000);
    };
    status.textContent = ctx.t("Saving…");
    try {
      await heard;  // the take on song time, stretched where it was recorded at another speed
      const whole = (samples) => [{ from: 0, to: samples.length / ctx.audioContext.sampleRate, samples }];
      // the mix with the take as heard (its level, compressor, limiter); the raw take as recorded
      const mix = await ctx.exportMix({ kind: "mix", track: track.index, parts: sound ? whole(sound.heard) : lastRuns, show: false });
      const raw = await ctx.exportMix({ kind: "raw", track: track.index, parts: sound ? whole(sound.song) : lastRuns, number: mix.number });
      ctx.log("exported", { runs: lastRuns.length, number: mix.number });
      if (ctx.current) say(ctx.t("Saved in Music/Exports: {name}", { name: `${mix.name}, ${raw.name}` })
        .replace("Music/Exports", mix.folder || "Music/Exports"));  // the phone saves to Music/Einspila
    } catch (error) {
      ctx.log("export_failed", { message: String((error && error.message) || error) }, "error");
      if (ctx.current) say(ctx.t("Not saved: {error}", { error: (error && error.message) || error }));
    } finally {
      keep.disabled = false;
    }
  }
  ctx.on(keep, "click", exportTake);

  ctx.on(record, "click", () => (record.getAttribute("aria-pressed") === "true" ? stopRecording() : startRecording()));

  const clock = (t) => `${Math.floor(t / 60)}:${String(Math.floor(t % 60)).padStart(2, "0")}`;
  const loop = (start, end) => {
    ctx.setRange({ start, end });
    ctx.seek(start);
  };
  const lines = (parent, texts) => texts.forEach((text) => parent.append(Object.assign(document.createElement("span"), { textContent: text })));
  // What a stretch says, a line each: on time, the mean offset, missed and wrong notes.
  function spanLines(span) {
    const out = [span.played ? ctx.t("On time: {count} of {total}", { count: Math.round(span.onTime * span.played), total: span.played }) : ctx.t("No notes played")];
    const ms = Math.round(Math.abs(span.meanMs));
    if (span.played && ms >= 5) out.push(span.meanMs < 0 ? ctx.t("On average {ms} ms early", { ms }) : ctx.t("On average {ms} ms late", { ms }));
    if (span.missed) out.push(ctx.tn(span.missed, "{count} note missed", "{count} notes missed"));
    for (const note of span.wrong.slice(0, 3)) {
      out.push(ctx.t("Played {played}, expected {expected}", { played: noteName(note.pitch.played), expected: noteName(note.pitch.expected) }));
    }
    return out;
  }

  // A tap on the take (not a drag, not a hold): the bar under it, or four bars when a bar is too narrow to aim at.
  let press = null;
  ctx.on(ctx.timeline, "pointerdown", (event) => { press = { x: event.clientX, y: event.clientY, at: performance.now() }; });
  ctx.on(ctx.timeline, "pointerup", (event) => {
    const was = press;
    press = null;
    if (!was || !score || capture || bars.length < 2 || Math.hypot(event.clientX - was.x, event.clientY - was.y) > 6 || performance.now() - was.at > 400) return;
    const box = lane.getBoundingClientRect(), view = ctx.view;
    if (event.clientY < box.top || event.clientY > box.bottom || !(box.width > 0)) return;
    const time = view.start + ((event.clientX - box.left) / box.width) * (view.end - view.start);
    let first = bars.findIndex((at, k) => k + 1 < bars.length && time >= at && time < bars[k + 1]);
    if (first < 0) return;
    const narrow = ((bars[first + 1] - bars[first]) / (view.end - view.start)) * box.width < 24, count = narrow ? 4 : 1;
    if (narrow) first -= first % 4;
    showBar(first, Math.min(bars.length - 1, first + count), event.clientX, box);
  });
  ctx.on(window, "scroll", () => { card.hidden = true; }, { passive: true });  // fixed: it would leave its bar
  function showBar(first, last, x, box) {
    card.replaceChildren();
    const head = card.appendChild(document.createElement("strong"));
    head.textContent = last - first > 1 ? ctx.t("Bars {first}–{last}", { first: first + 1, last }) : ctx.t("Bar {number}", { number: first + 1 });
    lines(card, spanLines(spanScore(score, bars[first], bars[last])));
    const row = card.appendChild(document.createElement("div"));
    const again = row.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "practice-record", textContent: ctx.t("Loop") }));
    again.title = ctx.t("Loop this and the next");
    again.addEventListener("click", () => {
      loop(bars[first], bars[Math.min(bars.length - 1, last + (last - first))]);
      card.hidden = true;
    });
    const close = row.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "practice-record", textContent: "✕" }));
    close.setAttribute("aria-label", ctx.t("Close"));
    close.addEventListener("click", () => { card.hidden = true; });
    card.hidden = false;
    const height = card.offsetHeight, below = box.bottom + 4 + height <= window.innerHeight;
    card.style.left = `${Math.max(4, Math.min(window.innerWidth - card.offsetWidth - 4, x - card.offsetWidth / 2))}px`;
    card.style.top = `${below ? box.bottom + 4 : Math.max(4, box.top - height - 4)}px`;
  }

  // The takes window: the shown take's numbers, the three stretches to work on, the sections, every take of this stem.
  const partName = (label) => ({ intro: ctx.t("Intro"), chorus: ctx.t("Chorus"), bridge: ctx.t("Bridge"), inst: ctx.t("Instrumental"),
    solo: ctx.t("Solo"), break: ctx.t("Break"), outro: ctx.t("Outro") })[label] || label;
  async function openTakes() {
    const dialog = ctx.add(document.body, document.createElement("dialog"));
    dialog.className = "practice-dialog practice-takes";
    const body = dialog.appendChild(document.createElement("div"));
    body.className = "practice-card";
    const sections = ctx.analysisState ? await ctx.analysisState("sections").catch(() => null) : null;
    const found = sections && sections.status === "done" && sections.result ? sections.result.sections || [] : [];
    const fill = () => {
      body.replaceChildren();
      const heading = body.appendChild(document.createElement("div"));
      heading.className = "practice-heading";
      heading.append(Object.assign(document.createElement("h2"), { textContent: ctx.t("Takes") }));
      const close = heading.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "icon-button", textContent: "✕" }));
      close.setAttribute("aria-label", ctx.t("Close"));
      close.title = ctx.t("Close");
      close.addEventListener("click", () => dialog.close());
      const section = (title) => {
        body.append(Object.assign(document.createElement("h3"), { textContent: title }));
        const box = body.appendChild(document.createElement("div"));
        box.className = "practice-list";
        return box;
      };
      const stretch = (box, start, end, label, numbers) => {
        const row = box.appendChild(document.createElement("div"));
        row.className = "practice-item";
        row.append(Object.assign(document.createElement("span"), { textContent: label }));
        lines(row, numbers);
        const again = row.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "practice-record", textContent: ctx.t("Loop") }));
        again.addEventListener("click", () => { loop(start, end); dialog.close(); });
      };
      if (score) {
        const box = section(ctx.t("This take"));
        lines(box, [scoreText(score.summary)]);
        if (score.summary.steady) box.append(steadyHint(score.summary));
        const from = Math.min(...lastRuns.map((run) => run.from)), to = Math.max(...lastRuns.map((run) => run.to));
        const worst = workOn(score, bars, from, to), work = section(ctx.t("Work on these"));
        if (!worst.length) lines(work, [ctx.t("Nothing stands out")]);
        for (const w of worst) stretch(work, w.start, w.end, `${clock(w.start)}–${clock(w.end)}`, spanLines(w));
        const inTake = found.filter((part) => part.end > from && part.start < to);
        if (inTake.length) {
          const box2 = section(ctx.t("Sections"));
          let verse = 0;
          for (const part of found) {
            if (part.label === "verse") verse++;
            if (!inTake.includes(part)) continue;
            const span = spanScore(score, part.start, part.end), name = part.label === "verse" ? ctx.t("Verse {n}", { n: verse }) : partName(part.label);
            stretch(box2, part.start, part.end, `${name} · ${clock(part.start)}`, [span.played ? ctx.t("On time {percent}", { percent: percent(span.onTime) }) : ctx.t("No notes played")]);
          }
        }
      } else if (lastRuns.length) {
        lines(section(ctx.t("This take")), [scoreLine.textContent || ctx.t("Checking your take…")]);
      }
      const mine = stem >= 0 ? takes.filter((item) => item.stem === ctx.stems[stem].name) : [];
      const box = section(ctx.t("Your takes"));
      const judged = mine.filter((item) => item.score && item.score.onTime !== null);
      if (judged.length > 1) box.append(sparkline(judged.map((item) => item.score.onTime)));
      if (!mine.length) lines(box, [ctx.t("No takes yet")]);
      for (const item of [...mine].reverse()) {
        const row = box.appendChild(document.createElement("div"));
        row.className = "practice-item";
        if (item === shown) row.setAttribute("aria-current", "true");
        const pick = row.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "practice-take" }));
        const when = new Date(item.at).toLocaleString(document.documentElement.lang || undefined, { dateStyle: "short", timeStyle: "short" });
        const speed = item.speed && Math.abs(item.speed - 1) > 0.005 ? ` · ${ctx.t("Speed {percent}", { percent: percent(item.speed) })}` : "";
        pick.textContent = `${when}${speed}`;
        pick.title = ctx.t("Show this take");
        pick.addEventListener("click", () => {
          loadTake(item, stem, true);
          dialog.close();
        });
        lines(row, [item.score ? `${scoreText(item.score)} · ${ctx.t("Shift {ms} ms", { ms: Math.round(item.score.shiftMs) })}` : ctx.t("Not checked yet")]);
        const star = row.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "practice-record practice-keep", textContent: "★" }));
        star.setAttribute("aria-pressed", String(Boolean(item.keep)));
        star.setAttribute("aria-label", ctx.t("Keep this take"));
        star.title = ctx.t("Keep this take: older takes are deleted when the space is full, kept ones are not");
        star.addEventListener("click", () => {
          item.keep = !item.keep;
          ctx.saveData(data);
          fill();
        });
      }
    };
    fill();
    ctx.on(dialog, "close", () => dialog.remove());
    dialog.showModal();
  }
  // On time over the takes, oldest first: a line from 0 to 100 %.
  function sparkline(values) {
    const svg = document.createElementNS("http://www.w3.org/2000/svg", "svg"), w = 160, h = 32;
    svg.setAttribute("viewBox", `0 0 ${w} ${h}`);
    svg.setAttribute("class", "practice-spark");
    svg.setAttribute("role", "img");
    svg.setAttribute("aria-label", ctx.t("On time over your takes: {values}", { values: values.map(percent).join(", ") }));
    const points = values.map((v, i) => `${((i / (values.length - 1)) * (w - 4) + 2).toFixed(1)},${(h - 2 - v * (h - 4)).toFixed(1)}`);
    const line = document.createElementNS("http://www.w3.org/2000/svg", "polyline");
    line.setAttribute("points", points.join(" "));
    svg.append(line);
    return svg;
  }
  ctx.on(list, "click", openTakes);

  // Drawing: one frame per screen refresh while the row shows, on the stems' time scale (zoom, range, playhead and
  // beat lines come from the host and the other plugins): an outline through the loudest millisecond under each COLUMN pixels.
  const context2d = canvas.getContext("2d");
  let frame = 0;
  const color = (name) => getComputedStyle(lane).getPropertyValue(name).trim();
  function draw() {
    frame = requestAnimationFrame(draw);
    if (wasPlaying && !ctx.playing) finishTake();  // a pause ends the take
    wasPlaying = ctx.playing;
    const peaks = takePeaks();
    if (track.row.hidden || !peaks) return;
    if (lastRuns.length && shownRuns !== lastRuns) {  // a take loaded from disk: its peaks, once the length is known
      shownRuns = lastRuns;
      for (const run of lastRuns) {
        addPeaks(peaks, PEAK, run.from, run.to, run.samples);
        for (const value of run.samples) if (Math.abs(value) > takeMax) takeMax = Math.abs(value);
      }
    }
    const dpr = window.devicePixelRatio || 1;
    const width = Math.round(canvas.clientWidth * dpr), height = Math.round(canvas.clientHeight * dpr);
    const view = ctx.view;
    if (!width || !height || !(view.end > view.start)) return;
    if (canvas.width !== width || canvas.height !== height) { canvas.width = width; canvas.height = height; }
    context2d.clearRect(0, 0, width, height);
    const judged = score && !capture;
    context2d.fillStyle = color(judged ? "--muted" : "--warn");
    const grid = columnGrid(view, width, COLUMN), mid = height / 2, room = mid * 0.9;
    outline(context2d, columnPeaks(peaks, PEAK, grid.view, grid.count), COLUMN, mid, (peak) => Math.max(0.5, Math.min(1, peak / takeMax) * room), grid.left);
    if (judged) paintNotes(view, width, height, mid, dpr);
  }
  // Each note's stretch of the outline in its grade's colour (on time, a little off, off), up to the next note or for
  // 0.4 s; a missed note: a hollow ring where it should be.
  function paintNotes(view, width, height, mid, dpr) {
    const span = view.end - view.start, x = (t) => ((t - view.start) / span) * width;
    const colours = { good: color("--ok"), near: color("--warn"), off: color("--danger") }, notes = score.notes;
    context2d.globalCompositeOperation = "source-atop";  // only over the outline just drawn
    for (let k = 0; k < notes.length; k++) {
      const note = notes[k], end = Math.min(k + 1 < notes.length ? notes[k + 1].at : Infinity, note.at + 0.4);
      if (end < view.start || note.at > view.end) continue;
      context2d.fillStyle = colours[note.grade];
      context2d.fillRect(x(note.at), 0, Math.max(1, x(end) - x(note.at)), height);
    }
    context2d.globalCompositeOperation = "source-over";
    context2d.strokeStyle = colours.off;
    context2d.lineWidth = 1.5 * dpr;
    for (const missed of score.missed) {
      if (missed.at < view.start || missed.at > view.end) continue;
      context2d.beginPath();
      context2d.arc(x(missed.at), mid, 4 * dpr, 0, 2 * Math.PI);
      context2d.stroke();
    }
  }
  frame = requestAnimationFrame(draw);

  if (stem >= 0) choose(stem);
  return () => {
    cancelAnimationFrame(frame);
    stopRecording();
    stopPlayer();
    workers.forEach((worker) => worker.terminate());
    window.clearInterval(counter);
    sendPractice();
  };
}

export function settings(panel, api) {
  const value = choice(api.values);
  const inputLabel = document.createElement("label");
  inputLabel.className = "plugin-setting";
  const inputName = document.createElement("span");
  inputName.textContent = api.t("Audio input");
  const select = document.createElement("select");
  select.dataset.setting = "input";
  select.setAttribute("aria-label", api.t("Audio input"));
  select.append(Object.assign(document.createElement("option"), { value: "", textContent: api.t("Default input") }));
  select.style.gridColumn = "1 / -1";
  inputLabel.append(inputName, select);
  navigator.mediaDevices?.enumerateDevices?.().then((devices) => {
    devices.filter((device) => device.kind === "audioinput" && device.deviceId && device.deviceId !== "default")
      .forEach((device, index) => select.append(Object.assign(document.createElement("option"), {
        value: device.deviceId, textContent: device.label || api.t("Input {number}", { number: index + 1 }) })));
    select.value = value.input;
    if (select.value !== value.input) select.value = "";
  }).catch(() => {});
  select.addEventListener("change", () => {
    value.input = select.value;
    api.save(value);
  });

  panel.append(inputLabel);
}
