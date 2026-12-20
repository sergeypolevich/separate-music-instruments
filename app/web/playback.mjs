const STEM_ORDER = ["vocals", "drums", "bass", "guitar", "piano", "other"];

export class MixerSession {
  constructor(gainNodes, onEffectiveGain = () => {}) {
    // Four- and six-stem models are both supported.
    if (gainNodes.length < 1 || gainNodes.length > STEM_ORDER.length) {
      throw new Error(`Expected 1-${STEM_ORDER.length} mixer tracks`);
    }
    this.gainNodes = gainNodes;
    this.onEffectiveGain = onEffectiveGain;
    this.gains = gainNodes.map(() => 1);
    this.mutes = gainNodes.map(() => false);
    this.solos = gainNodes.map(() => false);
    this.limits = gainNodes.map(() => 2);  // the highest gain of each track: 200 %, the practice take 400 %
    this.apply();
  }

  add(node, limit = 2) {  // a plugin's track (the practice take): one more channel under the same solo and mute
    this.gainNodes.push(node);
    this.limits.push(limit);
    this.gains.push(1);
    this.mutes.push(false);
    this.solos.push(false);
    this.apply();
    return this.gainNodes.length - 1;
  }

  setGain(index, gain) {
    this.assertIndex(index);
    const value = Number(gain);
    this.gains[index] = Number.isFinite(value) ? Math.min(this.limits[index], Math.max(0, value)) : 0;
    this.apply();
  }

  setMute(index, muted) {
    this.assertIndex(index);
    this.mutes[index] = Boolean(muted);
    this.apply();
  }

  setSolo(index, solo) {
    this.assertIndex(index);
    this.solos[index] = Boolean(solo);
    this.apply();
  }

  assertIndex(index) {
    if (!Number.isInteger(index) || index < 0 || index >= this.gainNodes.length) {
      throw new RangeError("Mixer track index is out of range");
    }
  }

  apply() {
    const hasSolo = this.solos.some(Boolean);
    // Silenced by S/M (not by a gain of 0), so the UI can dim those waveforms.
    const audible = this.gainNodes.map((_node, index) => !this.mutes[index] && (!hasSolo || this.solos[index]));
    const effectiveGains = audible.map((isAudible, index) => (isAudible ? this.gains[index] : 0));
    this.gainNodes.forEach((node, index) => { node.gain.value = effectiveGains[index]; });
    this.onEffectiveGain(effectiveGains, audible);
  }
}

// An export's channels as a 16-bit WAV file, all scaled by one gain: the peak stays under 0 dBFS (version 26).
export function exportGain(channels) {
  let peak = 0;
  for (const channel of channels) for (let i = 0; i < channel.length; i++) peak = Math.max(peak, Math.abs(channel[i]));
  return peak > 0.999 ? 0.999 / peak : 1;
}

export function wavFile(channels, rate, gain = 1) {
  const frames = channels[0].length, size = frames * channels.length * 2;
  const bytes = new ArrayBuffer(44 + size), view = new DataView(bytes);
  const text = (at, value) => [...value].forEach((char, i) => view.setUint8(at + i, char.charCodeAt(0)));
  text(0, "RIFF"); view.setUint32(4, 36 + size, true); text(8, "WAVE"); text(12, "fmt ");
  view.setUint32(16, 16, true); view.setUint16(20, 1, true); view.setUint16(22, channels.length, true);
  view.setUint32(24, rate, true); view.setUint32(28, rate * channels.length * 2, true);
  view.setUint16(32, channels.length * 2, true); view.setUint16(34, 16, true);
  text(36, "data"); view.setUint32(40, size, true);
  // An Int16Array writes 3x faster than DataView.setInt16; it uses the machine's byte order, little-endian on every
  // Windows and Mac computer, as WAV wants.
  const samples = new Int16Array(bytes, 44), count = channels.length;
  for (let c = 0; c < count; c++) {
    const channel = channels[c];
    for (let i = 0, at = c; i < frames; i++, at += count) {
      const value = channel[i] * gain;
      samples[at] = Math.round((value > 1 ? 1 : value < -1 ? -1 : value) * 32767);
    }
  }
  return bytes;
}

export function snapFaderPercent(percent, max = 200) {
  const value = Number(percent);
  if (!Number.isFinite(value)) return 0;
  const clamped = Math.min(max, Math.max(0, value));
  return clamped >= 95 && clamped <= 105 ? 100 : clamped;
}

const HAVE_CURRENT_DATA = 2;  // HTMLMediaElement.readyState: the frame at the position (a paused stem stops here)
const HAVE_FUTURE_DATA = 3;  // enough data to play on
const CORRECTION_GAP_MS = 1000;  // a stem is moved back in step at most this often
const SEEK_WAIT_MS = 3000;  // after a seek while playing, all stems start together at most this late

export class SynchronizedTransport {
  constructor(tracks, {
    requestFrame = (callback) => requestAnimationFrame(callback),
    cancelFrame = (id) => cancelAnimationFrame(id),
    onTimeUpdate = () => {},
    onEnded = () => {},
    onLoopChange = () => {},
    beforePlay = () => Promise.resolve(),
    driftTolerance = 0.08,
    startOffset = 0,
    now = () => Date.now(),
    setTimer = (callback, ms) => setTimeout(callback, ms),
    clearTimer = (id) => clearTimeout(id),
  } = {}) {
    if (tracks.length < 1 || tracks.length > STEM_ORDER.length) {
      throw new Error(`Expected 1-${STEM_ORDER.length} synchronized tracks`);
    }
    this.tracks = tracks;
    this.requestFrame = requestFrame;
    this.cancelFrame = cancelFrame;
    this.onTimeUpdate = onTimeUpdate;
    this.onEnded = onEnded;
    this.beforePlay = beforePlay;
    this.driftTolerance = driftTolerance;
    this.now = now;
    this.corrected = new Map();  // track -> when it was last moved back in step
    this.resumeAfterSeek = null;  // when a seek while playing paused the stems; they start together (resumeIfReady)
    // A timer, not the animation frame: Chrome stops animation frames in a hidden or covered window, and the
    // stems must start again even when the user seeks and switches to another window.
    this.setTimer = setTimer;
    this.clearTimer = clearTimer;
    this.resumeTimer = null;
    // Positions are song time: 0 is where the music starts, startOffset seconds into the files.
    this.startOffset = Math.max(0, Number(startOffset) || 0);
    // Speeds other than 100 % play the same stems through Signalsmith Stretch (see StretchEngine).
    this.rate = 1;
    this.stretch = null;
    // Practice (version 24): the decoded stems as they are at 100 % (BufferEngine). Signalsmith smears note starts
    // by 10-20 ms even at 100 %, too much to score timing against.
    this.exact = null;
    // The stretch engine at 100 % too, once attached: Safari on iPhone resumes streamed stems one after another.
    this.alwaysStretch = false;
    // {start, end} in song time while a loop plays: always through the decoded engine (gapless, sample-locked).
    this.loop = null;
    this.onLoopChange = onLoopChange;
    this.frameId = null;
    this.playing = false;
    // File seconds while paused: Safari may move a paused stem later on its own (a position from before the
    // pause applied after a seek), so the paused position is kept here rather than read from the stems.
    this.pausedAt = null;
    this.playAttempt = 0;
    this.syncFrame = this.syncFrame.bind(this);
  }

  get mediaDuration() {
    const durations = this.tracks.map((track) => track.duration)
      .filter((duration) => Number.isFinite(duration) && duration >= 0);
    return durations.length === this.tracks.length ? Math.min(...durations) : 0;
  }

  get duration() {
    return Math.max(0, this.mediaDuration - this.startOffset);
  }

  // The decoded engine that plays now: the exact one at 100 % when there is one, else the stretch engine.
  get engine() {
    return this.exact !== null && this.rate === 1 ? this.exact : this.stretch;
  }

  get stretching() {
    return this.engine !== null && (this.rate !== 1 || this.alwaysStretch || this.loop !== null);
  }

  inLoop(position) {
    return this.loop !== null && position >= this.loop.start && position < this.loop.end;
  }

  // Sets or drops the loop (song time; the stretch engine must be attached). A position outside it moves to its
  // start; `at` is where to go when dropping it. Playing goes on through the engine change, like a speed change.
  async setLoop(loop, at = null) {
    const position = at ?? this.currentTime;
    const wasPlaying = this.playing;
    if (wasPlaying) this.pause();
    this.loop = loop;
    for (const engine of [this.stretch, this.exact]) {
      if (engine) engine.loop = loop && { start: loop.start + this.startOffset, end: loop.end + this.startOffset };
    }
    this.seek(loop && !this.inLoop(position) ? loop.start : position);
    this.onLoopChange(loop);
    if (wasPlaying) await this.play();
  }

  // The position heard: the median of the stems that are actually playing, so one stem still loading (whose time
  // stands still) neither freezes the shown time nor pulls the others back; the first stem when none plays.
  get mediaTime() {
    if (this.stretching) return this.engine.position;
    if (!this.playing && this.pausedAt !== null) return this.pausedAt;
    const live = this.tracks.filter((track) => !track.paused && !track.seeking && track.readyState >= HAVE_FUTURE_DATA)
      .map((track) => track.currentTime).sort((a, b) => a - b);
    return live.length ? live[live.length >> 1] : this.tracks[0].currentTime;
  }

  get currentTime() {
    return Math.max(0, this.mediaTime - this.startOffset);
  }

  seek(seconds) {
    const requested = Number.isFinite(Number(seconds)) ? Number(seconds) : 0;
    const position = Math.min(Math.max(0, requested), this.duration || Math.max(0, requested));
    if (this.loop && !this.inLoop(position)) {  // a seek out of the loop drops it
      this.setLoop(null, position).catch(() => {});
      return position;
    }
    // While playing, the stems stop for the seek and start again together once each has data there (syncFrame);
    // otherwise those already loaded ran ahead while the others loaded, and were pulled back afterwards.
    if (this.playing && !this.stretching) {
      this.tracks.forEach((track) => track.pause());
      this.resumeAfterSeek = this.now();
      this.waitToResume();
    }
    // The stems keep the position in both engines, so a speed change never jumps.
    this.pausedAt = position + this.startOffset;
    this.tracks.forEach((track) => { track.currentTime = this.pausedAt; });
    if (this.stretching) this.engine.seek(position + this.startOffset);
    this.onTimeUpdate(position);
    return position;
  }

  // Speed with the pitch kept: 100 % streams the stems as they are; any other speed hands them to the
  // stretch engine at the same position (it must be attached first, see StretchEngine).
  async setPlaybackRate(rate) {
    if (rate === this.rate) return;
    const position = this.currentTime;
    const wasPlaying = this.playing;
    if (wasPlaying) this.pause();
    this.rate = rate;
    if (this.stretch) this.stretch.rate = rate;
    this.seek(position);
    if (wasPlaying) await this.play();
  }

  // Sets or drops the exact engine; playing goes on through the change.
  async setExact(engine) {
    const position = this.currentTime;
    const wasPlaying = this.playing;
    if (wasPlaying) this.pause();
    this.exact = engine;
    if (engine) engine.loop = this.loop && { start: this.loop.start + this.startOffset, end: this.loop.end + this.startOffset };
    this.seek(position);
    if (wasPlaying) await this.play();
  }

  // The decoded engine at 100 % too (iPhone, practice); playing goes on through the change, like a speed change.
  async setAlwaysStretch(on) {
    if (on === this.alwaysStretch) return;
    const position = this.currentTime;
    const wasPlaying = this.playing;
    if (wasPlaying) this.pause();
    this.alwaysStretch = on;
    this.seek(position);
    if (wasPlaying) await this.play();
  }

  // The song second heard at an AudioContext time: only the decoded engine runs on that clock, so null while the
  // stems stream or nothing plays, and for a time before the last seek or start.
  songTimeAt(contextTime) {
    if (!this.playing || !this.stretching || contextTime < this.engine.segment.output) return null;  // before the last seek
    return this.engine.positionAt(contextTime) - this.startOffset;
  }

  async play() {
    if (this.playing) return;
    // Playing as soon as the start is requested, so a quick second toggle pauses instead of
    // starting again while the six tracks are still confirming playback.
    this.playing = true;
    if (this.stretching) {
      await this.beforePlay();
      if (!this.playing) return;
      this.engine.play(this.pausedAt ?? this.tracks[0].currentTime);
      this.scheduleFrame();
      return;
    }
    if (this.pausedAt !== null) {
      this.tracks.forEach((track) => {
        if (Math.abs(track.currentTime - this.pausedAt) > this.driftTolerance) track.currentTime = this.pausedAt;
      });
    }
    // A start cancelled by a pause may be refused by the browser only after the next start: that refusal is old news.
    const attempt = ++this.playAttempt;
    try {
      const ready = this.beforePlay();
      // Invoke every play() in the same gesture before awaiting any promise.
      const playPromises = this.tracks.map((track) => track.play());
      await Promise.all([ready, ...playPromises]);
      if (this.playing) this.scheduleFrame();
    } catch (error) {
      if (!this.playing || attempt !== this.playAttempt) return; // paused while starting: an intentional stop, not a failure
      this.pause();
      throw error;
    }
  }

  pause() {
    const heard = this.mediaTime;
    this.playing = false;
    this.resumeAfterSeek = null;
    if (this.resumeTimer !== null) {
      this.clearTimer(this.resumeTimer);
      this.resumeTimer = null;
    }
    if (this.frameId !== null) {
      this.cancelFrame(this.frameId);
      this.frameId = null;
    }
    this.tracks.forEach((track) => track.pause());
    this.pausedAt = heard;
    if (this.stretching) {
      this.pausedAt = this.engine.pause();
      this.tracks.forEach((track) => { track.currentTime = this.pausedAt; });
    }
  }

  stop() {
    this.pause();
    if (this.loop) this.setLoop(null, 0);
    else this.seek(0);
  }

  waitToResume() {
    if (this.resumeTimer !== null) this.clearTimer(this.resumeTimer);
    this.resumeTimer = this.setTimer(() => {
      this.resumeTimer = null;
      if (!this.resumeIfReady()) this.waitToResume();
    }, 50);
  }

  // After a seek while playing: start all stems together once each has data at the new position (a paused stem
  // loads only up to that frame, HAVE_CURRENT_DATA), or after SEEK_WAIT_MS anyway. Returns true when done.
  resumeIfReady() {
    if (this.resumeAfterSeek === null || !this.playing) return true;
    const ready = this.tracks.every((track) => !track.seeking && track.readyState >= HAVE_CURRENT_DATA);
    if (!ready && this.now() - this.resumeAfterSeek < SEEK_WAIT_MS) return false;
    this.resumeAfterSeek = null;  // once per seek: never paused again by the sync
    this.tracks.forEach((track) => { const started = track.play(); if (started) started.catch(() => {}); });
    return true;
  }

  scheduleFrame() {
    if (this.playing && this.frameId === null) {
      this.frameId = this.requestFrame(this.syncFrame);
    }
  }

  syncFrame() {
    this.frameId = null;
    if (!this.playing) return;
    const masterTime = this.mediaTime;
    if (this.stretching) {
      if (this.mediaDuration > 0 && masterTime >= this.mediaDuration) {
        this.pause();
        this.onEnded();
        return;
      }
      this.onTimeUpdate(Math.max(0, masterTime - this.startOffset));
      this.scheduleFrame();
      return;
    }
    if (this.tracks[0].ended || (this.mediaDuration > 0 && masterTime >= this.mediaDuration)) {
      this.pause();
      this.onEnded();
      return;
    }
    if (!this.resumeIfReady()) {  // still waiting after a seek (the timer also checks, see waitToResume)
      this.onTimeUpdate(Math.max(0, this.tracks[0].currentTime - this.startOffset));
      this.scheduleFrame();
      return;
    }
    // A stem still loading (a busy server answers its next chunk late, or a seek is under way) is left alone:
    // seeking it after the others aborted its pending load every frame and kept it silent for many seconds.
    // A stem that can play is moved back in step, but not more often than once a second.
    const now = this.now();
    for (const track of this.tracks) {
      if (track.seeking || track.readyState < HAVE_FUTURE_DATA) continue;
      if (Math.abs(track.currentTime - masterTime) > this.driftTolerance
          && now - (this.corrected.get(track) ?? -Infinity) >= CORRECTION_GAP_MS) {
        track.currentTime = masterTime;
        this.corrected.set(track, now);
      }
    }
    this.onTimeUpdate(Math.max(0, masterTime - this.startOffset));
    this.scheduleFrame();
  }
}

// Signalsmith Stretch nodes, one per stem, fed with the decoded stems and given identical schedules,
// so they stay sample-locked. Positions are file seconds.
export class StretchEngine {
  constructor(context, nodes, createStretch) {
    this.context = context;
    this.nodes = nodes;
    this.createStretch = createStretch;
    this.rate = 1;
    this.playing = false;
    this.paused = 0;
    this.loop = null;  // {start, end} in file seconds
  }

  // decoded: AudioBuffers in stem order; outputs: the mixer's gain nodes, so S/M and faders still apply.
  static async create(context, createStretch, decoded, outputs, onNode = () => {}) {
    const nodes = [];
    for (const [index, buffer] of decoded.entries()) {
      nodes.push(await stretchNode(context, createStretch, buffer, outputs[index]));
      onNode();
    }
    return new StretchEngine(context, nodes, createStretch);
  }

  // One more buffer on the stems' schedule (the practice take, version 31): stretched like them, its pitch kept.
  async add(buffer, output) {
    const node = await stretchNode(this.context, this.createStretch, buffer, output);
    if (this.playing) node.schedule({ outputTime: this.segment.output, active: true, input: this.segment.input, rate: this.rate, ...this.loopFields });
    this.nodes.push(node);
    return node;
  }

  remove(node) {
    this.nodes = this.nodes.filter((item) => item !== node);
    node.schedule({ active: false });
    node.disconnect();
  }

  // The position heard now, from our own schedule and the AudioContext clock (the clock the metronome
  // uses). The nodes' reported inputTime runs ahead of what is heard by their latency (tenths of a
  // second at low speeds) and only updates every 20 ms, so it put the clicks early.
  get position() {
    return this.playing ? this.positionAt(this.context.currentTime) : this.paused;
  }

  // The file second heard at a clock time of the current schedule (the practice plugin maps its recording with it).
  positionAt(time) {
    return wrapLoop(this.segment.input + Math.max(0, time - this.segment.output) * this.rate, this.loop);
  }

  // The nodes jump back from loopEnd to loopStart themselves; loopEnd 0 is no loop.
  get loopFields() {
    return { loopStart: this.loop ? this.loop.start : 0, loopEnd: this.loop ? this.loop.end : 0 };
  }

  play(input) {
    this.playing = true;
    this.paused = input;
    // outputTime (not the README's `output`) is the field this release reads for the start time.
    const when = this.context.currentTime;
    this.segment = { input, output: when };
    this.nodes.forEach((node) => node.schedule({ outputTime: when, active: true, input, rate: this.rate, ...this.loopFields }));
  }

  seek(input) {
    this.paused = input;
    if (!this.playing) return;
    const when = this.context.currentTime;
    this.segment = { input, output: when };
    this.nodes.forEach((node) => node.schedule({ outputTime: when, input, rate: this.rate, ...this.loopFields }));
  }

  pause() {
    const position = this.position;
    this.playing = false;
    this.paused = position;
    this.nodes.forEach((node) => node.schedule({ active: false, input: position }));
    return position;
  }
}

async function stretchNode(context, createStretch, buffer, output) {
  const node = await createStretch(context);
  await node.addBuffers(Array.from({ length: buffer.numberOfChannels }, (_, c) => buffer.getChannelData(c)));
  await node.setUpdateInterval(0.02);
  node.connect(output);
  return node;
}

// A position played on past a loop's end, folded back into the loop (it repeats from its start).
function wrapLoop(position, loop) {
  if (!loop || position < loop.end) return position;
  return loop.start + ((position - loop.start) % (loop.end - loop.start));
}

// A loop dragged over the waveform with its ends moved to the nearest beats, so it starts and ends on a click;
// at least one beat long. Without beats it stays as dragged. Song time.
export function snapLoop(from, to, beats) {
  const start = Math.min(from, to);
  const end = Math.max(from, to);
  if (!beats || beats.length < 2) return { start, end };
  const nearest = (time) => {
    const index = firstBeatAtOrAfter(beats, time);
    if (index === 0) return 0;
    if (index === beats.length) return beats.length - 1;
    return time - beats[index - 1] <= beats[index] - time ? index - 1 : index;
  };
  let first = nearest(start);
  let last = nearest(end);
  if (last <= first) last = first + 1;
  if (last >= beats.length) {
    last = beats.length - 1;
    first = Math.min(first, last - 1);
  }
  return { start: beats[first], end: beats[last] };
}

// A source started at the AudioContext's present time sounds late: the audio thread has already moved on by one to
// four 128-frame blocks when start() arrives, and a past start time is not caught up. Started this much ahead, it
// sounds exactly where `segment` says (version 31: the practice take was placed 3-12 ms off by turns).
const START_LEAD = 0.03;

// The decoded stems as plain buffer sources started at one AudioContext time: what a page over plain http
// can do (no AudioWorklet there, so no stretch). 100 % only; same interface as StretchEngine.
export class BufferEngine {
  constructor(context, buffers, outputs) {
    this.context = context;
    this.buffers = [...buffers];  // copies: add() puts the take in, not into the mixer's lists
    this.outputs = outputs.slice(0, buffers.length);  // the mixer's list also holds the plugins' rows
    this.rate = 1;
    this.playing = false;
    this.paused = 0;
    this.sources = [];
    this.loop = null;  // {start, end} in file seconds
  }

  get position() {
    return this.playing ? this.positionAt(this.context.currentTime) : this.paused;
  }

  positionAt(time) {
    return wrapLoop(this.segment.input + Math.max(0, time - this.segment.output), this.loop);
  }

  play(input) {
    this.playing = true;
    this.seek(input);
  }

  seek(input) {
    this.paused = input;
    if (!this.playing) return;
    this.stopSources();
    const when = this.context.currentTime + START_LEAD;
    this.segment = { input, output: when };
    this.sources = this.buffers.map((buffer, index) => this.start(buffer, this.outputs[index], when, input));
  }

  start(buffer, output, when, input) {
    const source = this.context.createBufferSource();
    source.buffer = buffer;
    if (this.loop) {
      source.loop = true;
      source.loopStart = this.loop.start;
      source.loopEnd = this.loop.end;
    }
    source.connect(output);
    source.start(when, Math.min(input, buffer.duration));
    return source;
  }

  // One more buffer on the stems' clock (the practice take, version 31), as StretchEngine.add.
  add(buffer, output) {
    this.buffers.push(buffer);
    this.outputs.push(output);
    if (this.playing) {
      const when = this.context.currentTime + START_LEAD;
      this.sources.push(this.start(buffer, output, when, this.positionAt(when)));
    }
    return buffer;
  }

  remove(buffer) {
    const index = this.buffers.indexOf(buffer);
    if (index < 0) return;
    const [source] = this.playing ? this.sources.splice(index, 1) : [];
    if (source) {
      try { source.stop(); } catch (_error) { /* already ended */ }
      source.disconnect();
    }
    this.buffers.splice(index, 1);
    this.outputs.splice(index, 1);
  }

  pause() {
    const position = this.position;
    this.playing = false;
    this.paused = position;
    this.stopSources();
    return position;
  }

  stopSources() {
    for (const source of this.sources) {
      try { source.stop(); } catch (_error) { /* already ended */ }
      source.disconnect();
    }
    this.sources = [];
  }
}

// A practice take's runs ({from, to} in song seconds, samples as the input gave them at run.rate, else `rate`) as one
// mono buffer of `frames` at `rate` on the song's time at 100 %, `offset` song seconds from its start (start_seconds).
// A run recorded at another speed holds more or fewer samples than its song seconds, and one saved on another device
// may have another rate: `fit(samples, runRate, frames, stretched)` makes it `frames` long with its pitch kept.
export async function songTake(runs, rate, frames, offset, fit) {
  const out = new Float32Array(frames);
  for (const run of runs) {
    const runRate = run.rate || rate, span = Math.round((run.to - run.from) * rate);
    const at = Math.round((run.from + offset) * rate), skip = Math.max(0, -at);
    if (!(span > 0) || !run.samples.length || at >= frames) continue;
    const stretched = Math.abs(run.samples.length / ((run.to - run.from) * runRate) - 1) >= 0.002;
    const placed = !stretched && runRate === rate ? run.samples : await fit(run.samples, runRate, span, stretched);
    out.set(placed.subarray(skip, Math.max(skip, Math.min(placed.length, frames - at))), at + skip);
  }
  return out;
}

// Metronome volume: 50 % is about as loud as the project, 100 % twice as loud.
export function metronomeGain(percent) {
  return (Math.min(100, Math.max(0, Number(percent) || 0)) / 50) * 0.5;
}

// Index of the first beat at or after a song time (beats are sorted).
// Speech or free-time music gives beats no metronome can follow (20 BPM on a spoken clip): show "no rhythm".
// The song's tempo at songTime from the analysis' [[time, bpm], ...] (every four beats; one entry when steady).
export function tempoAt(tempo, songTime) {
  if (!tempo || !tempo.length) return null;
  let low = 0;
  let high = tempo.length - 1;
  while (low < high) {  // the last entry at or before songTime
    const middle = (low + high + 1) >> 1;
    if (tempo[middle][0] <= songTime) low = middle;
    else high = middle - 1;
  }
  return tempo[low][1];
}

// "150 BPM", "151.1 BPM": the tempo heard at this playback speed, to one decimal without a trailing ".0".
export function formatBpm(bpm, rate = 1) {
  return bpm ? `${Math.round(bpm * rate * 10) / 10} BPM` : "";
}

export function rhythmFound(result) {
  return Boolean(result) && result.bpm >= 40 && result.bpm <= 240 && result.beats.length >= 8;
}

export function firstBeatAtOrAfter(beats, songTime) {
  let low = 0;
  let high = beats.length;
  while (low < high) {
    const middle = (low + high) >> 1;
    if (beats[middle] < songTime - 1e-6) low = middle + 1;
    else high = middle;
  }
  return low;
}

// Count-in on the song's grid: the press is beat 0 (silent), then `count` clicks one beat apart, and
// the next beat after the last click is the song's first beat at or after `position`. Music before
// that beat (a pickup) starts during the count-in. Times are on the AudioContext clock.
export function countInPlan(beats, position, now, count = 4, rate = 1) {
  const index = Math.min(firstBeatAtOrAfter(beats, position), Math.max(0, beats.length - 2));
  if (beats.length < 2) return null;
  const gaps = beats.slice(index, index + 5).map((beat, i, near) => (i ? beat - near[i - 1] : null)).filter((gap) => gap > 0);
  // A song second lasts 1/rate clock seconds at a changed speed.
  const period = gaps.sort((a, b) => a - b)[gaps.length >> 1] / rate;
  let downbeat = now + (count + 1) * period;
  let audioStart = downbeat - Math.max(0, beats[index] - position) / rate;
  if (audioStart < now) {  // a pickup longer than the count-in: push everything later
    downbeat += now - audioStart;
    audioStart = now;
  }
  const clicks = Array.from({ length: count }, (_, i) => downbeat - (count - i) * period);
  return { clicks, audioStart, period };
}

// Clicks on the song's own beats, scheduled slightly ahead on the AudioContext clock: a timer alone
// would jitter. update() runs on every transport frame with the current song time.
export class Metronome {
  constructor(context, output, { lookahead = 0.12 } = {}) {
    this.context = context;
    this.output = output;
    this.lookahead = lookahead;
    this.rate = 1;  // playback speed: a song second lasts 1/rate clock seconds
    this.loop = null;  // {start, end} in song time: clicks go on from its start before the jump back
    this.beats = [];
    this.next = 0;
    this.wrapNext = null;  // the next beat scheduled after the loop's jump back
    this.lastSongTime = null;
    this.pending = [];
    this.clicks = 0;
  }

  setBeats(beats) {
    this.beats = beats;
    this.reset();
  }

  // Forget scheduled clicks (pause, seek, switching off); the next update picks up from there.
  reset() {
    const now = this.context.currentTime;
    for (const { oscillator, when } of this.pending) {
      if (when > now) {
        try { oscillator.stop(); } catch (_error) { /* already stopped */ }
      }
    }
    this.pending = [];
    this.lastSongTime = null;
    this.wrapNext = null;
  }

  update(songTime) {
    if (!this.beats.length) return;
    const loop = this.loop;
    const reach = this.lookahead * this.rate;
    // The loop's own jump back: the clicks after it are already scheduled, so it is not a seek.
    const wrapped = loop !== null && this.lastSongTime !== null && songTime < this.lastSongTime - 0.05
      && this.lastSongTime >= loop.end - reach - 0.25 && songTime <= loop.start + 0.25;
    const jumped = !wrapped && (this.lastSongTime === null || songTime < this.lastSongTime - 0.05 || songTime > this.lastSongTime + 0.5);
    if (jumped) {
      this.reset();
      this.next = firstBeatAtOrAfter(this.beats, songTime);
    }
    if (wrapped) {
      this.next = this.wrapNext ?? firstBeatAtOrAfter(this.beats, songTime);
      this.wrapNext = null;
    }
    this.lastSongTime = songTime;
    const now = this.context.currentTime;
    this.pending = this.pending.filter(({ when }) => when > now);
    const end = loop ? loop.end : Infinity;
    while (this.next < this.beats.length && this.beats[this.next] <= songTime + reach && this.beats[this.next] < end - 1e-6) {
      this.click(now + Math.max(0, this.beats[this.next] - songTime) / this.rate);
      this.next += 1;
    }
    if (loop && songTime + reach >= end) {  // the loop's first beats, heard right after its end
      if (this.wrapNext === null) this.wrapNext = firstBeatAtOrAfter(this.beats, loop.start);
      while (this.wrapNext < this.beats.length && this.beats[this.wrapNext] < end - 1e-6
          && this.beats[this.wrapNext] - loop.start <= songTime + reach - end) {
        this.click(now + (end - songTime + this.beats[this.wrapNext] - loop.start) / this.rate);
        this.wrapNext += 1;
      }
    }
  }

  click(when) {
    const oscillator = this.context.createOscillator();
    const envelope = this.context.createGain();
    oscillator.frequency.value = 1200;
    envelope.gain.setValueAtTime(0, when);
    envelope.gain.linearRampToValueAtTime(1, when + 0.002);
    envelope.gain.exponentialRampToValueAtTime(0.001, when + 0.05);
    oscillator.connect(envelope);
    envelope.connect(this.output);
    oscillator.start(when);
    oscillator.stop(when + 0.06);
    this.pending.push({ oscillator, when });
    this.clicks += 1;
  }
}

// Where to draw the playhead: Chrome moves a media element's currentTime in steps of up to a quarter second,
// so between them the line runs on by the frame clock at the playback rate. It never steps back (the next
// reading may be a little behind the guess), except on a seek or a pause, and guesses at most 0.3 s ahead.
export class PlayheadClock {
  constructor() {
    this.anchor = null;  // {reported, at}: the last new reading and when it came
    this.shown = 0;
  }

  position(reported, now, playing, rate = 1) {
    if (!playing || this.anchor === null || Math.abs(reported - this.shown) > 0.5) {
      this.anchor = playing ? { reported, at: now } : null;
      this.shown = reported;
      return reported;
    }
    if (reported !== this.anchor.reported) this.anchor = { reported, at: now };
    const elapsed = Math.min(0.3, (now - this.anchor.at) / 1000);
    this.shown = Math.max(this.shown, this.anchor.reported + elapsed * rate);
    return this.shown;
  }
}

export { STEM_ORDER };
