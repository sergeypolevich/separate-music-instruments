// Practice accuracy (version 33): how a recorded take matches the chosen stem, note by note. Pure functions (no page),
// run on the take's samples and the stem's, so the same code works in the browser, on the phones and in node tests.
//
// Onsets: three detection functions on 5 ms frames, each divided by its mean and summed: log spectral flux against a
// 3-bin maximum two frames back (SuperFlux: a vibrato is no new note), the same flux in the 1-5 kHz attack band, and
// the complex-domain deviation (a note that starts while the previous one rings). A peak is the highest within ±30 ms,
// above the ±100 ms mean, 40 ms after the last one and louder than the noise; its time is moved to where the level
// first reaches half way from the quiet before to the peak after, the same rule for the take and the stem, so a
// constant bias of the rule cancels out. Where the level dips under half and rises over double again within 60 ms
// (dipOnsets), that is the note's start instead; else where the player's backward rule finds one (backOnsets: walking
// back, an even fade breaks off); the spectral peak stays for notes with neither (legato). Starts closer than a gap
// (judge: 0.8 of a sixteenth at the song's tempo) are one note, the strongest: a string's second bump after its pluck.
// Chosen on Mr Brightside's unbroken bass eighths 14-31 s (stem and two takes, 252 notes): 35 missed or extra before,
// 8 after. The bass goes further (bassOnsets): SuperFlux finds the notes, these starts time them; none missed or extra.

export const FRAME = 1024;  // samples at 44.1 or 48 kHz: 21-23 ms
export const HOP = 0.005;  // seconds between frames
// Real milliseconds at the played speed (Câmara et al., JASA 2026: the smallest offsets players hear): on time up to
// the first, a little off up to the second, off beyond.
export const GRADES = {
  drums: [0.020, 0.040],
  bass: [0.030, 0.060],
  guitar: [0.030, 0.060],
  piano: [0.030, 0.060],
  other: [0.030, 0.060],
  vocals: [0.040, 0.080],
};
const PITCHED = { bass: "pitch", vocals: "pitch", guitar: "chroma", piano: "chroma" };  // drums, other: timing only

// In-place radix-2 FFT of re/im (length a power of two); the bit reversal and the twiddles are made once per size.
const TABLES = new Map();
function tables(n) {
  let t = TABLES.get(n);
  if (t) return t;
  const rev = new Uint32Array(n);
  for (let i = 1, j = 0; i < n; i++) { let bit = n >> 1; for (; j & bit; bit >>= 1) j ^= bit; j ^= bit; rev[i] = j; }
  const cos = new Float64Array(n / 2), sin = new Float64Array(n / 2);
  for (let k = 0; k < n / 2; k++) { cos[k] = Math.cos((-2 * Math.PI * k) / n); sin[k] = Math.sin((-2 * Math.PI * k) / n); }
  TABLES.set(n, (t = { rev, cos, sin }));
  return t;
}
function fft(re, im) {
  const n = re.length, { rev, cos, sin } = tables(n);
  for (let i = 1; i < n; i++) { const j = rev[i]; if (i < j) { let x = re[i]; re[i] = re[j]; re[j] = x; x = im[i]; im[i] = im[j]; im[j] = x; } }
  for (let size = 2; size <= n; size <<= 1) {
    const half = size >> 1, step = n / size;
    for (let start = 0; start < n; start += size) {
      for (let k = 0; k < half; k++) {
        const a = start + k, b = a + half, wr = cos[k * step], wi = sin[k * step];
        const tr = re[b] * wr - im[b] * wi, ti = re[b] * wi + im[b] * wr;
        re[b] = re[a] - tr; im[b] = im[a] - ti; re[a] += tr; im[a] += ti;
      }
    }
  }
}

const hann = new Float64Array(FRAME).map((_, i) => 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / FRAME));

// The summed detection function, one value per HOP, and each frame's level (RMS) for the noise gate.
export function detection(samples, rate) {
  const hop = Math.round(rate * HOP), bins = FRAME / 2, count = Math.max(0, Math.floor((samples.length - FRAME) / hop) + 1);
  const lowBin = Math.round((1000 * FRAME) / rate), highBin = Math.min(bins - 1, Math.round((5000 * FRAME) / rate));
  const flux = new Float64Array(count), band = new Float64Array(count), complex = new Float64Array(count), level = new Float64Array(count);
  const re = new Float64Array(FRAME), im = new Float64Array(FRAME);
  let log1 = new Float64Array(bins), log2 = new Float64Array(bins);  // log magnitudes one and two frames back
  let mag1 = new Float64Array(bins), phase1 = new Float64Array(bins), phase2 = new Float64Array(bins);
  for (let t = 0; t < count; t++) {
    const at = t * hop;
    let energy = 0;
    for (let i = 0; i < FRAME; i++) { const v = samples[at + i]; energy += v * v; re[i] = v * hann[i]; im[i] = 0; }
    level[t] = Math.sqrt(energy / FRAME);
    fft(re, im);
    const log = new Float64Array(bins), mag = new Float64Array(bins), phase = new Float64Array(bins);
    let f = 0, b = 0, c = 0;
    for (let k = 0; k < bins; k++) {
      mag[k] = Math.hypot(re[k], im[k]);
      phase[k] = Math.atan2(im[k], re[k]);
      log[k] = Math.log1p(100 * mag[k]);
      const before = Math.max(log2[Math.max(0, k - 1)], log2[k], log2[Math.min(bins - 1, k + 1)]);
      const rise = Math.max(0, log[k] - before);
      f += rise;
      if (k >= lowBin && k <= highBin) b += rise;
      if (mag[k] > mag1[k]) {  // only where the energy grows: a note ending is no onset
        const expected = 2 * phase1[k] - phase2[k];
        c += Math.hypot(mag[k] - mag1[k] * Math.cos(phase[k] - expected), mag1[k] * Math.sin(phase[k] - expected));
      }
    }
    if (t >= 2) { flux[t] = f; band[t] = b; complex[t] = c; }
    log2 = log1; log1 = log; mag1 = mag; phase2 = phase1; phase1 = phase;
  }
  const mean = (values) => values.reduce((sum, v) => sum + v, 0) / (values.length || 1) || 1;
  const [mf, mb, mc] = [mean(flux), mean(band), mean(complex)];
  const odf = new Float64Array(count).map((_, t) => flux[t] / mf + band[t] / mb + complex[t] / mc);
  return { odf, level, hop };
}

// The loudest sample of each millisecond (exact milliseconds: 44.1 samples each at 44.1 kHz).
function msPeaks(samples, rate) {
  const ms = new Float64Array(Math.ceil((samples.length * 1000) / rate));
  for (let i = 0; i < samples.length; i++) { const v = Math.abs(samples[i]), k = Math.floor((i * 1000) / rate); if (v > ms[k]) ms[k] = v; }
  return ms;
}

// The level envelope: the loudest sample of the 30 ms up to each millisecond. A shorter window ripples with a bass
// note's own period (24 ms at 41 Hz), and the half-rise point jumps by that period; the attack is not moved.
function envelope(samples, rate) {
  const ms = msPeaks(samples, rate), out = new Float64Array(ms.length);
  for (let i = 0; i < ms.length; i++) { let top = 0; for (let k = Math.max(0, i - 29); k <= i; k++) if (ms[k] > top) top = ms[k]; out[i] = top; }
  return out;
}

function quantile(values, q) {
  const sorted = Float64Array.from(values).sort();
  return sorted.length ? sorted[Math.min(sorted.length - 1, Math.floor(q * sorted.length))] : 0;
}

// The level of sound, not noise: 10 dB over the quietest tenth, but never above 20 dB under the loud part (a bass
// that never rests has no quiet tenth), and over -60 dBFS.
const gateOf = (levels) => Math.max(0.001, Math.min(3.16 * quantile(levels, 0.1), 0.1 * quantile(levels, 0.95)));

// How many milliseconds apart the loudest peaks repeat around each 50 ms (a note's period, or half of it for a
// symmetric wave): the shortest lag of the per-ms peaks' autocorrelation over 120 ms nearly as strong as the best,
// over the sounding milliseconds only (a rest beside a note would make every short lag look alike); where nothing
// repeats, the nearest stretch's.
function cycles(ms) {
  const out = new Float64Array(Math.ceil(ms.length / 50));
  for (let b = 0; b < out.length; b++) {
    const from = Math.max(0, b * 50 - 35), to = Math.min(ms.length, from + 120);
    let top = 0, mean = 0, count = 0;
    for (let i = from; i < to; i++) top = Math.max(top, ms[i]);
    const sounding = (i) => ms[i] >= 0.1 * top;
    for (let i = from; i < to; i++) if (sounding(i)) { mean += ms[i]; count++; }
    if (count < 60) continue;
    mean /= count;
    const r = (lag) => { let s = 0, n = 0; for (let i = from; i + lag < to; i++) if (sounding(i) && sounding(i + lag)) { s += (ms[i] - mean) * (ms[i + lag] - mean); n++; } return n > 30 ? s / n : 0; };
    const r0 = r(0), values = [];
    if (!(r0 > 0)) continue;
    for (let lag = 2; lag <= 41; lag++) values[lag] = r(lag) / r0;
    // local maxima only: the level's own rise or fall makes the shortest lags the strongest
    const peaks = [];
    for (let lag = 3; lag <= 40; lag++) if (values[lag] > values[lag - 1] && values[lag] >= values[lag + 1]) peaks.push(lag);
    const best = Math.max(0, ...peaks.map((lag) => values[lag]));
    if (best >= 0.3) out[b] = peaks.find((lag) => values[lag] >= 0.85 * best);
  }
  for (let b = 0; b < out.length; b++) for (let d = 1; !out[b] && d <= 3; d++) out[b] = (b + d < out.length && out[b + d] && !isNaN(out[b + d]) ? out[b + d] : 0) || (b >= d ? out[b - d] : 0);
  return out;
}

export const DIP = 2;  // the level falls under 1/DIP of what it was and rises over DIP times the low again
const SHARP = 60;  // ms the fall and the rise each take at most: a ringing note fades by half in hundreds

// Note starts where the level dips and rises again: a player stops the string and plucks it again. The level is the
// loudest sample of 0.8 of a cycle around each millisecond (a shorter window ripples with the wave, a whole cycle
// hides a dip shorter than one: fitted on four starts marked by hand on a stem and a take, all within 5 ms). A start is where the cycle level, at its lowest, is under 1/DIP of the loudest sample in the
// SHARP ms before (or under the noise gate: a note after a rest) and the loudest in the SHARP ms after is over DIP
// times it; its time is where the level first reaches the geometric middle between the low and that loudest sample.
function cycleLevel(ms) {
  const per = cycles(ms), n = ms.length, level = new Float64Array(n);
  const half = (t) => { const p = per[Math.floor(t / 50)]; return p ? Math.min(18, Math.max(2, Math.round(0.4 * p))) : 5; };
  for (let t = 0; t < n; t++) { const h = half(t); let top = 0; for (let u = Math.max(0, t - h); u <= Math.min(n - 1, t + h); u++) if (ms[u] > top) top = ms[u]; level[t] = top; }
  return { level, half };
}

function dipOnsets(ms, { level, half }, gate) {
  const n = ms.length, found = [];
  for (let t = 1; t < n - 1; t++) {
    const low = level[t];
    if (!(low <= level[t - 1] && low < level[t + 1])) continue;  // the end of a low, where the level starts to rise
    const h = half(t);
    let before = 0, after = 0, peak = t;
    for (let u = Math.max(0, t - SHARP); u < t - h; u++) if (ms[u] > before) before = ms[u];
    for (let u = t + h + 1; u <= Math.min(n - 1, t + SHARP); u++) if (ms[u] > after) { after = ms[u]; peak = u; }
    if (after < gate || after < DIP * low || (before < DIP * low && low >= gate)) continue;
    const middle = Math.sqrt(Math.max(low, 1e-6) * after);
    let at = t;
    while (at < peak && ms[at] < middle) at++;
    const strength = after / Math.max(low, 1e-6), previous = found[found.length - 1];
    // two dips this close are one note: a finger touches the string, then plucks it; the pluck is the last rise
    if (previous && at / 1000 - previous.time < 0.06) { found[found.length - 1] = { time: at / 1000, strength: Math.max(strength, previous.strength) }; continue; }
    found.push({ time: at / 1000, strength });
  }
  return found;
}

// The player's backward rule (29.12): walking back in time, a ringing note's level grows evenly (an exponential fade
// is a straight line in dB); where the level just before falls clearly under that line extended back, the even fade
// has changed into something else, and a note starts there. The line is fitted to the cycle level (dipOnsets) over
// AFTER ms from each millisecond; it counts as an even fade when it stays within EVEN dB of it, sounds all along and
// falls no faster than FADE dB/ms (a muted string falls faster: extended back, that line would put a note before
// every rest). A start is where the deepest point of the BEFORE ms before lies CHANGE dB or more under the line, the
// most within 40 ms. Fitted on two songs' stems and takes, and the player's eye.
const AFTER = 18, BEFORE = 15, EVEN = 3, FADE = 0.2, CHANGE = 6;
function backOnsets({ level }) {
  const n = level.length, gate = gateOf(level), L = Float64Array.from(level, (v) => 20 * Math.log10(Math.max(v, gate / 3)));
  const sum = (f) => { const out = new Float64Array(n + 1); for (let i = 0; i < n; i++) out[i + 1] = out[i] + f(i); return out; };
  const S1 = sum(() => 1), Sx = sum((i) => i), Sy = sum((i) => L[i]), Sxy = sum((i) => i * L[i]), Sxx = sum((i) => i * i), Syy = sum((i) => L[i] * L[i]);
  const line = (a, b) => {  // the least-squares line of L over [a, b) and its RMS distance, from the running sums
    const k = S1[b] - S1[a], x = Sx[b] - Sx[a], y = Sy[b] - Sy[a], xy = Sxy[b] - Sxy[a], xx = Sxx[b] - Sxx[a], yy = Syy[b] - Syy[a];
    const slope = (k * xy - x * y) / (k * xx - x * x), icpt = (y - slope * x) / k;
    const sse = yy - 2 * slope * xy - 2 * icpt * y + slope * slope * xx + 2 * slope * icpt * x + icpt * icpt * k;
    return { slope, icpt, rms: Math.sqrt(Math.max(0, sse) / k) };
  };
  const change = new Float64Array(n);
  for (let t = BEFORE; t + AFTER <= n; t++) {
    let sounding = true;
    for (let u = t; u < t + AFTER && sounding; u++) if (level[u] < gate) sounding = false;
    if (!sounding) continue;
    const f = line(t, t + AFTER);
    if (f.rms > EVEN || f.slope < -FADE) continue;
    for (let u = t - BEFORE; u < t; u++) change[t] = Math.max(change[t], f.icpt + f.slope * u - L[u]);
  }
  const found = [];
  for (let t = 1; t < n - 1; t++) {
    if (change[t] < CHANGE) continue;
    let top = true;
    for (let u = Math.max(0, t - 40); u <= Math.min(n - 1, t + 40) && top; u++) if (change[u] > change[t] || (change[u] === change[t] && u < t)) top = false;
    if (top) found.push({ time: t / 1000, strength: 10 ** (change[t] / 20) });
  }
  return found;
}

// Starts from `first`, then those of `rest` with none of `first` within 90 ms (one note: 60 ms let a second detector's
// mark of the same note through), sorted.
function merge(first, rest) {
  const out = first.map((d) => ({ ...d }));
  for (const o of rest) { const k = first.findIndex((d) => Math.abs(d.time - o.time) < 0.09); if (k < 0) out.push(o); else out[k].strength = Math.max(out[k].strength, o.strength); }
  return out.sort((a, b) => a.time - b.time);
}

// Weaker peaks come and go when the same music starts a second earlier (measured on the stems of two songs).
const MIN_STRENGTH = 2.5;

// The onsets of a signal: [{ time (seconds from its first sample), strength (how far above its surroundings) }]; of
// starts closer than `apart` seconds only the strongest stays.
export function onsets(samples, rate, apart = 0) {
  const { odf, level, hop } = detection(samples, rate);
  const fps = rate / hop, wide = Math.round(0.03 * fps), around = Math.round(0.1 * fps), gap = 0.04;
  const gate = gateOf(level), delta = 0.3 * quantile(odf, 0.5);
  const env = envelope(samples, rate), found = [];
  for (let t = 1; t < odf.length - 1; t++) {
    const v = odf[t];
    if (!(v > 0)) continue;
    let top = true, sum = 0, n = 0;
    for (let u = Math.max(0, t - around); u <= Math.min(odf.length - 1, t + wide); u++) {
      if (Math.abs(u - t) <= wide && odf[u] > v) { top = false; break; }
      if (u < t) { sum += odf[u]; n++; }  // strength against what came before: a silence after must not raise it
    }
    if (!n) continue;
    if (!top || v < sum / n + delta || v < MIN_STRENGTH * (sum / n)) continue;
    let before = 0;  // a ripple in a ringing note: far under the peak just before it
    for (let u = Math.max(0, t - Math.round(0.12 * fps)); u < t - wide; u++) before = Math.max(before, odf[u]);
    if (v < 0.25 * before) continue;
    const last = level.length - 1, loud = Math.max(level[t], level[Math.min(last, t + 2)], level[Math.min(last, t + 4)]);
    if (loud < gate) continue;
    // a weak peak must raise the level (1 dB), else it is a ripple of the ringing note; a strong one (a legato note)
    // must not lower it (1 dB), else it is a note ending
    const was = Math.min(level[Math.max(0, t - 2)], level[Math.max(0, t - 4)]);
    if (loud < (v < 3 * (sum / n) ? 1.12 : 0.89) * was) continue;
    const a = odf[t - 1], c = odf[t + 1], shift = a - 2 * v + c ? (0.5 * (a - c)) / (a - 2 * v + c) : 0;
    const centre = ((t + Math.max(-0.5, Math.min(0.5, shift))) * hop + FRAME / 2) / rate;
    const time = halfRise(env, centre);
    if (found.length && time - found[found.length - 1].time < gap) {
      if (v / (sum / n) > found[found.length - 1].strength) found[found.length - 1] = { time, strength: v / (sum / n) };
      continue;
    }
    found.push({ time, strength: v / (sum / n) });
  }
  // a dip and a rise marks a note's start where it finds one; then the backward rule; the spectral peak keeps the
  // notes with neither (legato)
  const ms = msPeaks(samples, rate), cycle = cycleLevel(ms), out = [];
  for (const o of merge(dipOnsets(ms, cycle, gate), merge(backOnsets(cycle), found))) {
    const last = out[out.length - 1];
    if (last && o.time - last.time < apart) { if (o.strength > last.strength) out[out.length - 1] = o; } else out.push(o);
  }
  return out;
}

// SuperFlux (Böck and Widmer 2013) over a log filterbank of 12 bands an octave, 30 Hz-16 kHz: the rise of each band
// against the 3-band maximum 20 ms before; frame 2048, hop 2.5 ms. A peak is the highest within -10..+50 ms and over
// the mean of the 150 ms before plus 2.5 times the median; its time is the frame's centre. Of starts closer than
// `apart` (at least 30 ms) the strongest stays.
function superFlux(samples, rate, apart) {
  const N = 2048, h = N / 2, hop = Math.round(0.0025 * rate), frames = Math.max(0, Math.floor((samples.length - N) / hop));
  const win = Float64Array.from({ length: N }, (_, i) => 0.5 - 0.5 * Math.cos((2 * Math.PI * i) / N));
  const centres = [];
  for (let f = 30; f <= 16000; f *= 2 ** (1 / 12)) { const k = Math.round((f * N) / rate); if (!centres.length || k > centres[centres.length - 1]) centres.push(k); }
  const bands = centres.slice(1, -1).map((c, i) => [centres[i], c, centres[i + 2]]), B = bands.length, lastBin = B ? bands[B - 1][2] : 0;
  const re = new Float64Array(h), im = new Float64Array(h), mag = new Float64Array(lastBin + 1), { cos, sin } = tables(N), rows = [];
  for (let n = 0; n < frames; n++) {
    // the spectrum of N real samples from one complex FFT of N/2: even samples as real, odd as imaginary, then split
    for (let i = 0; i < h; i++) { re[i] = samples[n * hop + 2 * i] * win[2 * i]; im[i] = samples[n * hop + 2 * i + 1] * win[2 * i + 1]; }
    fft(re, im);
    for (let k = 0; k <= lastBin; k++) {
      const a = k % h, b = (h - k) % h, er = 0.5 * (re[a] + re[b]), ei = 0.5 * (im[a] - im[b]), or = 0.5 * (im[a] + im[b]), oi = -0.5 * (re[a] - re[b]);
      const xr = er + or * cos[k] - oi * sin[k], xi = ei + or * sin[k] + oi * cos[k];
      mag[k] = Math.sqrt(xr * xr + xi * xi);
    }
    const row = new Float64Array(B);
    for (let b = 0; b < B; b++) {
      const [a, c, z] = bands[b];
      let v = 0;
      for (let k = a; k <= z; k++) v += mag[k] * (k <= c ? (k - a + 1) / (c - a + 1) : (z - k + 1) / (z - c + 1));
      row[b] = Math.log10(1 + v);
    }
    rows.push(row);
  }
  const L = Math.max(1, Math.round((0.02 * rate) / hop)), x = new Float64Array(frames);
  for (let n = L; n < frames; n++) {
    let v = 0;
    for (let b = 0; b < B; b++) { const d = rows[n][b] - Math.max(rows[n - L][Math.max(0, b - 1)], rows[n - L][b], rows[n - L][Math.min(B - 1, b + 1)]); if (d > 0) v += d; }
    x[n] = v;
  }
  const mean = x.reduce((s, v) => s + v, 0) / (frames || 1), scale = Math.max(quantile(x, 0.5), 0.1 * mean) || 1e-9;
  const pre = Math.round((0.01 * rate) / hop), post = Math.round((0.05 * rate) / hop), pa = Math.round((0.15 * rate) / hop), pb = Math.round((0.02 * rate) / hop);
  const sum = new Float64Array(frames + 1);
  for (let i = 0; i < frames; i++) sum[i + 1] = sum[i] + x[i];
  const found = [];
  for (let i = 0; i < frames; i++) {
    if (!(x[i] > 0)) continue;
    let top = true;
    for (let j = Math.max(0, i - pre); j <= Math.min(frames - 1, i + post) && top; j++) if (x[j] > x[i]) top = false;
    const a = Math.max(0, i - pa), b = Math.min(frames, i + pb + 1);
    if (!top || x[i] < (sum[b] - sum[a]) / (b - a) + 2.5 * scale) continue;
    const o = { time: (i * hop + N / 2) / rate, strength: x[i] / scale }, last = found[found.length - 1];
    if (last && o.time - last.time < Math.max(0.03, apart)) { if (o.strength > last.strength) found[found.length - 1] = o; } else found.push(o);
  }
  return found;
}

export const SNAP = 0.02;  // seconds: a SuperFlux start takes the time of the engine's start this close (wider merges notes)
export const MUTE = 10;  // dB: a start whose level dips this far 30-110 ms later is a string mute, not a note

// The bass's onsets: SuperFlux decides which notes there are (on unbroken bass eighths it misses and adds none), each
// timed by the nearest start of `onsets` within SNAP (SuperFlux alone is 11-14 ms late against starts marked by hand);
// then a start whose level dips by MUTE soon after is dropped: a hand muting the string, or a release. Chosen on 27
// bass takes of six songs (take 7 of Mr Brightside checked by eye). Shortcut: a note shorter than about 80 ms is
// taken for a mute; when staccato bass parts come up, tell them apart by pitch.
export function bassOnsets(samples, rate, apart = 0) {
  const fine = onsets(samples, rate), ms = msPeaks(samples, rate);
  const peak = (from, to) => { let top = 1e-9; for (let k = Math.max(0, Math.round(from * 1000)); k < Math.min(ms.length, Math.round(to * 1000)); k++) top = Math.max(top, ms[k]); return 20 * Math.log10(top); };
  return superFlux(samples, rate, apart).map((o) => {
    let best = null;
    for (const f of fine) if (Math.abs(f.time - o.time) < SNAP && (!best || Math.abs(f.time - o.time) < Math.abs(best.time - o.time))) best = f;
    return best ? { time: best.time, strength: o.strength } : o;
  }).filter((o) => {
    if (o.time < 0.15 || (o.time + 0.14) * 1000 > ms.length) return true;
    const at = peak(o.time, o.time + 0.03);
    for (let d = 0.03; d <= 0.0801; d += 0.01) if (peak(o.time + d, o.time + d + 0.03) - at < -MUTE) return false;
    return true;
  });
}

// Where the level first reaches half way from the quietest point in the 40 ms before `centre` to the loudest in the
// 30 ms after it (milliseconds of the envelope).
function halfRise(env, centre) {
  const at = Math.round(centre * 1000), from = Math.max(0, at - 40), to = Math.min(env.length - 1, at + 30);
  let low = from, high = at;
  for (let i = from; i <= at && i < env.length; i++) if (env[i] < env[low]) low = i;
  for (let i = Math.max(low, 0); i <= to; i++) if (env[i] > env[high] || high >= env.length) high = i;
  const half = (env[low] + env[high]) / 2;
  for (let i = low; i <= high; i++) if (env[i] >= half) return i / 1000;
  return centre;
}

// The pitch of a note starting at sample `at` (YIN), measured from `delay` seconds after it: { hz, clarity } or null
// when it has none. `low`: the lowest frequency looked for (bass 30 Hz, else 70 Hz).
export function pitch(samples, rate, at, low = 70, delay = 0.015) {
  const size = Math.min(8192, 2 ** Math.ceil(Math.log2(Math.max(0.04 * rate, (2.5 * rate) / low))));
  const start = Math.round(at + delay * rate), lag = Math.min(size >> 1, Math.ceil(rate / low));
  if (start < 0 || start + size + lag > samples.length) return null;
  const d = new Float64Array(lag + 1);
  for (let tau = 1; tau <= lag; tau++) {
    let sum = 0;
    for (let i = 0; i < size >> 1; i++) { const x = samples[start + i] - samples[start + i + tau]; sum += x * x; }
    d[tau] = sum;
  }
  let running = 0, best = -1;
  const norm = new Float64Array(lag + 1).fill(1);
  for (let tau = 1; tau <= lag; tau++) {
    running += d[tau];
    norm[tau] = running ? (d[tau] * tau) / running : 1;
    if (best < 0 && tau > rate / 2000 && norm[tau] < 0.15) {
      while (tau + 1 <= lag && norm[tau + 1] < norm[tau]) { tau++; running += d[tau]; norm[tau] = (d[tau] * tau) / running; }
      best = tau;
    }
  }
  if (best < 0) return null;
  const a = norm[best - 1] ?? norm[best], b = norm[best], c = norm[best + 1] ?? norm[best];
  const shift = a - 2 * b + c ? (0.5 * (a - c)) / (a - 2 * b + c) : 0;
  return { hz: rate / (best + Math.max(-0.5, Math.min(0.5, shift))), clarity: 1 - b };
}

// The 12 pitch classes' energy 15-75 ms after sample `at` (C = 0), summed to 1: for chords.
export function chroma(samples, rate, at) {
  const size = 4096, start = Math.round(at + 0.015 * rate);
  if (start < 0 || start + size > samples.length) return null;
  const re = new Float64Array(size), im = new Float64Array(size);
  for (let i = 0; i < size; i++) re[i] = samples[start + i] * (0.5 - 0.5 * Math.cos((2 * Math.PI * i) / size));
  fft(re, im);
  const out = new Float64Array(12);
  for (let k = Math.ceil((60 * size) / rate); k < Math.min(size / 2, (2000 * size) / rate); k++) {
    const midi = 69 + 12 * Math.log2((k * rate) / size / 440);
    out[((Math.round(midi) % 12) + 12) % 12] += re[k] * re[k] + im[k] * im[k];
  }
  const total = out.reduce((sum, v) => sum + v, 0);
  return total > 0 ? out.map((v) => v / total) : null;
}

const midiOf = (hz) => 69 + 12 * Math.log2(hz / 440);

// right / octave / wrong / unclear for a played note against the original one; `tuning`: how many semitones the
// player's instrument sits above the record (the take's median, under half a semitone).
export function compareNotes(part, take, ref, tuning = 0) {
  if (!take || !ref) return { verdict: "unclear" };
  if (PITCHED[part] === "chroma") {
    let dot = 0, a = 0, b = 0;
    for (let k = 0; k < 12; k++) { dot += take[k] * ref[k]; a += take[k] * take[k]; b += ref[k] * ref[k]; }
    const similar = dot / Math.sqrt(a * b);
    return { verdict: similar >= 0.75 ? "right" : similar <= 0.45 ? "wrong" : "unclear" };
  }
  if (take.clarity < 0.6 || ref.clarity < 0.6) return { verdict: "unclear" };
  // the difference rounded, not each note: a song tuned between semitones must not split one note in two
  const played = Math.round(midiOf(take.hz)), expected = Math.round(midiOf(ref.hz)), off = midiOf(take.hz) - midiOf(ref.hz) - tuning;
  if (Math.abs(off) < 0.6) return { verdict: "right", played, expected };
  if (Math.abs(off - Math.round(off)) > 0.3) return { verdict: "unclear" };  // between semitones: a bend, an attack, the detector
  const apart = Math.round(off);
  // an octave and a fifth (or a fourth) away: the detector caught the third harmonic of a weak fundamental
  if (Math.abs(apart) >= 12 && [5, 7].includes(((apart % 12) + 12) % 12)) return { verdict: "unclear" };
  return { verdict: apart === 0 ? "right" : apart % 12 === 0 ? "octave" : "wrong", played, expected };
}

// The grid point nearest `time` from beats split into `split` (2: eighths, 4: sixteenths, 3: triplets); null
// outside the beats.
export function gridPoint(time, beats, split = 4) {
  if (beats.length < 2 || time < beats[0] - 0.5 || time > beats[beats.length - 1] + 0.5) return null;
  let i = 1;
  while (i < beats.length - 1 && beats[i] < time) i++;
  const from = beats[i - 1], length = beats[i] - from;
  const step = length / split, k = Math.round((time - from) / step);
  return { time: from + k * step, beat: length };
}

// How finely the stem plays: the split (2, 3 or 4) whose grid its confident onsets sit closest to, a finer one only
// when it fits clearly better.
export function subdivision(times, beats) {
  let best = 2, bestError = Infinity;
  for (const split of [2, 3, 4]) {
    const errors = times.map((t) => gridPoint(t, beats, split)).map((g, i) => (g ? Math.abs(times[i] - g.time) / g.beat : null)).filter((e) => e !== null);
    if (!errors.length) return 4;
    const error = quantile(errors, 0.5);
    if (error < bestError * 0.7) { best = split; bestError = error; }
  }
  return best;
}

// The starts of sung notes: where a voiced pitch begins after 30 ms without one, or moves a semitone or more and stays
// there 30 ms. A voice has no clean attack; its timing is the pitch's.
export function voicedOnsets(samples, rate) {
  const hop = Math.round(rate * 0.01), frames = [];
  for (let at = 0; at + 0.1 * rate < samples.length; at += hop) {
    let energy = 0;
    for (let i = 0; i < hop; i++) energy += samples[at + i] ** 2;
    const found = Math.sqrt(energy / hop) > 0.003 ? pitch(samples, rate, at - 0.015 * rate, 80) : null;
    frames.push(found && found.clarity >= 0.6 ? midiOf(found.hz) : null);
  }
  const out = [];
  let silent = 3, held = null;
  for (let t = 0; t + 3 <= frames.length; t++) {
    const note = frames[t];
    if (note === null) { silent++; continue; }
    const steady = frames.slice(t, t + 3).every((m) => m !== null && Math.abs(m - note) < 0.5);
    if (steady && (silent >= 3 || (held !== null && Math.abs(note - held) >= 1))) { out.push({ time: (t * hop) / rate, strength: 2 }); held = note; }
    else if (steady && held === null) held = note;
    silent = 0;
  }
  return out;
}

const median = (values) => (values.length ? quantile(values, 0.5) : 0);
const PITCH_DELAY = 0.03;  // a plucked string is sharp in its first tens of milliseconds
const CONFIDENT = 3;  // a played onset this clear is judged on the grid when the stem shows none

// Each beat moved to the drums' nearest onset within 30 ms: the beat tracker's grid can sit a little off the drummer.
// drums: { samples, rate, start } like the stem, only `from`-`to` song seconds are looked at.
// shortcut: any drum onset, not only the kick and the snare (a hi-hat on the beat lands with them); split by band if
// a hi-hat between beats ever pulls one.
export function drumBeats(beats, drums, from, to) {
  const first = Math.max(0, Math.floor((from - 1 - drums.start) * drums.rate)), last = Math.ceil((to + 1 - drums.start) * drums.rate);
  const hits = onsets(drums.samples.subarray(first, Math.max(first, last)), drums.rate).map((o) => drums.start + first / drums.rate + o.time);
  return beats.map((b) => {
    let best = b, d = 0.03;
    for (const h of hits) if (Math.abs(h - b) <= d) { d = Math.abs(h - b); best = h; }
    return best;
  });
}

// The take against the stem. take: { samples, rate, from, step } (a run: song second of its first sample, song seconds
// per sample); stem: { samples, rate, start } (mono, song second of its first sample); beats: song seconds; drums:
// the drum stem (optional), which the beats are pulled to.
// Notes in song time: { at, offset (song s), ms (real ms at the played speed), beats (beat fractions), grade
// ("good" | "near" | "off"), basis ("note" | "grid"), pitch }. missed: { at }. summary: the take's numbers.
export function judge({ part, take, stem, beats = [], drums = null }) {
  if (drums && beats.length) beats = drumBeats(beats, drums, take.from, take.from + take.samples.length * take.step);
  const speed = take.step * take.rate, [good, near] = GRADES[part] || GRADES.other;
  const voice = part === "vocals", steps = beats.slice(1).map((b, i) => b - beats[i]);
  const gap = steps.length ? (0.8 * median(steps)) / 4 : 0;  // 0.8 of a sixteenth: faster notes are rare, a second bump is not
  const find = part === "bass" ? bassOnsets : onsets;
  const detect = voice ? voicedOnsets : (signal, rate, perSecond = 1) => find(signal, rate, gap / perSecond);
  const played = detect(take.samples, take.rate, speed).map((o) => ({ ...o, at: take.from + o.time * speed }));
  // the stem only where the take is: its thresholds then come from the same music as the take's
  const end = take.from + take.samples.length * take.step, first = Math.max(0, Math.floor((take.from - 1 - stem.start) * stem.rate));
  const around = stem.samples.subarray(first, Math.max(first, Math.ceil((end + 1 - stem.start) * stem.rate)));
  const original = detect(around, stem.rate).map((o) => ({ ...o, at: stem.start + first / stem.rate + o.time }))
    .filter((o) => o.at >= take.from - 0.05 && o.at <= end + 0.05);
  const confident = original.filter((o) => o.strength >= CONFIDENT);
  const beatAt = (time) => gridPoint(time, beats, 1)?.beat || 0.5;
  const reach = (time) => Math.min(0.12, 0.25 * beatAt(time));

  // Each played onset to its nearest original one, closest pairs first, one to one.
  const pairs = [];
  for (const [p, note] of played.entries()) {
    for (const [o, ref] of original.entries()) if (Math.abs(note.at - ref.at) <= reach(ref.at)) pairs.push([Math.abs(note.at - ref.at), p, o]);
  }
  pairs.sort((a, b) => a[0] - b[0]);
  const takenP = new Map(), takenO = new Set();
  for (const [, p, o] of pairs) if (!takenP.has(p) && !takenO.has(o)) { takenP.set(p, o); takenO.add(o); }

  const sampleOf = (time, signal, rate, start, perSample) => Math.round((time - start) / perSample);
  const noteOf = (signal, rate, at) => (PITCHED[part] === "chroma" ? chroma(signal, rate, at) : pitch(signal, rate, at, part === "bass" ? 30 : 70, PITCH_DELAY));
  const matched = [...takenP.entries()].map(([p, o]) => ({ p, ref: original[o] }));
  const offsets = matched.map(({ p, ref }) => ({ at: ref.at, offset: played[p].at - ref.at }));
  const feelAt = (time) => median(offsets.filter((o) => Math.abs(o.at - time) <= 8).map((o) => o.offset));
  const split = subdivision(confident.map((o) => o.at), beats);

  const notes = [];
  for (const [p, note] of played.entries()) {
    let reference = null, basis = "note", ref = null;
    if (takenP.has(p)) { ref = original[takenP.get(p)]; reference = ref.at; }
    else if (!voice && note.strength >= CONFIDENT) {  // a clear pluck the stem does not show: the grid, shifted by how this player plays here
      const point = gridPoint(note.at, beats, split);
      if (point) { reference = point.time + feelAt(note.at); basis = "grid"; }
    }
    if (reference === null) continue;
    const offset = note.at - reference, ms = (offset / speed) * 1000, size = Math.abs(offset / speed);
    const result = { at: note.at, offset, ms, beats: offset / beatAt(reference), grade: size <= good ? "good" : size <= near ? "near" : "off", basis };
    if (ref && PITCHED[part]) {
      result.pitch = [noteOf(take.samples, take.rate, sampleOf(note.at, take.samples, take.rate, take.from, take.step)),
        noteOf(stem.samples, stem.rate, sampleOf(ref.at, stem.samples, stem.rate, stem.start, 1 / stem.rate))];
    }
    notes.push(result);
  }
  // the player's tuning against the record, then each note's verdict
  const clear = notes.filter((n) => n.pitch && PITCHED[part] === "pitch" && n.pitch.every((x) => x && x.clarity >= 0.6))
    .map((n) => { const d = midiOf(n.pitch[0].hz) - midiOf(n.pitch[1].hz); return d - Math.round(d); });
  const tuning = clear.length >= 8 ? median(clear) : 0;
  for (const n of notes) if (n.pitch) n.pitch = compareNotes(part, n.pitch[0], n.pitch[1], tuning);

  // A missed note: an original one where the take is silent.
  const env = envelope(take.samples, take.rate), gate = gateOf(env);
  // silent from the note (the envelope holds a sound 30 ms after it stops) for 150 ms or up to the next note, 40 ms at least
  const quiet = (time, next) => {
    const until = Math.max(time + 0.04, Math.min(time + 0.15, next - 0.01));
    const from = Math.max(0, Math.floor(((time - take.from) / speed) * 1000)), to = Math.min(env.length, Math.ceil(((until - take.from) / speed) * 1000));
    if (to <= from) return false;
    for (let i = from; i < to; i++) if (env[i] > gate) return false;
    return true;
  };
  const missed = original.filter((ref, o) => !takenO.has(o) && quiet(ref.at, original[o + 1]?.at ?? Infinity)).map((ref) => ({ at: ref.at }));

  return { notes, missed, summary: summarize(notes, missed, speed) };
}

// The take's numbers: on time (share of played notes), right notes (share of those with a clear pitch), all played
// (share of the original notes played), the median shift (ahead < 0 < behind) and its spread in real ms. steady: the
// whole take ahead or behind by much the same (at least STEADY ms and half the spread, over 20 notes or more): the
// page then asks to measure the latency again; it never changes the latency itself.
export const STEADY = 20;
export function summarize(notes, missed, speed) {
  const timed = notes.length, onTime = notes.filter((n) => n.grade === "good").length;
  // the right note in another octave counts as right: a bass's octave is not certain through a microphone
  const judged = notes.filter((n) => n.pitch && n.pitch.verdict !== "unclear"), right = judged.filter((n) => n.pitch.verdict !== "wrong").length;
  const followed = notes.filter((n) => n.basis === "note").length;
  const ms = notes.filter((n) => n.basis === "note").map((n) => n.ms);
  const mean = ms.length ? ms.reduce((s, v) => s + v, 0) / ms.length : 0;
  const spread = ms.length > 1 ? Math.sqrt(ms.reduce((s, v) => s + (v - mean) ** 2, 0) / (ms.length - 1)) : 0;
  const shift = median(ms);
  return {
    played: timed,
    onTime: timed ? onTime / timed : null,
    rightNotes: judged.length ? right / judged.length : null,
    allPlayed: followed + missed.length ? followed / (followed + missed.length) : null,
    shiftMs: shift,
    spreadMs: spread,
    steady: ms.length >= 20 && Math.abs(shift) >= STEADY && Math.abs(shift) >= 0.5 * spread,
    speed,
  };
}

// A whole take: each of its runs (a run: { samples, rate, from, step }, one per seek) judged against the stem, the
// notes and the missed ones of all, and one summary. Runs under 2 s are left out (too short to know a tempo by).
export function judgeTake({ part, runs, stem, beats = [], drums = null }) {
  const notes = [], missed = [];
  let speed = 1, longest = 0;
  for (const take of runs) {
    const seconds = take.samples.length * take.step;
    if (seconds < 2) continue;
    const result = judge({ part, take, stem, beats, drums });
    notes.push(...result.notes);
    missed.push(...result.missed);
    if (seconds > longest) { longest = seconds; speed = take.step * take.rate; }
  }
  notes.sort((a, b) => a.at - b.at);
  missed.sort((a, b) => a.at - b.at);
  return { notes, missed, summary: summarize(notes, missed, speed) };
}
