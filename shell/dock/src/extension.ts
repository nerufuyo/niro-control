import { Extension } from "resource:///org/gnome/shell/extensions/extension.js";
import { DockManager } from "./lib/dockManager.js";

export default class DockExtension extends Extension {
  private _dockManager: DockManager | null = null;

  enable(): void {
    this._dockManager = new DockManager();
    this._dockManager.enable(this.getSettings());
  }

  /** Called by the island: how far down it reaches, in pixels. */
  leaveRoom(tall: number): void {
    this._dockManager?.leaveRoom(tall);
  }

  disable(): void {
    if (this._dockManager) {
      this._dockManager.disable();
      this._dockManager = null;
    }
  }
}
