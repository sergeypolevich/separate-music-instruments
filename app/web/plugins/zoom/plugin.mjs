// Wheel zoom: the wheel (or a trackpad pinch, or two fingers on a phone) zooms the waveforms around the pointer;
// Shift + wheel, a sideways swipe, two fingers moving sideways, one finger moving sideways before the hold that
// makes a loop (zoomed in only) or a drag with the right button move the view. While playing, once the playhead
// reaches the view's right edge the view moves with it, the playhead LEAD of the view from the left (ctx.followLead
// when a plugin sets one; at the song's ends the view stays and the playhead runs on); a zoom keeps that, a move by
// hand pauses it until the playhead is in the view again (version 31; before, until ▶), then the right edge takes it
// on. A jump (Home, a seek) out of the view takes the view along.

export const MIN_SECONDS = 3;  // the shortest view
export const LEAD = 0.1;  // while followed, the playhead's place in the view
export const TOUCH_HOLD_MS = 300;  // one finger resting this long starts a loop (app.js uses the same numbers)
export const TOUCH_SLOP = 8;  // px a finger may wander and still be resting

// One finger dx, dy px from where it went down, ms later: "wait" (still resting), "hold" (the loop's turn),
// "pan" (sideways first: the view moves) or "scroll" (up or down first: the page's).
export function touchIntent(dx, dy, ms) {
  if (Math.hypot(dx, dy) < TOUCH_SLOP) return ms >= TOUCH_HOLD_MS ? "hold" : "wait";
  if (ms >= TOUCH_HOLD_MS) return "hold";
  return Math.abs(dx) >= Math.abs(dy) ? "pan" : "scroll";
}

const clampView = (start, length, bounds) => {
  const from = Math.min(Math.max(bounds.start, start), bounds.end - length);
  return { start: from, end: from + length };
};

// The view `factor` times longer (below 1: shorter), the time under the pointer kept where it is.
export function zoomAround(view, bounds, anchor, factor) {
  const whole = bounds.end - bounds.start;
  const length = Math.min(whole, Math.max(Math.min(MIN_SECONDS, whole), (view.end - view.start) * factor));
  const share = (anchor - view.start) / (view.end - view.start);
  return clampView(anchor - share * length, length, bounds);
}

export const panBy = (view, bounds, seconds) => clampView(view.start + seconds, view.end - view.start, bounds);

// While playing: the view that keeps the playhead LEAD from its left edge, once `held` (the playhead has reached
// the right edge or left the view); null while the playhead moves inside the view on its own.
export function followPlayhead(view, bounds, position, held, lead = LEAD) {
  const length = view.end - view.start;
  if (!held && position >= view.start && position < view.end) return null;
  return clampView(position - lead * length, length, bounds);
}

export function project(ctx) {
  const timeline = ctx.timeline;
  let detailed = false;
  let following = true;
  let held = false;  // the view moves with the playhead
  let last = 0;
  let wasPlaying = false;
  const whole = () => {
    const view = ctx.view, bounds = ctx.bounds;
    return view.end - view.start >= bounds.end - bounds.start - 1e-6;
  };
  const show = (view) => {
    const bounds = ctx.bounds;
    ctx.setView(view.end - view.start >= bounds.end - bounds.start - 1e-6 ? null : view);
    if (!detailed && !whole()) {
      detailed = true;
      ctx.detailedWaveforms();  // 8192 peaks per stem, asked for on the first zoom only
    }
  };
  const timeAt = (clientX) => {
    const rect = timeline.getBoundingClientRect(), view = ctx.view;
    return view.start + ((clientX - rect.left) / rect.width) * (view.end - view.start);
  };

  ctx.on(timeline, "wheel", (event) => {
    if (!(ctx.duration > 0)) return;
    event.preventDefault();  // the page does not scroll over the waveforms
    const view = ctx.view;
    const lines = event.deltaMode === 1 ? 16 : 1;
    const sideways = event.shiftKey || Math.abs(event.deltaX) > Math.abs(event.deltaY);
    if (sideways) {
      following = held = false;
      const delta = (Math.abs(event.deltaX) > Math.abs(event.deltaY) ? event.deltaX : event.deltaY) * lines;
      show(panBy(view, ctx.bounds, (delta / timeline.clientWidth) * (view.end - view.start)));
      return;
    }
    // A pinch on a trackpad comes as the wheel with Ctrl and small steps.
    const factor = Math.exp(event.deltaY * lines * (event.ctrlKey ? 0.01 : 0.0015));
    show(zoomAround(view, ctx.bounds, timeAt(event.clientX), factor));
  }, { passive: false });

  // Two fingers on a touch screen: pinch to zoom, move sideways to pan.
  let pinch = null;
  const fingers = (event) => [...event.touches].slice(0, 2).map((touch) => touch.clientX);
  ctx.on(timeline, "touchstart", (event) => {
    if (event.touches.length !== 2 || !(ctx.duration > 0)) return;
    const [a, b] = fingers(event);
    pinch = { distance: Math.max(20, Math.abs(a - b)), centre: (a + b) / 2, view: ctx.view };
  }, { passive: true });
  ctx.on(timeline, "touchmove", (event) => {
    if (!pinch || event.touches.length !== 2) return;
    event.preventDefault();
    const [a, b] = fingers(event);
    const { view, distance, centre } = pinch;
    if (Math.abs((a + b) / 2 - centre) > 30) following = held = false;  // the fingers moved the view sideways, not just zoomed
    const rect = timeline.getBoundingClientRect();
    const anchor = view.start + ((centre - rect.left) / rect.width) * (view.end - view.start);
    const zoomed = zoomAround(view, ctx.bounds, anchor, distance / Math.max(20, Math.abs(a - b)));
    show(panBy(zoomed, ctx.bounds, -(((a + b) / 2 - centre) / rect.width) * (zoomed.end - zoomed.start)));
  }, { passive: false });
  ctx.on(timeline, "touchend", () => { pinch = null; });

  // One finger, zoomed in: moved sideways before the hold, it moves the view (a tap seeks, a hold makes a loop: app.js).
  let swipe = null;
  ctx.on(timeline, "pointerdown", (event) => {
    swipe = event.pointerType === "touch" && event.isPrimary && !whole()
      ? { x: event.clientX, y: event.clientY, at: event.timeStamp, view: ctx.view, pointerId: event.pointerId, panning: false } : null;
  });
  ctx.on(timeline, "pointermove", (event) => {
    if (!swipe || event.pointerId !== swipe.pointerId || pinch) return;
    const dx = event.clientX - swipe.x;
    if (!swipe.panning) {
      const intent = touchIntent(dx, event.clientY - swipe.y, event.timeStamp - swipe.at);
      if (intent === "wait") return;
      if (intent !== "pan") { swipe = null; return; }
      swipe.panning = true;
    }
    following = held = false;
    const { view } = swipe;
    show(panBy(view, ctx.bounds, -(dx / timeline.clientWidth) * (view.end - view.start)));
  });
  for (const type of ["pointerup", "pointercancel"]) ctx.on(timeline, type, () => { swipe = null; });

  // The right button held: the view moves with the pointer (the left one seeks and makes loops).
  let grab = null, grabbed = false;
  ctx.on(timeline, "pointerdown", (event) => {
    if (event.button !== 2 || whole()) return;
    timeline.setPointerCapture(event.pointerId);
    grab = { x: event.clientX, view: ctx.view, pointerId: event.pointerId };
    grabbed = false;
  });
  ctx.on(timeline, "pointermove", (event) => {
    if (!grab || event.pointerId !== grab.pointerId || (!grabbed && Math.abs(event.clientX - grab.x) < 3)) return;
    grabbed = true;
    following = held = false;
    const { view } = grab;
    show(panBy(view, ctx.bounds, -((event.clientX - grab.x) / timeline.clientWidth) * (view.end - view.start)));
  });
  const release = () => { grab = null; };
  ctx.on(timeline, "pointerup", release);
  ctx.on(timeline, "pointercancel", release);
  ctx.on(timeline, "contextmenu", (event) => { if (grabbed) event.preventDefault(); });  // no menu after a drag, dev_mode too

  ctx.onTime((position, playing) => {
    if (playing && !wasPlaying) following = true;  // ▶ follows again
    // Paused, the time comes only with a seek (⏮ at 0 too, after the view was moved by hand).
    const jumped = Math.abs(position - last) > 1, moved = jumped || !playing;
    if (!playing || jumped) held = false;  // a seek: the playhead is free in the view again
    wasPlaying = playing;
    last = position;
    if (whole()) return;
    const lead = ctx.followLead ?? LEAD;
    if (moved && (position < ctx.view.start || position >= ctx.view.end)) {  // Home or a seek out of sight
      ctx.setView(followPlayhead(ctx.view, ctx.bounds, position, true, lead));
      return;
    }
    // Moved by hand: followed again once the playhead is in the view and the hand has let go.
    if (playing && !following && !grab && !pinch && position >= ctx.view.start && position < ctx.view.end) following = true;
    if (!playing || !following) return;
    const next = followPlayhead(ctx.view, ctx.bounds, position, held, lead);
    if (!next) return;
    held = true;
    if (Math.abs(next.start - ctx.view.start) > 1e-4) ctx.setView(next);
  });
}
