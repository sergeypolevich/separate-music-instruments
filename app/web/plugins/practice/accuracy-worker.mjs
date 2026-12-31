// Version 33: a take judged off the page (accuracy.mjs), so playing and drawing never stop while it runs.
import { judgeTake } from "./accuracy.mjs";

self.onmessage = ({ data }) => self.postMessage(judgeTake(data));
