// Version 28: an export's 16-bit WAV is written here, off the page's main thread (a 20-minute song froze the page
// for over 4 s). Gets the rendered channels (handed over, not copied) and the rate; answers the WAV's bytes.
import { exportGain, wavFile } from "./playback.mjs";

self.onmessage = ({ data: { channels, rate } }) => {
  const bytes = wavFile(channels, rate, exportGain(channels));
  self.postMessage(bytes, [bytes]);
};
