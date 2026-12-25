// Pure dock logic: no Clutter, no GLib, no imports, so `node --test` can load it as it is (tests/island/dock*.test.js).

/** What a cell is wider and higher than its icon: 4px on every side, so two icons stand 8px apart and the dot fits under them. */
export const CELL_ROOM = 8;

export type DockState =
  | "hidden"
  | "revealing"
  | "visible"
  | "magnifying"
  | "launching"
  | "dismissing";

export type DockEvent =
  | "reveal" // pointer at the edge, a window freed the dock, a drag began
  | "dismiss" // the hide delay ran out with the pointer gone
  | "settled" // the reveal/dismiss spring came to rest
  | "magnify" // the pointer is over the icons
  | "relax" // the pointer left the icons and they settled
  | "launch" // an icon was clicked and its app is starting
  | "launched"; // the app's window is up (or the bounce timed out)

export interface DockContext {
  magnifying?: boolean;
}

/**
 * state -> event -> next state. Events a state does not list keep it, so a stray event during a slide cannot wedge
 * the dock. `reveal` from `dismissing` is the cancelable dismissal: the spring is retargeted with its velocity.
 */
export const DOCK_TABLE: Record<
  DockState,
  Partial<Record<DockEvent, DockState | ((ctx: DockContext) => DockState)>>
> = {
  hidden: { reveal: "revealing" },
  revealing: { settled: "visible", dismiss: "dismissing", magnify: "magnifying" },
  visible: { magnify: "magnifying", launch: "launching", dismiss: "dismissing" },
  magnifying: { relax: "visible", launch: "launching", dismiss: "dismissing" },
  launching: {
    launched: (ctx) => (ctx.magnifying ? "magnifying" : "visible"),
    magnify: "launching",
    dismiss: "dismissing",
  },
  dismissing: { settled: "hidden", reveal: "revealing" },
};

export function nextDockState(
  state: DockState,
  event: DockEvent,
  ctx: DockContext = {},
): DockState {
  const next = DOCK_TABLE[state][event];
  if (!next) return state;
  return typeof next === "function" ? next(ctx) : next;
}

/** True while the dock is on screen or on its way there or back (what scanout holding cares about). */
export const isDockActive = (state: DockState): boolean => state !== "hidden";

export interface Rect {
  x: number;
  y: number;
  width: number;
  height: number;
}

/** Distance in px from the pointer to the monitor edge the dock lives on (0 bottom, 1 left, 2 right, 3 top). */
export function edgeDistance(monitor: Rect, edge: number, px: number, py: number): number {
  switch (edge) {
    case 1:
      return px - monitor.x;
    case 2:
      return monitor.x + monitor.width - px;
    case 3:
      return py - monitor.y;
    default:
      return monitor.y + monitor.height - py;
  }
}

/**
 * The left top corner of something `w` × `h` shown beside `icon`: `gap` px off it on the side away from the dock's edge (numbered as above),
 * centred on it, and moved back onto the screen where it would run off.
 */
export function besideIcon(
  icon: Rect,
  w: number,
  h: number,
  gap: number,
  edge: number,
  screen: Rect,
): [number, number] {
  const upright = edge === 1 || edge === 2;
  const x = !upright
    ? icon.x + (icon.width - w) / 2
    : edge === 1
      ? icon.x + icon.width + gap
      : icon.x - gap - w;
  const y = upright
    ? icon.y + (icon.height - h) / 2
    : edge === 3
      ? icon.y + icon.height + gap
      : icon.y - gap - h;
  const onto = (at: number, from: number, room: number, size: number) =>
    Math.round(Math.max(from + 4, Math.min(at, from + room - size - 4)));
  return [onto(x, screen.x, screen.width, w), onto(y, screen.y, screen.height, h)];
}

/** Whether the pointer is on this monitor at all, so a neighbouring monitor never counts as "at the edge". */
export function pointerOnMonitor(monitor: Rect, px: number, py: number): boolean {
  return (
    px >= monitor.x &&
    px < monitor.x + monitor.width &&
    py >= monitor.y &&
    py < monitor.y + monitor.height
  );
}

/** Distances at which the edge brings the dock (enter) and lets go of it (leave > enter, so the boundary never flickers). */
export function edgeThresholds(showThreshold: number): { enter: number; leave: number } {
  const enter = Math.max(1, showThreshold);
  return { enter, leave: enter + Math.max(6, Math.round(enter * 0.5)) };
}

/** Maps the `animation-duration` setting (ms, what a 200 ms slide used to take) to a time-scale factor for a spring. */
export function springTimeScale(durationMs: number, referenceMs = 200): number {
  return durationMs > 0 ? referenceMs / durationMs : 1;
}

/**
 * Rise of an icon's rendered top above the dock's top edge. `restingTop` is the icon's top within the dock,
 * `pivotY` the fraction of its height it scales about. Positive when the icon pokes out above the bar.
 */
export function riseAbove(
  restingTop: number,
  translationY: number,
  height: number,
  pivotY: number,
  scale: number,
): number {
  return -(restingTop + translationY - (scale - 1) * pivotY * height);
}

/** Whether the pointer is worth an actor pick: only near the dock, where an icon can be under it. */
export function pointerNearDock(bounds: Rect, reach: number, px: number, py: number): boolean {
  return (
    px >= bounds.x - reach &&
    px <= bounds.x + bounds.width + reach &&
    py >= bounds.y - reach &&
    py <= bounds.y + bounds.height + reach
  );
}

/** How much longer the bar gets under the pointer: the bell of `Magnification._tick` summed over a full row. */
export function magnifiedGrowth(
  cell: number,
  pitch: number,
  maxScale: number,
  falloff: number,
): number {
  return ((maxScale - 1) * cell * falloff * 0.62 * Math.sqrt(2 * Math.PI)) / pitch;
}

/**
 * The size chosen in Settings, or the largest smaller one with which the dock (`length` px at a given icon size) keeps within `room`.
 * shortcut: even `min` is too long past about 35 icons along a 1280 px edge, or 20 along a 720 px side; let the row scroll when that is needed.
 */
export function fittingIconSize(
  wanted: number,
  room: number,
  length: (iconSize: number) => number,
  min = 16,
): number {
  let size = wanted;
  while (size > min && length(size) > room) size--;
  return size;
}

/**
 * How many window previews stand side by side, four if there is room, and how wide each is (`wide` or less), so that all `count` fit into
 * `w` × `h`. 14 and 38 px are what a preview takes besides its picture: its padding, its name and the room to the next.
 * shortcut: more than some 70 windows of one app run off a 1280 × 720 screen, let the popup scroll when that happens to somebody.
 */
export function previewGrid(
  count: number,
  wide: number,
  w: number,
  h: number,
): { columns: number; width: number } {
  for (let width = wide; ; width = Math.round(width * 0.9)) {
    const across = Math.floor(w / (width + 14));
    const down = Math.max(1, Math.floor(h / (width * 0.625 + 38)));
    const columns = Math.max(1, Math.min(4, across), Math.ceil(count / down));
    if (columns <= across || width < 60) return { columns, width };
  }
}
