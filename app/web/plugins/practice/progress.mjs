// Practice progress (version 33): the time played and recorded per day or week, the days in a row, and the judged
// takes' numbers over time. The numbers come from /api/v1/practice and stay on the device.
const SVG = "http://www.w3.org/2000/svg";

export const localDay = (d = new Date()) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
const dateOf = (day) => { const [y, m, d] = day.split("-").map(Number); return new Date(y, m - 1, d); };
const monday = (d) => { const out = new Date(d.getFullYear(), d.getMonth(), d.getDate()); out.setDate(out.getDate() - ((out.getDay() + 6) % 7)); return out; };

// Seconds per day over the last 30 days, or per week (from Monday) over the last 12: [{day, playing, recording}], oldest first.
export function practiceBuckets(days, weeks, today = new Date()) {
  const last = weeks ? monday(today) : new Date(today.getFullYear(), today.getMonth(), today.getDate());
  const count = weeks ? 12 : 30, out = [];
  for (let k = count - 1; k >= 0; k--) {
    const d = new Date(last);
    d.setDate(d.getDate() - k * (weeks ? 7 : 1));
    out.push({ day: localDay(d), playing: 0, recording: 0 });
  }
  const at = new Map(out.map((bucket) => [bucket.day, bucket]));
  for (const entry of days) {
    const bucket = at.get(weeks ? localDay(monday(dateOf(entry.day))) : entry.day);
    if (!bucket) continue;
    bucket.playing += entry.playing;
    bucket.recording += entry.recording;
  }
  return out;
}

// Days in a row with practice up to today, or up to yesterday while today has none yet.
export function streak(days, today = new Date()) {
  const practised = new Set(days.filter((entry) => entry.playing + entry.recording > 0).map((entry) => entry.day));
  const d = new Date(today.getFullYear(), today.getMonth(), today.getDate());
  if (!practised.has(localDay(d))) d.setDate(d.getDate() - 1);
  let count = 0;
  for (; practised.has(localDay(d)); d.setDate(d.getDate() - 1)) count++;
  return count;
}

const node = (name, attributes = {}, parent = null) => {
  const element = document.createElementNS(SVG, name);
  for (const [key, value] of Object.entries(attributes)) element.setAttribute(key, value);
  if (parent) parent.append(element);
  return element;
};
const titled = (element, text) => { node("title", {}, element).textContent = text; return element; };
const minutes = (seconds) => Math.round(seconds / 60);

export async function openProgress(ctx, add) {
  const history = await ctx.practice.history();
  if (!ctx.current) return;
  const lang = document.documentElement.lang || undefined;
  const shortDate = (day) => dateOf(day).toLocaleDateString(lang, { day: "numeric", month: "short" });
  const dialog = add(document.body, document.createElement("dialog"));
  dialog.className = "practice-dialog practice-progress";
  const body = dialog.appendChild(document.createElement("div"));
  body.className = "practice-card";
  const heading = body.appendChild(document.createElement("div"));
  heading.className = "practice-heading";
  heading.append(Object.assign(document.createElement("h2"), { textContent: ctx.t("Progress") }));
  const close = heading.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "icon-button", textContent: "✕" }));
  close.setAttribute("aria-label", ctx.t("Close"));
  close.title = ctx.t("Close");
  close.addEventListener("click", () => dialog.close());
  const h3 = (text) => body.append(Object.assign(document.createElement("h3"), { textContent: text }));
  const legend = (items) => {
    const box = body.appendChild(document.createElement("div"));
    box.className = "practice-legend";
    for (const [slot, text] of items) {
      const item = box.appendChild(document.createElement("span"));
      item.append(Object.assign(document.createElement("i"), { className: `practice-swatch practice-s${slot}` }), text);
    }
  };

  // Time: stacked bars, playing under recording, the minutes in each bar's tooltip.
  h3(ctx.t("Practice time"));
  const toggle = body.appendChild(document.createElement("div"));
  toggle.className = "practice-toggle";
  const times = body.appendChild(document.createElement("div"));
  let weeks = false;
  const drawTime = () => {
    const buckets = practiceBuckets(history.days, weeks), w = 600, h = 150, top = 24, base = 128;
    const total = minutes(buckets.reduce((sum, b) => sum + b.playing + b.recording, 0));
    const most = Math.max(60, ...buckets.map((b) => b.playing + b.recording)), slot = w / buckets.length;
    const svg = node("svg", { viewBox: `0 0 ${w} ${h}`, class: "practice-chart", role: "img",
      "aria-label": (weeks ? ctx.t("Practice time per week: {total} min in all", { total }) : ctx.t("Practice time per day: {total} min in all", { total })) });
    node("line", { x1: 0, x2: w, y1: base, y2: base, class: "practice-axis" }, svg);
    node("text", { x: 0, y: 18, class: "practice-tick" }, svg).textContent = ctx.t("{count} min", { count: minutes(most) });
    buckets.forEach((b, k) => {
      const x = k * slot + 1, width = Math.max(2, slot - 2), scale = (s) => (s / most) * (base - top - 6);
      const g = titled(node("g", {}, svg), `${weeks ? ctx.t("Week of {date}", { date: shortDate(b.day) }) : shortDate(b.day)}: ${ctx.t("{playing} min playing, {recording} min recording", { playing: minutes(b.playing), recording: minutes(b.recording) })}`);
      node("rect", { x, y: 0, width, height: base, class: "practice-hit" }, g);  // the whole column answers the pointer
      const play = scale(b.playing), rec = scale(b.recording);
      if (play) node("rect", { x, y: base - play, width, height: play, rx: 2, class: "practice-s1" }, g);
      if (rec) node("rect", { x, y: base - play - rec - (play ? 2 : 0), width, height: rec, rx: 2, class: "practice-s2" }, g);
      if (k === 0 || k === buckets.length - 1 || k === Math.floor(buckets.length / 2)) {
        node("text", { x: x + width / 2, y: h - 4, "text-anchor": k === 0 ? "start" : k === buckets.length - 1 ? "end" : "middle", class: "practice-tick" }, svg).textContent = shortDate(b.day);
      }
    });
    times.replaceChildren(svg);
  };
  for (const [value, label] of [[false, ctx.t("Days")], [true, ctx.t("Weeks")]]) {
    const button = toggle.appendChild(Object.assign(document.createElement("button"), { type: "button", className: "practice-record", textContent: label }));
    button.setAttribute("aria-pressed", String(value === weeks));
    button.addEventListener("click", () => {
      weeks = value;
      toggle.querySelectorAll("button").forEach((other) => other.setAttribute("aria-pressed", String(other === button)));
      drawTime();
    });
  }
  drawTime();
  legend([[1, ctx.t("Playing")], [2, ctx.t("Recording")]]);

  // Days: 12 weeks of squares, Monday on top, darker for more minutes.
  const days = streak(history.days);
  h3(days ? ctx.tn(days, "{count} day in a row", "{count} days in a row") : ctx.t("No practice today yet"));
  const perDay = new Map();
  for (const entry of history.days) perDay.set(entry.day, (perDay.get(entry.day) || 0) + entry.playing + entry.recording);
  const first = monday(new Date());
  first.setDate(first.getDate() - 77);
  const cell = 14, calendar = node("svg", { viewBox: `0 0 ${12 * cell} ${7 * cell}`, class: "practice-calendar", role: "img",
    "aria-label": ctx.t("Practice days over 12 weeks: {count}", { count: [...perDay.keys()].filter((day) => dateOf(day) >= first).length }) });
  const today = localDay();
  for (let k = 0; k < 84; k++) {
    const d = new Date(first);
    d.setDate(d.getDate() + k);
    const day = localDay(d), seconds = perDay.get(day) || 0;
    if (day > today) break;
    const level = seconds <= 0 ? 0 : seconds < 600 ? 1 : seconds < 1800 ? 2 : seconds < 3600 ? 3 : 4;
    titled(node("rect", { x: Math.floor(k / 7) * cell + 1, y: (k % 7) * cell + 1, width: cell - 2, height: cell - 2, rx: 2, class: `practice-day practice-l${level}` }, calendar),
      `${shortDate(day)}: ${ctx.t("{count} min", { count: minutes(seconds) })}`);
  }
  body.append(calendar);

  // Accuracy: a line per number over the judged takes, oldest first, for one song or all.
  h3(ctx.t("How your takes went"));
  const songs = [...new Map(history.takes.map((t) => [t.project_id, t.title])).entries()];
  const select = body.appendChild(document.createElement("select"));
  select.setAttribute("aria-label", ctx.t("Song"));
  select.append(Object.assign(document.createElement("option"), { value: "", textContent: ctx.t("All songs") }));
  for (const [id, title] of songs) select.append(Object.assign(document.createElement("option"), { value: id, textContent: title }));
  if (songs.some(([id]) => id === ctx.projectId)) select.value = ctx.projectId;
  const accuracy = body.appendChild(document.createElement("div"));
  const series = [["on_time", 1, ctx.t("On time")], ["right_notes", 2, ctx.t("Right notes")], ["all_played", 3, ctx.t("All played")]];
  const drawAccuracy = () => {
    const takes = history.takes.filter((t) => !select.value || t.project_id === select.value);
    if (takes.length < 2) {
      accuracy.replaceChildren(Object.assign(document.createElement("p"), { className: "practice-hint", textContent: ctx.t("Two judged takes make a line") }));
      return;
    }
    const w = 600, h = 150, top = 18, base = 130, x = (k) => 4 + (k / (takes.length - 1)) * (w - 8), y = (v) => base - v * (base - top);
    const svg = node("svg", { viewBox: `0 0 ${w} ${h}`, class: "practice-chart", role: "img", "aria-label": ctx.t("Your takes' numbers over time: {count} takes", { count: takes.length }) });
    for (const v of [0, 0.5, 1]) {
      node("line", { x1: 0, x2: w, y1: y(v), y2: y(v), class: v ? "practice-grid" : "practice-axis" }, svg);
      node("text", { x: w, y: y(v) - 3, "text-anchor": "end", class: "practice-tick" }, svg).textContent = `${v * 100}%`;
    }
    for (const [key, slot] of series) {
      const points = takes.map((t, k) => (t[key] === null ? null : `${x(k).toFixed(1)},${y(t[key]).toFixed(1)}`)).filter(Boolean);
      if (points.length > 1) node("polyline", { points: points.join(" "), class: `practice-line practice-s${slot}` }, svg);
    }
    node("text", { x: 0, y: h - 4, class: "practice-tick" }, svg).textContent = shortDate(takes[0].day);
    node("text", { x: w, y: h - 4, "text-anchor": "end", class: "practice-tick" }, svg).textContent = shortDate(takes[takes.length - 1].day);
    const slot = (w - 8) / Math.max(1, takes.length - 1);
    takes.forEach((t, k) => {  // a column per take: its numbers in the tooltip
      const numbers = series.filter(([key]) => t[key] !== null).map(([key, , name]) => `${name} ${Math.round(t[key] * 100)}%`).join(" · ");
      titled(node("rect", { x: x(k) - slot / 2, y: 0, width: slot, height: base, class: "practice-hit" }, svg), `${shortDate(t.day)} · ${t.title}: ${numbers}`);
    });
    accuracy.replaceChildren(svg);
  };
  select.addEventListener("change", drawAccuracy);
  drawAccuracy();
  legend(series.map(([, slot, name]) => [slot, name]));

  dialog.addEventListener("close", () => dialog.remove());
  dialog.showModal();
}
