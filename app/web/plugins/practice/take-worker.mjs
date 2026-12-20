// The take as heard, computed off the page's thread: a whole song is about a second of work, which froze the page.
import { processTake } from "./plugin.mjs";

self.onmessage = ({ data }) => {
  const out = processTake(data.song, data.rate, data.gain, data.compress);
  self.postMessage(out, [out.buffer]);
};
