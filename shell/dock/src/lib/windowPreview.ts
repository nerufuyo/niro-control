import Clutter from "gi://Clutter";
import GLib from "gi://GLib";
import type Meta from "gi://Meta";
import Shell from "gi://Shell";
import St from "gi://St";
import * as Main from "resource:///org/gnome/shell/ui/main.js";
import { box } from "./compat.js";
import { SignalManager } from "./signalManager.js";

type IconActor = InstanceType<typeof St.BoxLayout>;

interface ThumbData {
  actor: InstanceType<typeof St.BoxLayout>;
  metaWindow: Meta.Window;
  app: Shell.App;
}

const UPDATE_INTERVAL_MS = 200; // 5fps
const CLOSE_DELAY_MS = 300;
/** How long the pointer rests on an icon before the first preview opens. */
const OPEN_DELAY_MS = 400;
const MAX_COLUMNS = 4;

export class WindowPreviewPopup {
  private _signals: SignalManager;
  private _popup: InstanceType<typeof St.BoxLayout> | null = null;
  private _thumbs: ThumbData[] = [];
  private _updateTimer: number | null = null;
  private _closeTimer: number | null = null;
  private _openTimer: number | null = null;
  private _refreshTimer: number | null = null;
  private _visible = false;
  /** The fade-out is running; `_restY` is where the popup rests, so a returning pointer can bring it back. */
  private _closing = false;
  private _restY = 0;
  private _dismissed = false;
  private _previewWidth: number;
  private _lastIconActor: IconActor | null = null;
  private _currentApp: Shell.App | null = null;

  constructor() {
    this._signals = new SignalManager();
    this._previewWidth = 200;
  }

  setPreviewWidth(width: number): void {
    this._previewWidth = width;
  }

  isVisible(): boolean {
    return this._visible;
  }

  /**
   * Returns the bounding rectangle of the popup so DockVisibility
   * can ignore pointer events inside it.
   */
  getBounds(): { x: number; y: number; width: number; height: number } | null {
    if (!this._popup || !this._visible) return null;
    const [x, y] = this._popup.get_transformed_position();
    const [w, h] = this._popup.get_size();
    return { x, y, width: w, height: h };
  }

  show(app: Shell.App, iconActor: IconActor): void {
    this._cancelOpenTimer();
    // One already up (the pointer is browsing) switches at once.
    if (this._popup && !this._dismissed) {
      this._open(app, iconActor);
      return;
    }
    this._openTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, OPEN_DELAY_MS, () => {
      this._openTimer = null;
      // No window left first: a quit app's icon is already destroyed.
      if (app.get_windows().length > 0 && iconActor.hover) this._open(app, iconActor);
      return GLib.SOURCE_REMOVE;
    });
  }

  private _open(app: Shell.App, iconActor: IconActor): void {
    const windows = app.get_windows();
    // An app with no window has nothing to preview, and another app's popup must not stay up under its icon.
    if (windows.length === 0) {
      this.dismiss();
      return;
    }

    // Already up (or still fading in) for this app: building it again would blink.
    if (this._popup && this._currentApp === app && !this._dismissed) {
      this.cancelScheduledHide();
      return;
    }

    this._lastIconActor = iconActor;
    // Destroy synchronously to avoid race condition with async hide animation
    this._destroyPopupSync();
    this._createPopup(app, windows, iconActor);
  }

  hide(): void {
    this._cancelOpenTimer();
    this._cancelCloseTimer();
    this._cancelRefreshTimer();
    this._stopUpdateTimer();

    if (this._popup && !this._closing) {
      this._animateOut(() => {
        this._destroyPopup();
      });
    }
  }

  /** Hide for good: unlike a hover-out, a returning pointer does not bring this popup back. */
  dismiss(): void {
    this._dismissed = true;
    this.hide();
  }

  scheduleHide(): void {
    this._cancelOpenTimer();
    this._cancelCloseTimer();
    this._closeTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, CLOSE_DELAY_MS, () => {
      this.hide();
      this._closeTimer = null;
      return GLib.SOURCE_REMOVE;
    });
  }

  /** The pointer is back: drop the pending hide, and turn a fade-out that already started around. */
  cancelScheduledHide(): void {
    this._cancelCloseTimer();
    if (!this._closing || this._dismissed || !this._popup) return;
    this._closing = false;
    this._popup.remove_all_transitions();
    this._startUpdateTimer();
    this._popup.ease({
      opacity: 255,
      y: this._restY,
      duration: 100,
      mode: Clutter.AnimationMode.EASE_OUT_QUAD,
      onComplete: () => {
        this._visible = true;
      },
    });
  }

  stop(): void {
    this._cancelOpenTimer();
    this._cancelCloseTimer();
    this._cancelRefreshTimer();
    this._stopUpdateTimer();
    this._destroyPopup();
  }

  private _createPopup(app: Shell.App, windows: Meta.Window[], iconActor: IconActor): void {
    this._currentApp = app;
    const grid = new St.BoxLayout({
      style_class: "dock-preview-grid",
      ...box(false),
      reactive: true,
    });

    const columns = Math.min(windows.length, MAX_COLUMNS);
    const thumbHeight = Math.round(this._previewWidth * 0.625);
    const thumbSpacing = 6;

    let col = 0;
    let row = 0;
    const rows: ThumbData[][] = [];

    // First pass: non-minimized windows
    for (const metaWin of windows) {
      if (metaWin.minimized) continue;

      const thumbData = this._createThumb(app, metaWin, thumbHeight);
      this._thumbs.push(thumbData);

      if (!rows[row]) rows[row] = [];
      rows[row].push(thumbData);

      col++;
      if (col >= columns) {
        col = 0;
        row++;
      }
    }

    // If all windows are minimized, show them with reduced opacity
    if (this._thumbs.length === 0) {
      for (const metaWin of windows) {
        const thumbData = this._createThumb(app, metaWin, thumbHeight);
        thumbData.actor.opacity = 128;
        this._thumbs.push(thumbData);

        if (!rows[row]) rows[row] = [];
        rows[row].push(thumbData);

        col++;
        if (col >= columns) {
          col = 0;
          row++;
        }
      }
    }

    // Build row layout
    for (const rowData of rows) {
      const rowBox = new St.BoxLayout({
        style_class: "dock-preview-row",
        ...box(false),
      });
      rowBox.set_style(`spacing: ${thumbSpacing}px;`);
      for (const thumbData of rowData) {
        rowBox.add_child(thumbData.actor);
      }
      grid.add_child(rowBox);
    }

    // Create outer popup container
    this._popup = new St.BoxLayout({
      style_class: "dock-preview-popup bms-popup-blur-target niro-glass",
      ...box(true),
      reactive: true,
    });
    this._popup.add_child(grid);

    // Keep popup open when mouse is over it
    this._signals.connect(this._popup, "enter-event", () => {
      this.cancelScheduledHide();
      return Clutter.EVENT_PROPAGATE;
    });
    this._signals.connect(this._popup, "leave-event", () => {
      this.scheduleHide();
      return Clutter.EVENT_PROPAGATE;
    });

    Main.layoutManager.addTopChrome(this._popup);

    // Position the popup
    this._positionPopup(iconActor);

    // Animate in
    this._animateIn();

    // Start thumbnail updates
    this._startUpdateTimer();
  }

  private _createThumb(app: Shell.App, metaWin: Meta.Window, thumbHeight: number): ThumbData {
    const thumbBox = new St.BoxLayout({
      style_class: "dock-preview-thumb",
      ...box(true),
      reactive: true,
      x_align: Clutter.ActorAlign.CENTER,
    });

    // Window thumbnail using Clutter.Clone of the window actor
    const windowActors = global.get_window_actors();
    for (const wa of windowActors) {
      const metaWin2 = wa.get_meta_window();
      if (metaWin2 === metaWin) {
        const clone = new Clutter.Clone({
          source: wa,
          x_align: Clutter.ActorAlign.CENTER,
        });
        // Scale the clone to fit the thumbnail width
        const [actorWidth, actorHeight] = wa.get_size();
        if (actorWidth > 0 && actorHeight > 0) {
          // Fit inside width x thumbHeight so tall windows can't overflow the popup.
          const scale = Math.min(this._previewWidth / actorWidth, thumbHeight / actorHeight);
          clone.set_size(Math.round(actorWidth * scale), Math.round(actorHeight * scale));
        }
        thumbBox.add_child(clone);
        break;
      }
    }

    // Window title
    const title = metaWin.get_title() || "Window";
    const titleLabel = new St.Label({
      style_class: "dock-preview-title",
      text: title,
      x_align: Clutter.ActorAlign.CENTER,
    });
    // Close button
    const closeBtn = new St.Button({
      style_class: "dock-preview-close-btn",
      y_align: Clutter.ActorAlign.CENTER,
      label: "×",
      reactive: true,
    });
    closeBtn.set_pivot_point(1.0, 0.0);
    this._signals.connect(closeBtn, "clicked", () => {
      metaWin.delete(global.get_current_time());
      if (this._refreshTimer !== null) {
        GLib.source_remove(this._refreshTimer);
        this._refreshTimer = null;
      }
      this._refreshTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 100, () => {
        this._refreshAfterClose(app);
        this._refreshTimer = null;
        return GLib.SOURCE_REMOVE;
      });
    });
    // Title and close button share one header row, so nothing falls outside the popup.
    const header = new St.BoxLayout({ ...box(false), x_expand: true });
    titleLabel.set_x_expand(true);
    titleLabel.clutter_text.set_ellipsize(3); // Pango.EllipsizeMode.END
    header.add_child(titleLabel);
    header.add_child(closeBtn);
    thumbBox.add_child(header);

    // Click to focus this window
    this._signals.connect(thumbBox, "button-press-event", (_actor, event) => {
      const button = (event as { get_button: () => number }).get_button();
      if (button === 1) {
        if (metaWin.minimized) {
          metaWin.unminimize();
        }
        metaWin.activate(global.get_current_time());
        this.dismiss();
      }
      return Clutter.EVENT_STOP;
    });

    // Highlight focused window
    if (metaWin.has_focus()) {
      thumbBox.add_style_class_name("dock-preview-focused");
    }

    // Set size
    const thumbWidth = this._previewWidth;
    thumbBox.set_size(thumbWidth + 8, thumbHeight + 8 + 24);

    return { actor: thumbBox, metaWindow: metaWin, app };
  }

  private _positionPopup(iconActor: IconActor): void {
    if (!this._popup) return;

    const monitor = Main.layoutManager.primaryMonitor;
    if (!monitor) return;

    const [iconX, iconY] = iconActor.get_transformed_position();
    const [iconW, iconH] = iconActor.get_size();
    const [, popupW] = this._popup.get_preferred_width(-1);
    const [, popupH] = this._popup.get_preferred_height(-1);

    // Try positioning above the icon first
    let x = iconX + (iconW - popupW) / 2;
    let y = iconY - popupH - 10;

    // If it goes above the screen, position below
    if (y < monitor.y) {
      y = iconY + iconH + 10;
    }

    // Clamp horizontal to monitor bounds
    if (x < monitor.x) {
      x = monitor.x + 4;
    } else if (x + popupW > monitor.x + monitor.width) {
      x = monitor.x + monitor.width - popupW - 4;
    }

    this._popup.set_position(Math.round(x), Math.round(y));
  }

  private _animateIn(): void {
    if (!this._popup) return;
    this._popup.opacity = 0;
    const startY = this._popup.y;
    this._restY = startY;
    this._popup.y = startY + 10;
    this._popup.ease({
      opacity: 255,
      y: startY,
      duration: 150,
      mode: Clutter.AnimationMode.EASE_OUT_QUAD,
      onComplete: () => {
        this._visible = true;
      },
    });
  }

  private _animateOut(onComplete: () => void): void {
    if (!this._popup) {
      this._visible = false;
      onComplete();
      return;
    }
    const popupRef = this._popup;
    this._closing = true;
    this._popup.ease({
      opacity: 0,
      y: this._restY + 10,
      duration: 120,
      mode: Clutter.AnimationMode.EASE_IN_QUAD,
      onComplete: () => {
        // Only run if the popup hasn't been replaced or already destroyed
        if (this._popup === popupRef) {
          this._visible = false;
          onComplete();
        }
      },
    });
  }

  private _startUpdateTimer(): void {
    this._stopUpdateTimer();
    this._updateTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, UPDATE_INTERVAL_MS, () => {
      this._updateFocusHighlights();
      return GLib.SOURCE_CONTINUE;
    });
  }

  private _stopUpdateTimer(): void {
    if (this._updateTimer !== null) {
      GLib.source_remove(this._updateTimer);
      this._updateTimer = null;
    }
  }

  private _updateFocusHighlights(): void {
    const tracker = Shell.WindowTracker.get_default();
    for (const thumb of this._thumbs) {
      const isFocused = tracker.focus_app === thumb.app && thumb.metaWindow.has_focus();
      if (isFocused) {
        if (!thumb.actor.has_style_class_name("dock-preview-focused")) {
          thumb.actor.add_style_class_name("dock-preview-focused");
        }
      } else {
        thumb.actor.remove_style_class_name("dock-preview-focused");
      }
    }
  }

  private _refreshAfterClose(app: Shell.App): void {
    if (!this._visible || this._dismissed) return;

    const windows = app.get_windows();
    if (windows.length === 0) {
      this.dismiss();
      return;
    }

    // Rebuild the popup
    this._destroyPopup();
    if (this._lastIconActor) {
      this._createPopup(app, windows, this._lastIconActor);
    }
  }

  private _destroyPopupSync(): void {
    this._cancelCloseTimer();
    this._cancelRefreshTimer();
    this._stopUpdateTimer();
    this._destroyPopup();
  }

  private _destroyPopup(): void {
    this._stopUpdateTimer();
    this._cancelCloseTimer();
    this._cancelRefreshTimer();

    // Disconnect all signal handlers FIRST while all actors are still alive
    this._signals.disconnectAll();

    if (this._popup) {
      this._popup.remove_all_transitions();
      Main.layoutManager.removeChrome(this._popup);
      this._popup.destroy();
      this._popup = null;
    }

    this._thumbs = [];

    this._visible = false;
    this._closing = false;
    this._dismissed = false;
    this._currentApp = null;
  }

  private _cancelOpenTimer(): void {
    if (this._openTimer !== null) {
      GLib.source_remove(this._openTimer);
      this._openTimer = null;
    }
  }

  private _cancelCloseTimer(): void {
    if (this._closeTimer !== null) {
      GLib.source_remove(this._closeTimer);
      this._closeTimer = null;
    }
  }

  private _cancelRefreshTimer(): void {
    if (this._refreshTimer !== null) {
      GLib.source_remove(this._refreshTimer);
      this._refreshTimer = null;
    }
  }
}
