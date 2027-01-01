// The plugins' own logic (version 22), without a browser: zoom, beat grid, trim, EQ, chords.
import test from "node:test";
import assert from "node:assert/strict";

import { zoomAround, panBy, followPlayhead, touchIntent, MIN_SECONDS } from "../web/plugins/zoom/plugin.mjs";
import { gridLines, GAP, BAR_GAP, look as gridLook } from "../web/plugins/beat-grid/plugin.mjs";
import { trimmed } from "../web/plugins/trim/plugin.mjs";
import { addPeaks, choice as practiceChoice, latencyKey, latencyOf } from "../web/plugins/practice/plugin.mjs";
import { findClick, settle } from "../web/plugins/practice/tuner.mjs";
import { drumBeats, judge, judgeTake, onsets } from "../web/plugins/practice/accuracy.mjs";
import { readmeHtml } from "../web/readme.mjs";
import { addToRuns, blockTimes, columnGrid, columnPeaks, limit, matchGain, noteName, processTake, resampled, samplesOf, spanScore, wavBytes, wavSamples, workOn } from "../web/plugins/practice/plugin.mjs";
import { practiceBuckets, streak } from "../web/plugins/practice/progress.mjs";
import { readBands, defaultBands, flat, xOfFrequency, frequencyOfX, yOfGain, gainOfY } from "../web/plugins/eq/plugin.mjs";
import { applyEdits, keyOf, visibleLabels, LABEL_SPACE } from "../web/plugins/chords/plugin.mjs";
import { TUNINGS, frequency, choice } from "../web/plugins/tuner/plugin.mjs";

const close = (a, b) => assert.ok(Math.abs(a - b) < 1e-9, `${a} != ${b}`);

test("one finger: a tap waits, a rest of 300 ms is the loop's, a move sideways first pans, up or down scrolls", () => {
  assert.equal(touchIntent(3, 2, 120), "wait");
  assert.equal(touchIntent(3, 2, 300), "hold");
  assert.equal(touchIntent(30, 4, 150), "pan");
  assert.equal(touchIntent(-30, 4, 150), "pan");
  assert.equal(touchIntent(4, 30, 150), "scroll");
  assert.equal(touchIntent(40, 0, 450), "hold");  // moved only after the hold: the loop goes on
});

test("zoom keeps the time under the pointer and stays inside the song", () => {
  const whole = { start: 0, end: 100 };
  const zoomed = zoomAround(whole, whole, 25, 0.5);
  close(zoomed.end - zoomed.start, 50);
  close((25 - zoomed.start) / 50, 0.25);  // 25 s is still a quarter in
  assert.deepEqual(zoomAround({ start: 40, end: 42 }, whole, 41, 0.1), { start: 41 - 0.5 * MIN_SECONDS, end: 41 + 0.5 * MIN_SECONDS });
  assert.deepEqual(zoomAround({ start: 90, end: 100 }, whole, 95, 10), whole);  // never longer than the song
  assert.deepEqual(panBy({ start: 90, end: 100 }, whole, 30), { start: 90, end: 100 });  // stops at the end
  assert.deepEqual(panBy({ start: 10, end: 20 }, { start: 5, end: 60 }, -30), { start: 5, end: 15 });  // and at a trim
});

test("zoom follows the playhead from the right edge on, 10 % from the left, and stops at the song's ends", () => {
  const bounds = { start: 0, end: 100 };
  assert.equal(followPlayhead({ start: 10, end: 20 }, bounds, 15, false), null);  // free inside the view
  assert.deepEqual(followPlayhead({ start: 10, end: 20 }, bounds, 20, false), { start: 19, end: 29 });  // the right edge
  assert.deepEqual(followPlayhead({ start: 19, end: 29 }, bounds, 22, true), { start: 21, end: 31 });  // then with it
  assert.deepEqual(followPlayhead({ start: 10, end: 20 }, bounds, 50, false), { start: 49, end: 59 });  // left the view
  assert.deepEqual(followPlayhead({ start: 89, end: 99 }, bounds, 95, true), { start: 90, end: 100 });  // the end
  assert.deepEqual(followPlayhead({ start: 0, end: 10 }, bounds, 0.5, true), { start: 0, end: 10 });  // the start
  assert.deepEqual(followPlayhead({ start: 10, end: 20 }, bounds, 50, false, 0.6), { start: 44, end: 54 });  // Practice: 60 % in
});

test("the grid shows the pale beats only when there is room for them", () => {
  const beats = Array.from({ length: 41 }, (_v, i) => i * 0.5);  // 120 BPM, 20 s
  const downbeats = beats.filter((_v, i) => i % 4 === 0);
  const wide = gridLines(beats, downbeats, { start: 0, end: 20 }, 2000);  // 50 px per beat
  assert.equal(wide.length, 41);
  assert.equal(wide.filter((line) => line.strong).length, 11);
  const narrow = gridLines(beats, downbeats, { start: 0, end: 20 }, 20 * 2 * (GAP - 1));
  assert.ok(narrow.every((line) => line.strong) && narrow.length === 6);  // 44 px a bar: every 2nd bar
  // Zoomed out, bar starts thin out: every bar, every 2nd, 4th, 8th, 16th, then none, each from BAR_GAP pixels
  // apart (48, version 26); the pale beats keep GAP (12).
  assert.equal(BAR_GAP, 48);
  const bars = (beatPixels) => gridLines(beats, downbeats, { start: 0, end: 20 }, 40 * beatPixels).filter((line) => line.strong).map((line) => line.x * 20);
  assert.deepEqual(bars(BAR_GAP / 4 + 0.5), beats.filter((_v, i) => i % 4 === 0));
  assert.deepEqual(bars(BAR_GAP / 4 - 0.5), beats.filter((_v, i) => i % 8 === 0));  // 11.5 px a beat: 46 px a bar
  assert.deepEqual(bars(BAR_GAP / 8 + 0.1), beats.filter((_v, i) => i % 8 === 0));
  assert.deepEqual(bars(BAR_GAP / 16 + 0.1), beats.filter((_v, i) => i % 16 === 0));
  assert.deepEqual(bars(BAR_GAP / 32 + 0.1), beats.filter((_v, i) => i % 32 === 0));
  assert.deepEqual(bars(BAR_GAP / 64 + 0.05), beats.filter((_v, i) => i % 64 === 0));
  assert.deepEqual(bars(BAR_GAP / 64 - 0.05), []);
  // The same bars stay in a later view (counted from the song's first bar).
  assert.deepEqual(gridLines(beats, downbeats, { start: 3, end: 20 }, 17 * 2 * (BAR_GAP / 8 + 0.1)).map((line) => line.x * 17 + 3), [4, 8, 12, 16, 20]);
  const zoomed = gridLines(beats, [], { start: 5, end: 7 }, 500);  // no bar starts: every fourth beat
  assert.deepEqual(zoomed.map((line) => [line.x, line.strong]), [[0, false], [0.25, false], [0.5, true], [0.75, false], [1, false]]);
});

test("the grid's brightness: bar lines 35 % by default, the pale beats at 20/35 of it, within 0-100 %", () => {
  assert.deepEqual(gridLook({}), { show: true, brightness: 35, beats: 20 });
  assert.deepEqual(gridLook({ brightness: 70 }), { show: true, brightness: 70, beats: 40 });
  assert.deepEqual(gridLook({ brightness: 50 }), { show: true, brightness: 50, beats: 28.6 });
  assert.deepEqual(gridLook({ brightness: 300 }), { show: true, brightness: 100, beats: 57.1 });
  assert.deepEqual(gridLook({ brightness: "x" }), { show: true, brightness: 35, beats: 20 });
  assert.equal(gridLook({ show: false }).show, false);
});

test("a trim cuts at the playhead and never leaves less than a second", () => {
  assert.deepEqual(trimmed(null, 100, "start", 12), { start: 12, end: 100 });
  assert.deepEqual(trimmed({ start: 12, end: 100 }, 100, "end", 80), { start: 12, end: 80 });
  assert.equal(trimmed({ start: 12, end: 80 }, 100, "start", 79.5), null);
  assert.equal(trimmed({ start: 12, end: 80 }, 100, "end", 5), null);
});

test("EQ bands: graph scales, flatness, saved bands checked", () => {
  close(xOfFrequency(20), 0);
  close(xOfFrequency(20000), 1);
  close(frequencyOfX(xOfFrequency(1234)), 1234);
  close(gainOfY(yOfGain(6.5)), 6.5);
  assert.equal(gainOfY(-1), 18);
  assert.ok(flat(defaultBands()));
  assert.deepEqual(defaultBands().map((band) => band.frequency), [50, 200, 800, 2600, 8000]);
  const bands = readBands([{ frequency: 60, gain: 30, q: 0 }, {}, { frequency: "x" }, {}, { gain: -3 }]);
  assert.deepEqual(bands.map((band) => band.type), ["lowshelf", "peaking", "peaking", "peaking", "highshelf"]);
  assert.deepEqual([bands[0].frequency, bands[0].gain, bands[0].q], [60, 18, 0.2]);
  assert.equal(bands[2].frequency, 800);
  assert.deepEqual(readBands([{}, {}, {}, { gain: 3 }]), defaultBands());  // four bands (before five): the default
  assert.ok(!flat(bands));
  assert.deepEqual(readBands("nonsense"), defaultBands());
});

test("chords: edits by start time, a name hidden only when the next chord's line would cover it", () => {
  const found = [{ start: 0, end: 2, chord: "C" }, { start: 2, end: 2.2, chord: "G" }, { start: 2.2, end: 4, chord: "Am" }];
  assert.deepEqual(applyEdits(found, { "2.000": "", "2.200": "A7" }).map((c) => c.chord), ["C", "A7"]);
  const wide = visibleLabels(found, { start: 0, end: 4 }, 400, () => 30);  // 100 px per second, names 30 px wide
  assert.deepEqual(wide.map((c) => c.chord), ["C", "G"]);  // Am starts 20 px after G: on G's name
  assert.deepEqual(visibleLabels(found, { start: 0, end: 4 }, 400, () => 15).map((c) => c.chord), ["C", "G", "Am"]);
  const zoomed = visibleLabels(found, { start: 1.9, end: 2.5 }, 600, () => 30);
  assert.deepEqual(zoomed.map((c) => c.chord), ["C", "G", "Am"]);
  assert.ok(zoomed[2].x * 600 >= zoomed[1].x * 600 + 30 + LABEL_SPACE);
});

test("tuner: equal temperament from A4 = 440 Hz, the six tunings, a stored choice checked", () => {
  close(frequency("A4"), 440);
  assert.ok(Math.abs(frequency("E2") - 82.407) < 0.001 && Math.abs(frequency("B0") - 30.868) < 0.001);
  assert.ok(Math.abs(frequency("E4") - 329.628) < 0.001 && Math.abs(frequency("D1") - 36.708) < 0.001);
  assert.deepEqual(Object.fromEntries(TUNINGS.map((tuning) => [tuning.id, tuning.notes.join(" ")])), {
    guitar: "E2 A2 D3 G3 B3 E4", "guitar-drop-d": "D2 A2 D3 G3 B3 E4", "guitar-7": "B1 E2 A2 D3 G3 B3 E4",
    bass: "E1 A1 D2 G2", "bass-drop-d": "D1 A1 D2 G2", "bass-5": "B0 E1 A1 D2 G2",
  });
  assert.deepEqual(choice({}), { tuning: TUNINGS[0], volume: 0.5 });
  assert.deepEqual(choice({ tuning: "bass-5", volume: 7 }), { tuning: TUNINGS[5], volume: 1 });
  assert.equal(choice({ tuning: "lute", volume: "x" }).tuning.id, "guitar");
});

test("practice: an input block raises the peaks of the song buckets it was heard in", () => {
  const peaks = new Float32Array(5).fill(-1);
  addPeaks(peaks, 0.1, 0.12, 0.32, Float32Array.from([0.1, -0.4, 0.2, 0.3]));  // 0.05 s a sample: buckets 1, 1, 2, 2
  assert.deepEqual([...peaks].map((v) => +v.toFixed(2)), [-1, 0.4, 0.3, -1, -1]);
  addPeaks(peaks, 0.1, 0.45, 0.65, Float32Array.from([0.5, 0.5]));  // past the end: only bucket 4
  assert.equal(+peaks[4].toFixed(2), 0.5);
  addPeaks(peaks, 0.1, 0.32, 0.37, Float32Array.from([0]));  // silence is recorded as 0, not "nothing yet"
  assert.equal(peaks[3], 0);
});

test("practice: settings fall back to the default input; a latency per input and output", () => {
  assert.deepEqual(practiceChoice({}), { input: "", latency: {}, lastLatency: null });
  assert.deepEqual(practiceChoice({ tolerance: 90 }), { input: "", latency: {}, lastLatency: null });  // the score's, left out
  assert.equal(latencyKey("", ""), "default>default");
  assert.equal(latencyKey("Mic (USB)", "Speakers"), "Mic (USB)>Speakers");
  // Version 26: a pair never measured uses the last value; a measured pair its own.
  const now = practiceChoice({ latency: { "Mic>Phones": 0.012, "Mic>Speakers": 0.1 }, lastLatency: 0.1 });
  assert.equal(latencyOf(now, "Mic>Phones"), 0.012);
  assert.equal(latencyOf(now, "Mic>Bluetooth"), 0.1);
  assert.equal(latencyOf(practiceChoice({}), "Mic>Phones"), null);
});

test("practice: the keys of the output's group number (before version 26) collapse into the last value", () => {
  const old = practiceChoice({ input: "usb", latency: { "default>9f3a": 0.1, "default>c1d2": 0.1096 } });
  assert.deepEqual(old, { input: "usb", latency: {}, lastLatency: 0.1096 });
  assert.equal(latencyOf(old, "Mic>Speakers"), 0.1096);
});

test("practice tuner: a click is found where it rises out of the noise, nothing in noise alone", () => {
  const samples = new Float32Array(1000).map((_, i) => (i % 2 ? 0.002 : -0.002));  // hum before and after
  for (let i = 437; i < 480; i++) samples[i] = 0.4 * Math.exp(-(i - 437) / 10) * (i % 2 ? 1 : -1);
  assert.equal(findClick(samples, 100), 437);
  assert.equal(findClick(new Float32Array(1000).fill(0.003), 100), -1);
  const pickup = new Float32Array(1000).map((_, i) => (i % 2 ? 0.00003 : -0.00003));  // an earcup at a guitar pickup
  for (let i = 437; i < 480; i++) pickup[i] = 0.00037 * Math.exp(-(i - 437) / 10) * (i % 2 ? 1 : -1);
  assert.equal(findClick(pickup, 100), 437);
  assert.equal(findClick(new Float32Array(1000).map((_, i) => (i === 500 ? 0.00006 : 0)), 100), -1);  // 16-bit silence
  const loudNoise = new Float32Array(1000).map((_, i) => (i < 100 ? 0.2 : 0.25));  // nothing stands out
  assert.equal(findClick(loudNoise, 100), -1);
});

test("practice tuner: the estimate is the median; it stops when 5 agree within 0.8 ms, or on silence, or after 16", () => {
  assert.deepEqual(settle([], 1), { estimate: null, spread: null, stable: false, done: false, silent: false });
  assert.equal(settle([], 3).silent, true);
  const near = [0.0371, 0.0375, 0.0373, 0.0374, 0.0372, 0.0376];
  const state = settle(near, 6);
  assert.ok(state.stable && state.done);
  assert.equal(+state.estimate.toFixed(5), 0.03735);
  assert.ok(!settle(near.slice(0, 5), 5).done);  // at least 6 clicks
  assert.ok(!settle([0.03, 0.04, 0.035, 0.032, 0.038, 0.036], 6).done);  // wireless: they disagree
  assert.ok(settle([0.03, 0.04], 16).done);
});

test("practice takes: blocks that follow on make one run; after a seek a run of its own", () => {
  const runs = [];
  for (let i = 0; i < 4; i++) addToRuns(runs, 10 + i * 0.125, 10.125 + i * 0.125, new Float32Array(1000));
  addToRuns(runs, 30, 30.125, new Float32Array(1000));
  assert.deepEqual(runs.map((run) => [run.from, run.to, samplesOf(run).length]), [[10, 10.5, 4000], [30, 30.125, 1000]]);
});

test("practice takes: a run is stored as 16-bit mono WAV and read back", () => {
  const run = { from: 1, to: 1.5, chunks: [Float32Array.from([0, 0.5]), Float32Array.from([-0.5, 1, -1.2])] };
  const samples = samplesOf(run);
  assert.deepEqual([...samples].map((v) => +v.toFixed(2)), [0, 0.5, -0.5, 1, -1.2]);
  const bytes = wavBytes(samples, 44100);
  assert.equal(bytes.byteLength, 44 + 10);
  assert.equal(new TextDecoder().decode(new Uint8Array(bytes, 0, 4)), "RIFF");
  assert.equal(new DataView(bytes).getUint32(24, true), 44100);
  assert.deepEqual([...wavSamples(bytes)].map((v) => +v.toFixed(3)), [0, 0.5, -0.5, 1, -1]);  // clipped at full scale
});

test("practice capture mixes every input channel into one, so a card's input 2 is heard", async () => {
  let Processor;
  globalThis.AudioWorkletProcessor = class { constructor() { this.port = { sent: [], postMessage(m) { this.sent.push(m); } }; } };
  globalThis.registerProcessor = (_name, cls) => { Processor = cls; };
  globalThis.currentFrame = 4096;
  await import("../web/plugins/practice/capture.js");
  const capture = new Processor();
  const silent = new Float32Array(128), voice = new Float32Array(128).fill(0.5);
  for (let i = 0; i < 8; i++) capture.process([[silent, voice]]);
  assert.equal(capture.port.sent.length, 1);
  assert.equal(capture.port.sent[0].frame, 4096);
  assert.ok(capture.port.sent[0].samples.every((value) => value === 0.25));
  assert.equal(capture.process([]), true);
});

test("practice: a block goes to the song time it was played, the measured latency earlier", () => {
  const songTimeAt = (time) => (time < 10 ? null : time - 10 + 42);  // the song at 42 s when the context was at 10 s
  const times = blockTimes(44100 * 12, 4410, 44100, 0.1096, songTimeAt);  // heard at 12 s, 109.6 ms latency
  close(times.from, 44 - 0.1096);
  close(times.to - times.from, 0.1);
  assert.equal(blockTimes(44100 * 10, 4410, 44100, 0.1096, songTimeAt), null);  // before the song played
  assert.equal(blockTimes(0, 4410, 44100, 0, () => 5), null);  // the song stood still: paused
});

test("practice: one column a screen pixel, the loudest millisecond under it, at any zoom", () => {
  const peaks = new Float32Array(10000).fill(-1);  // 10 s, a peak a millisecond
  peaks[2500] = 0.8;
  peaks[2501] = 0.3;
  const whole = columnPeaks(peaks, 0.001, { start: 0, end: 10 }, 1000);  // 10 ms a column
  assert.ok(Math.abs(whole[250] - 0.8) < 1e-6);  // float32
  assert.equal(whole.filter((value) => value >= 0).length, 1);
  const zoomed = columnPeaks(peaks, 0.001, { start: 2, end: 3 }, 2000);  // half a millisecond a column
  assert.ok(Math.abs(zoomed[1000] - 0.8) < 1e-6 && Math.abs(zoomed[1002] - 0.3) < 1e-6);
  assert.equal(zoomed[999], -1);
});

test("a plugin's README: headings, paragraphs, lists, bold and code; HTML stays text", () => {
  const html = readmeHtml("# Name\r\n\nOne line\nand its next.\n\n## How\n\n1. **Press** it\n2. `?dev_mode`\n- a <b>tag</b> & \"quote\"\nAfter.");
  assert.equal(html, "<h2>Name</h2><p>One line and its next.</p><h3>How</h3><ol><li><strong>Press</strong> it</li>"
    + "<li><code>?dev_mode</code></li></ol><ul><li>a &lt;b&gt;tag&lt;/b&gt; &amp; &quot;quote&quot;</li></ul><p>After.</p>");
  assert.equal(readmeHtml("<script>alert(1)</script>"), "<p>&lt;script&gt;alert(1)&lt;/script&gt;</p>");
});

test("chords: the song's key from its chords, weighed by how long they sound", () => {
  const song = (...names) => names.map((chord, i) => ({ start: i * 2, end: i * 2 + 2, chord }));
  assert.equal(keyOf(song("C", "Am", "F", "G", "C")), "C");
  assert.equal(keyOf(song("Am", "F", "C", "G", "Am", "Dm", "E", "Am")), "Am");  // the same notes, the tonic decides
  assert.equal(keyOf(song("F#m7", "Bm", "C#7", "F#m")), "F#m");  // names typed by hand
  assert.equal(keyOf(song("Bbmaj7", "Eb", "F/A", "Bb")), "Bb");
  assert.equal(keyOf(song("Cb", "Gb", "E", "B")), "B");  // a flat below C
  assert.equal(keyOf([{ start: 0, end: 30, chord: "D" }, ...song("C", "F")]), "D");
  assert.equal(keyOf([]) + keyOf(song("?")), "");
});

test("practice: the take's columns stay on song time while the view moves by less than a column", () => {
  const peaks = Float32Array.from({ length: 10000 }, (_, i) => (i * 7919) % 1000 / 1000);  // 10 s, a peak every ms
  const at = (start) => {
    const grid = columnGrid({ start, end: start + 4 }, 800, 2);  // 10 ms a column
    const columns = columnPeaks(peaks, 0.001, grid.view, grid.count);
    return new Map([...columns].map((value, x) => [Math.round(grid.view.start * 1000) + x * 10, [value, grid.left + x * 2]]));
  };
  const before = at(3), after = at(3.0037);  // 0.37 of a column later
  for (const [ms, [value, x]] of after) {
    if (!before.has(ms)) continue;
    assert.equal(value, before.get(ms)[0]);  // the same milliseconds, the same peak
    close(x, before.get(ms)[1] - 0.74);  // drawn 0.74 px to the left
  }
  const grid = columnGrid({ start: 3.0037, end: 7.0037 }, 800, 2);
  assert.ok(grid.left <= 0 && grid.left > -2 && grid.left + grid.count * 2 >= 800);  // covers the canvas
});

test("practice: a quiet take is raised to the stem's level where it is heard, never lowered, at most +30 dB", () => {
  const rate = 1000, sine = (amplitude, from, to) => Float32Array.from({ length: 4000 }, (_, i) => (i >= from && i < to ? amplitude * Math.sin(i) : 0));
  const take = sine(0.05, 1000, 3000), stem = sine(0.4, 0, 4000);  // the stem plays where the take is silent too
  close(Math.round(matchGain(take, stem, rate) * 1000) / 1000, 8);
  assert.equal(matchGain(sine(0.5, 0, 4000), stem, rate), 1);  // louder than the stem: left as it is
  assert.equal(matchGain(sine(0.0001, 0, 4000), stem, rate), 1);  // nothing heard: left as it is
  assert.ok(Math.abs(matchGain(sine(0.003, 0, 4000), stem, rate) - 31.6) < 1e-9);
});

test("practice: the limiter keeps a raised take under -1 dBFS without moving it, and leaves quiet sound alone", () => {
  const rate = 8000, quiet = Float32Array.from({ length: 8000 }, (_, i) => 0.3 * Math.sin(i / 3));
  assert.deepEqual([...limit(Float32Array.from(quiet), rate)], [...quiet]);
  const loud = Float32Array.from({ length: 8000 }, (_, i) => (i >= 4000 && i < 4400 ? 3 : 0.3) * Math.sin(i / 3));
  const out = limit(Float32Array.from(loud), rate);
  assert.ok(Math.max(...out.map(Math.abs)) <= 10 ** (-1 / 20) + 1e-6);
  for (let i = 0; i < 8000; i++) if (loud[i] !== 0) assert.equal(Math.sign(out[i]), Math.sign(loud[i]));  // no delay, no turn
  assert.ok(Math.abs(out[100] - loud[100]) < 1e-6);  // far before the burst: untouched
});

test("practice: the take as heard is raised by its gain; the compressor narrows loud and quiet parts", () => {
  const rate = 8000, take = Float32Array.from({ length: 16000 }, (_, i) => (i < 8000 ? 0.01 : 0.1) * Math.sin(i / 3));
  const rms = (x, from, to) => Math.sqrt(x.slice(from, to).reduce((s, v) => s + v * v, 0) / (to - from));
  const plain = processTake(take, rate, 4, false);
  close(Math.round(rms(plain, 2000, 6000) / rms(take, 2000, 6000) * 1000) / 1000, 4);
  const squeezed = processTake(take, rate, 4, true);
  assert.ok(rms(squeezed, 12000, 15000) / rms(squeezed, 4000, 7000) < 0.6 * (rms(plain, 12000, 15000) / rms(plain, 4000, 7000)));
  assert.equal(take[100], Math.fround(0.01 * Math.sin(100 / 3)));  // the recorded take itself is not changed
});

test("a boundary moves a bar when the stems change clearly more there than on the model's bar", async () => {
  const { snap, changes } = await import("../web/plugins/sections/plugin.mjs");
  const bars = [0, 2, 4, 6, 8, 10, 12];
  // bass silent until second 6, then loud; the model said 8: the boundary goes to 6
  const bass = Array.from({ length: 140 }, (_, i) => (i < 60 ? 0.001 : 0.5)), drums = new Array(140).fill(0.3);
  const change = changes([bass, drums], 14, bars);
  assert.ok(change[3] > 50 && change[4] < 1);
  assert.equal(snap(7.9, bars, change), 6);
  assert.equal(snap(5.9, bars, change), 6);
  assert.equal(snap(9.8, bars, change), 10);  // two bars away: not moved
  assert.equal(snap(7.9, bars, changes([drums, drums], 14, bars)), 8);  // nothing changes: the model's bar
});

test("a section's boundary goes to the nearest bar within half a bar, and verses are numbered", async () => {
  const { snap, arrange } = await import("../web/plugins/sections/plugin.mjs");
  const bars = [0, 2, 4, 6, 8, 10, 12];
  assert.equal(snap(4.3, bars), 4);
  assert.equal(snap(5.2, bars), 6);
  assert.equal(snap(20, bars), 20);  // past the bars (a fade-out): where the model put it
  assert.equal(snap(3.3, []), 3.3);
  const found = [{ start: 0, end: 3.9, label: "intro" }, { start: 3.9, end: 6.1, label: "verse" }, { start: 6.1, end: 6.3, label: "chorus" },
    { start: 6.3, end: 10.2, label: "verse" }, { start: 10.2, end: 14, label: "outro" }];
  const shown = arrange(found, bars, { "10.20": "Coda" });
  // The short chorus lands on the same bar as the verse after it and is dropped; the next verse is still «Verse 2».
  assert.deepEqual(shown.map((part) => [part.start, part.end, part.text]), [[0, 4, "intro"], [4, 6, "verse 1"], [6, 10, "verse 2"], [10, 14, "Coda"]]);
  assert.equal(shown[3].key, "10.20");  // a name is kept by the found start, whatever the bars
});

// A bass line at 120 BPM in eighths: each note a decaying tone, stopped by the next one (one string); a fixed noise.
function bassLine(notes, seconds, rate = 48000, length = 0.35) {
  const out = new Float32Array(seconds * rate), sorted = [...notes].sort((a, b) => a.at - b.at);
  for (const [k, { at, hz }] of sorted.entries()) {
    const start = Math.round(at * rate), stop = Math.min(length, k + 1 < sorted.length ? sorted[k + 1].at - at : length);
    for (let i = 0; i < stop * rate && start + i < out.length; i++) {
      const t = i / rate, env = Math.min(1, t / 0.002) * Math.exp(-t / 0.12) * Math.min(1, (stop - t) / 0.005);
      out[start + i] += 0.4 * env * (Math.sin(2 * Math.PI * hz * t) + 0.5 * Math.sin(4 * Math.PI * hz * t) + 0.25 * Math.sin(6 * Math.PI * hz * t));
    }
  }
  let seed = 1;
  for (let i = 0; i < out.length; i++) { seed = (seed * 16807) % 2147483647; out[i] += 0.0005 * (seed / 1073741823 - 1); }
  return out;
}

test("practice accuracy: repeated notes of one pitch are found, all at the same place in their attack", () => {
  // one pitch in eighths, each note muted 20 ms before the next pluck, an 8 ms attack (as in a separated stem)
  const rate = 48000, samples = new Float32Array(12 * rate);
  for (let k = 0; k < 36; k++) {
    const start = Math.round((1 + k * 0.25) * rate);
    for (let i = 0; i < 0.25 * rate; i++) {
      const t = i / rate, env = Math.min(1, t / 0.008) * (0.6 + 0.4 * Math.exp(-t / 0.1)) * Math.min(1, Math.max(0.15, (0.23 - t) / 0.01));
      samples[start + i] += 0.4 * env * (Math.sin(2 * Math.PI * 55 * t) + 0.5 * Math.sin(4 * Math.PI * 55 * t));
    }
  }
  const found = onsets(samples, rate), late = found.map((o, k) => o.time - (1 + k * 0.25));
  assert.equal(found.length, 36);
  // the backward rule marks where the even fade begins, the attack's end: the same for every note, so it cancels
  // between a take and its stem
  const typical = [...late].sort((a, b) => a - b)[18];
  assert.ok(typical >= 0 && typical <= 0.0085, typical);  // the attack is 8 ms
  for (const [k, d] of late.entries()) assert.ok(Math.abs(d - typical) <= 0.002, `${k}: ${d}`);
});

test("practice accuracy: timing, missed notes and pitch of a take against the stem", () => {
  const rate = 48000, beats = Array.from({ length: 24 }, (_, i) => 1 + i * 0.5), hz = (i) => [55, 55, 73.4, 82.4][i % 4];
  const eighths = Array.from({ length: 36 }, (_, i) => ({ at: 1 + i * 0.25, hz: hz(i) }));
  const stem = { samples: bassLine(eighths, 12), rate, start: 0 };
  assert.equal(onsets(stem.samples, rate).length, 36);
  const take = (notes, length) => ({ samples: bassLine(notes, 12, rate, length), rate, from: 0, step: 1 / rate });
  const of = (notes, length) => judge({ part: "bass", take: take(notes, length), stem, beats });

  const same = of(eighths).summary;
  assert.equal(same.onTime, 1);
  assert.equal(same.rightNotes, 1);
  assert.equal(same.allPlayed, 1);

  const late = of(eighths.map((n) => ({ ...n, at: n.at + 0.045 })));  // behind by 45 ms: "a little off" for a bass
  assert.ok(Math.abs(late.summary.shiftMs - 45) <= 2, late.summary.shiftMs);
  assert.ok(late.notes.every((n) => n.grade === "near"));
  assert.ok(Math.abs(late.notes[0].beats - 0.09) < 0.01);  // 45 ms of a 500 ms beat
  assert.equal(late.summary.steady, true);  // all 45 ms behind: the page asks to measure the latency again
  assert.equal(same.steady, false);

  const half = of(eighths.filter((_, i) => i % 2 === 0), 0.1);  // every other note left out, the string muted
  assert.equal(half.notes.length, 18);
  assert.equal(half.missed.length, 18);
  assert.equal(half.summary.allPlayed, 0.5);

  const sharp = of(eighths.map((n) => ({ ...n, hz: n.hz * 2 ** (1 / 12) }))).summary;  // every note a semitone up
  assert.equal(sharp.rightNotes, 0);
  const octave = of(eighths.map((n) => ({ ...n, hz: n.hz * 2 })));  // the same notes an octave up count as right
  assert.ok(octave.notes.some((n) => n.pitch?.verdict === "octave"));
  assert.equal(octave.summary.rightNotes, 1);
});

test("practice accuracy: beats move to the drums' nearest hit within 30 ms, no further", () => {
  const rate = 48000, hits = [1, 1.5, 2, 2.5, 3, 3.5], samples = new Float32Array(5 * rate);
  let seed = 7;
  for (const at of hits) for (let i = 0; i < 0.08 * rate; i++) {  // a drum hit: a noise burst fading in 20 ms
    seed = (seed * 16807) % 2147483647;
    samples[Math.round(at * rate) + i] += 0.5 * Math.exp(-i / (0.02 * rate)) * (seed / 1073741823 - 1);
  }
  const found = onsets(samples, rate).map((o) => o.time), lag = found[0] - 1;  // where the engine puts a hit's start
  const pulled = drumBeats([1.02, 1.48, 2.05, 2.5 + lag], { samples, rate, start: 0 }, 0.5, 4);
  assert.ok(Math.abs(pulled[0] - (1 + lag)) < 0.002 && Math.abs(pulled[1] - (1.5 + lag)) < 0.002, pulled);
  assert.equal(pulled[2], 2.05);  // 50 ms from the hit: the tracker's beat stays
  assert.ok(Math.abs(pulled[3] - (2.5 + lag)) < 0.002);
});

test("practice: a bar's numbers, note names, and the three worst stretches, none overlapping", () => {
  assert.equal(noteName(40), "E2");
  assert.equal(noteName(61), "C♯4");
  const note = (at, grade, ms = 0, pitch = null) => ({ at, grade, ms, basis: "note", pitch });
  // 1 s bars from 0 to 40: bars 10-15 rushed and off, 30-33 with missed notes, the rest on time
  const notes = [], missed = [];
  for (let t = 0; t < 40; t += 0.5) {
    if (t >= 10 && t < 15) notes.push(note(t, "off", -80));
    else if (t >= 30 && t < 33 && t % 1) missed.push({ at: t });
    else notes.push(note(t, "good", 5));
  }
  notes.push(note(20.25, "good", 0, { verdict: "wrong", played: 41, expected: 40 }));
  const score = { notes, missed }, bars = Array.from({ length: 41 }, (_, i) => i);
  const bar = spanScore(score, 20, 21);
  assert.deepEqual([bar.played, bar.onTime, bar.missed, bar.wrong.length], [3, 1, 0, 1]);
  assert.equal(spanScore(score, 12, 13).meanMs, -80);
  const worst = workOn(score, bars, 0, 40);
  assert.ok(worst.length >= 2 && worst.length <= 3);
  assert.ok(worst.some((w) => w.start <= 10 && w.end >= 14), JSON.stringify(worst.map((w) => [w.start, w.end])));
  assert.ok(worst.some((w) => w.start <= 31 && w.end >= 32));
  for (const [i, a] of worst.entries()) for (const b of worst.slice(i + 1)) assert.ok(a.end <= b.start || b.end <= a.start);
  for (const w of worst) assert.ok(w.end - w.start >= 4 && w.end - w.start <= 8);
  assert.deepEqual(workOn({ notes: notes.filter((n) => n.grade === "good" && !n.pitch), missed: [] }, bars, 0, 40), []);
});

test("practice accuracy: a take of two runs (a seek) is judged as one", () => {
  const rate = 48000, beats = Array.from({ length: 24 }, (_, i) => 1 + i * 0.5);
  const eighths = Array.from({ length: 36 }, (_, i) => ({ at: 1 + i * 0.25, hz: [55, 55, 73.4, 82.4][i % 4] }));
  const all = bassLine(eighths, 12), stem = { samples: all, rate, start: 0 };
  const run = (from, to) => ({ samples: all.slice(from * rate, to * rate), rate, from, step: 1 / rate });
  const whole = judgeTake({ part: "bass", runs: [run(0, 5), run(6, 10), run(10, 11)], stem, beats });
  assert.ok(whole.notes.length >= 30 && whole.notes.every((n, k) => !k || n.at >= whole.notes[k - 1].at));
  assert.ok(!whole.notes.some((n) => n.at >= 10 && n.at < 11), "a run under 2 s is left out");
  assert.equal(whole.summary.onTime, 1);
});

test("practice: a take kept at another rate is brought to the stem's, on the same seconds", () => {
  const tone = Float32Array.from({ length: 16000 }, (_, i) => Math.sin((2 * Math.PI * 110 * i) / 16000));
  const up = resampled(tone, 16000, 48000);
  assert.equal(up.length, 48000);
  for (const i of [0, 1234, 30000, 47000]) assert.ok(Math.abs(up[i] - Math.sin((2 * Math.PI * 110 * i) / 48000)) < 0.01, i);
  assert.equal(resampled(tone, 16000, 16000), tone);
});

test("practice time: 30 days or 12 weeks from Monday, oldest first, and the days in a row", () => {
  const today = new Date(2027, 0, 6);  // a Wednesday
  const days = [{ day: "2027-01-06", playing: 60, recording: 30 }, { day: "2027-01-04", playing: 120, recording: 0 },
    { day: "2027-01-05", playing: 0, recording: 10 }, { day: "2027-01-03", playing: 5, recording: 0 }, { day: "2026-12-01", playing: 7, recording: 0 }];
  const daily = practiceBuckets(days, false, today);
  assert.equal(daily.length, 30);
  assert.deepEqual(daily[29], { day: "2027-01-06", playing: 60, recording: 30 });
  assert.equal(daily[0].day, "2026-12-08");
  const weekly = practiceBuckets(days, true, today);
  assert.equal(weekly.length, 12);
  assert.deepEqual(weekly[11], { day: "2027-01-04", playing: 180, recording: 40 });  // Monday to today
  assert.deepEqual(weekly[10], { day: "2026-12-28", playing: 5, recording: 0 });
  assert.equal(weekly.reduce((sum, w) => sum + w.playing, 0), 192);
  assert.equal(streak(days, today), 4);
  assert.equal(streak(days, new Date(2027, 0, 7)), 4);  // nothing yet today: the run up to yesterday
  assert.equal(streak(days, new Date(2027, 0, 8)), 0);
});
