import { Extension, InjectionManager, } from 'resource:///org/gnome/shell/extensions/extension.js';
import { layoutManager } from 'resource:///org/gnome/shell/ui/main.js';
import { WindowPreview } from 'resource:///org/gnome/shell/ui/windowPreview.js';
import { WorkspaceAnimationController } from 'resource:///org/gnome/shell/ui/workspaceAnimation.js';
import { disableEffect, enableEffect } from './manager/event_manager.js';
import { addShadowInOverview } from './patch/add_shadow_in_overview.js';
import { addShadowsInWorkspaceSwitch, removeShadowsAfterWorkspaceSwitch, } from './patch/workspace_switch.js';
import { logDebug } from './utils/log.js';
import { initPrefs, uninitPrefs } from './utils/settings.js';
export default class RoundedWindowCornersReborn extends Extension {
    // The extension works by overriding (monkey patching) the code of GNOME
    // Shell's internal methods. InjectionManager is a convenience class that
    // stores references to the original methods and allows to easily restore
    // them when the extension is disabled.
    #injectionManager = null;
    #layoutManagerStartupConnection = null;
    #workspaceSwitchConnections = null;
    enable() {
        // Initialize extension preferences
        initPrefs(this.getSettings());
        this.#injectionManager = new InjectionManager();
        if (layoutManager._startingUp) {
            // Wait for GNOME Shell to be ready before enabling rounded corners
            this.#layoutManagerStartupConnection = layoutManager.connect('startup-complete', () => {
                enableEffect();
                layoutManager.disconnect(
                // biome-ignore lint/style/noNonNullAssertion: Since this happens inside of the connection, there is no way for this to be null.
                this.#layoutManagerStartupConnection);
                // disable() must not disconnect it again.
                this.#layoutManagerStartupConnection = null;
            });
        }
        else {
            enableEffect();
        }
        const self = this;
        // WindowPreview is a widget that shows a window in the overview.
        // We need to override its `_addWindow` method to add a shadow actor
        // to the preview, otherwise overview windows won't have custom
        // shadows.
        this.#injectionManager.overrideMethod(WindowPreview.prototype, '_addWindow', addWindow => function (window) {
            addWindow.call(this, window);
            addShadowInOverview(window, this);
        });
        // The same way we applied a cloned shadow actor to window previews in
        // the overview, we also need to apply it to windows during workspace
        // switching.
        this.#injectionManager.overrideMethod(WorkspaceAnimationController.prototype, '_prepareWorkspaceSwitch', prepareWorkspaceSwitch => function (workspaceIndices) {
            prepareWorkspaceSwitch.call(this, workspaceIndices);
            self.#workspaceSwitchConnections =
                addShadowsInWorkspaceSwitch(this);
        });
        this.#injectionManager.overrideMethod(WorkspaceAnimationController.prototype, '_finishWorkspaceSwitch', finishWorkspaceSwitch => function (switchData) {
            removeShadowsAfterWorkspaceSwitch(this);
            finishWorkspaceSwitch.call(this, switchData);
            // The destroyed switch actors already dropped these; disable() must not do it again.
            self.#workspaceSwitchConnections = null;
        });
        logDebug('Enabled');
    }
    disable() {
        // Restore patched methods
        this.#injectionManager?.clear();
        this.#injectionManager = null;
        disableEffect();
        if (this.#layoutManagerStartupConnection !== null) {
            layoutManager.disconnect(this.#layoutManagerStartupConnection);
            this.#layoutManagerStartupConnection = null;
        }
        for (const connection of this.#workspaceSwitchConnections ?? []) {
            connection.object.disconnect(connection.id);
        }
        logDebug('Disabled');
        uninitPrefs();
    }
}
