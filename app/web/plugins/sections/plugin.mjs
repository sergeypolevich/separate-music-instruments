// Song sections (version 31): "Find sections" runs a background analysis of all the stems (the All-In-One model, about
// a minute and a half); the parts then show as coloured blocks in a row over the tracks, repeated verses numbered.
// A click on a block jumps to its start, a double click renames it (kept per project); boundaries sit on the nearest
// bar when the beats are known.

const key = (start) => start.toFixed(2);

// A boundary on the nearest bar start, unless none is within half a bar (a free intro, a fade-out: it stays). With
// `change` (the stems' change into each bar, see changes) it moves to the bar before or after when the stems change
// there half as much again (version 33: the model put Kreuzberg's parts a bar after the bass and drums came in).
export function snap(time, bars, change = null) {
  if (bars.length < 2) return time;
  let k = 0;
  bars.forEach((bar, index) => { if (Math.abs(bar - time) < Math.abs(bars[k] - time)) k = index; });
  const gaps = bars.slice(1).map((bar, index) => bar - bars[index]).sort((a, b) => a - b);
  if (Math.abs(bars[k] - time) > gaps[gaps.length >> 1] / 2 + 0.05) return time;
  let best = k;
  if (change) for (const j of [k - 1, k + 1]) if (change[j] >= 1.5 * change[k] && change[j] > change[best]) best = j;
  return bars[best];
}

// How much the stems change into each bar for good: per stem the smaller level difference (dB) of this bar and the
// next against the bar before, when both go the same way (a single loud bar is no new part), summed over the stems.
// levels: each stem's peaks spread evenly over the song's `duration`.
export function changes(levels, duration, bars) {
  const db = (peaks, from, to) => {
    const a = Math.floor((from / duration) * peaks.length), z = Math.max(a + 1, Math.ceil((to / duration) * peaks.length));
    let sum = 0;
    for (let i = a; i < Math.min(z, peaks.length); i++) sum += peaks[i];
    return 20 * Math.log10(sum / (z - a) + 1e-4);
  };
  const end = (i) => (i + 1 < bars.length ? bars[i + 1] : duration);
  return bars.map((bar, i) => (i === 0 || i + 1 >= bars.length ? 0 : levels.reduce((sum, peaks) => {
    const before = db(peaks, bars[i - 1], bar), a = db(peaks, bar, end(i)) - before, b = db(peaks, end(i), end(i + 1)) - before;
    return sum + (a * b > 0 ? Math.min(Math.abs(a), Math.abs(b)) : 0);
  }, 0)));
}

// The parts as shown: on the bars, named (the user's name, else the label, verses numbered), parts squeezed out by
// snapping dropped. name(label, verse number) gives the label's text in the page's language.
export function arrange(found, bars, names = {}, name = (label, n) => (n ? `${label} ${n}` : label), change = null) {
  const verses = { count: 0 };
  const parts = found.map((part, index) => ({ ...part, key: key(part.start), from: index ? snap(part.start, bars, change) : part.start }));
  return parts
    .map((part, index) => ({ ...part, to: index + 1 < parts.length ? parts[index + 1].from : part.end }))
    .filter((part) => part.to > part.from)
    .map((part) => {
      const label = name(part.label, part.label === "verse" ? ++verses.count : 0);
      return { start: part.from, end: part.to, label: part.label, key: part.key, text: names[part.key] || label };
    });
}

const stylesheet = () => {
  if (!document.querySelector('link[href="plugins/sections/plugin.css"]')) {
    document.head.append(Object.assign(document.createElement("link"), { rel: "stylesheet", href: "plugins/sections/plugin.css" }));
  }
};

const ICON = '<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.75" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true" focusable="false"><rect x="2" y="8" width="6" height="8" rx="1"/><rect x="9" y="8" width="8" height="8" rx="1"/><rect x="18" y="8" width="4" height="8" rx="1"/></svg>';

export function project(ctx) {
  stylesheet();
  const layer = ctx.addLane(document.createElement("div"));
  layer.className = "section-layer";
  layer.hidden = true;  // no row until the sections are found
  const track = layer.appendChild(document.createElement("div"));
  track.className = "section-track";
  const button = ctx.addFooter(document.createElement("button"));
  button.type = "button";
  button.className = "footer-toggle sections-toggle";
  button.dataset.action = "sections";
  button.innerHTML = `${ICON}<span></span>`;
  const label = button.querySelector("span");
  let found = null;  // the analysis' parts, song time
  let bars = [];
  let change = null;  // the stems' change into each bar, once their levels are loaded
  let names = {};
  let shown = true;
  let editing = null;
  let drawn = "";

  const title = () => {
    label.textContent = found ? (shown ? ctx.t("Sections") : ctx.t("Sections hidden")) : ctx.t("Find sections");
    button.setAttribute("aria-pressed", String(Boolean(found) && shown));
  };
  const name = (part, n) => ({
    intro: ctx.t("Intro"), verse: ctx.t("Verse {n}", { n }), chorus: ctx.t("Chorus"), bridge: ctx.t("Bridge"),
    inst: ctx.t("Instrumental"), solo: ctx.t("Solo"), break: ctx.t("Break"), outro: ctx.t("Outro"),
  })[part] || part;
  // Drawn once per zoom over the whole song and moved as the view moves, as the chords are.
  const draw = () => {
    if (!ctx.current || editing) return;
    layer.hidden = !found || !shown;
    const view = ctx.view, whole = ctx.duration;
    const span = view.end - view.start;
    if (layer.hidden || !(whole > 0 && span > 0)) {
      drawn = "";
      return;
    }
    if (drawn !== span.toFixed(6)) {
      drawn = span.toFixed(6);
      track.style.width = `${(whole / span) * 100}%`;
      track.replaceChildren(...arrange(found, bars, names, name, change).map((part) => {
        const block = document.createElement("span");  // not a <button>: its text is edited in place
        block.setAttribute("role", "button");
        block.tabIndex = 0;
        block.className = "section-block";
        block.dataset.label = part.label;
        block.dataset.key = part.key;
        block.dataset.start = String(part.start);
        block.style.left = `${(part.start / whole) * 100}%`;
        block.style.width = `${((part.end - part.start) / whole) * 100}%`;
        block.textContent = part.text;
        block.title = `${part.text} · ${ctx.t("Click to go there, double-click to rename")}`;
        return block;
      }));
    }
    track.style.transform = `translateX(${(-view.start / whole) * 100}%)`;
  };
  const redraw = () => {
    drawn = "";
    draw();
  };

  ctx.on(layer, "click", (event) => {
    const block = event.target.closest(".section-block");
    if (block && !editing) ctx.seek(Number(block.dataset.start));
  });
  ctx.on(layer, "keydown", (event) => {
    const block = event.target.closest(".section-block");
    if (!block || editing || (event.key !== "Enter" && event.key !== " ")) return;
    event.preventDefault();
    event.stopPropagation();  // not the player's play/pause
    ctx.seek(Number(block.dataset.start));
  });
  ctx.on(layer, "dblclick", (event) => {
    const block = event.target.closest(".section-block");
    if (!block || editing) return;
    editing = block;
    const before = block.textContent;
    block.contentEditable = "plaintext-only";
    block.spellcheck = false;
    block.focus();
    document.getSelection().selectAllChildren(block);
    const finish = (keep) => {
      block.removeEventListener("keydown", keys);
      block.removeEventListener("blur", blur);
      block.contentEditable = "false";
      editing = null;
      const text = block.textContent.replace(/\s+/g, " ").trim().slice(0, 40);
      if (keep && text !== before) {
        if (text) names[block.dataset.key] = text;
        else delete names[block.dataset.key];  // an empty name brings the found one back
        ctx.saveData({ names });
      }
      redraw();
    };
    const keys = (key) => {
      key.stopPropagation();  // the player's hotkeys wait
      if (key.key === "Enter") { key.preventDefault(); finish(true); }
      if (key.key === "Escape") { key.preventDefault(); finish(false); }
    };
    const blur = () => finish(true);
    block.addEventListener("keydown", keys);
    block.addEventListener("blur", blur);
  });

  ctx.on(button, "click", async () => {
    if (found) {
      shown = !shown;
      title();
      redraw();
      return;
    }
    button.disabled = true;
    button.dataset.analyzing = "true";
    try {
      const result = await ctx.analyze("sections", (progress) => {
        button.style.setProperty("--job-progress", `${Math.round(progress * 100)}%`);
        label.textContent = ctx.t("Finding sections · {percent}%", { percent: Math.round(progress * 100) });
      });
      if (result) found = result.sections;
    } catch (error) {
      label.textContent = error.message;  // the analysis failed: said on the button, the plugin stays on
      return;
    } finally {
      button.disabled = false;
      delete button.dataset.analyzing;
      button.style.removeProperty("--job-progress");
    }
    title();
    redraw();
  });
  ctx.onView(draw);
  title();
  ctx.beats().then(async (result) => {
    bars = result?.downbeats || [];
    redraw();
    if (bars.length < 2) return;
    // every stem's levels (a set has at most six); a stem that fails to load is left out
    const levels = (await Promise.allSettled([0, 1, 2, 3, 4, 5].map((index) => ctx.levels(index))))
      .filter((r) => r.status === "fulfilled" && r.value?.length).map((r) => r.value);
    if (levels.length && ctx.duration > 0) { change = changes(levels, ctx.duration, bars); redraw(); }
  }).catch(() => {});  // no beats: the boundaries stay where the model put them

  return Promise.all([ctx.loadData(), ctx.analysisState("sections")]).then(([saved, state]) => {
    names = saved.names && typeof saved.names === "object" ? saved.names : {};
    if (state.status === "done" && state.result) found = state.result.sections;
    title();
    redraw();
  });
}
