// @ts-nocheck: converted from JavaScript; types are added file by file
// One look for the whole desktop: org.niro.control (opacity, blur, blur-strength; the niro-control package installs it)
// is copied, when it changes, to what Island's glass, the dock and the app windows (Blur my Shell) read. Without the
// schema (the package isn't installed) nothing happens.
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import St from 'gi://St';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';

import {effective, gtk3Scheme, migrateLegacy, PRESET_KEYS, resolveScheme} from './appearance.js';
import {isDarkSurface, isThemeTranslucent, shellStylesheet} from './shellTheme.js';
import {refresh as refreshGtk} from './gtkAdapter.js';
import {FROSTED, LIQUID, setBlurRadius} from './blurPipeline.js';
import {accentRules, deriveAccent, tintAlpha} from './shared/tokens.js';

const EXTENSION_DIRS = [GLib.get_user_data_dir(), '/usr/local/share', '/usr/share'].map(base => `${base}/gnome-shell/extensions`);

/** Settings of another extension, read from the schemas folder it ships, first of the copy GNOME loaded; null when it isn't there. */
export function extensionSettings(uuid, schemaId) {
    for (const dir of [Main.extensionManager.lookup(uuid)?.path, ...EXTENSION_DIRS.map(base => `${base}/${uuid}`)]) {
        try {
            const source = Gio.SettingsSchemaSource.new_from_directory(
                `${dir}/schemas`,
                Gio.SettingsSchemaSource.get_default(), false);
            const schema = source.lookup(schemaId, false);
            if (schema)
                return new Gio.Settings({settings_schema: schema});
        } catch (_e) {
            // not in this place
        }
    }
    return null;
}

export class NiroSync {
    constructor(islandSettings) {
        this._island = islandSettings;
        const source = Gio.SettingsSchemaSource.get_default();
        if (!source?.lookup('org.niro.control', true))
            return;
        this._shared = new Gio.Settings({schema_id: 'org.niro.control'});
        this._dock = extensionSettings('dock@niro.local', 'org.gnome.shell.extensions.dock');
        this._apps = extensionSettings('blur@niro.local', 'org.gnome.shell.extensions.blur-my-shell.applications');
        this._blur = extensionSettings('blur@niro.local', 'org.gnome.shell.extensions.blur-my-shell');
        this._iface = new Gio.Settings({schema_id: 'org.gnome.desktop.interface'});
        this._a11y = new Gio.Settings({schema_id: 'org.gnome.desktop.a11y.interface'});
        this._id = this._shared.connect('changed', () => this._apply());
        // signals, not polling: GNOME's colour scheme and high contrast
        this._ifaceId = this._iface.connect('changed::color-scheme', () => this._queueGtk());
        this._themeId = this._iface.connect('changed::gtk-theme', () => this._probeGtk3());
        // the shell theme can change: measure it again (user-theme's name, GNOME's colour scheme)
        const again = () => { this._remeasure = true; this._queueShell(); };
        this._schemeShellId = this._iface.connect('changed::color-scheme', again);
        const ut = Gio.SettingsSchemaSource.get_default()?.lookup('org.gnome.shell.extensions.user-theme', true);
        this._userTheme = ut ? new Gio.Settings({schema_id: 'org.gnome.shell.extensions.user-theme'}) : null;
        this._userThemeId = this._userTheme?.connect('changed::name', again) ?? 0;
        this._a11yId = this._a11y.connect('changed::high-contrast', () => this._apply());
        this._migrate();
        this._surfaces();
        this._glass();
        this._shellStyle();
        this._probeGtk3();
        try {
            this._applyAccent(this._shared.get_string('accent'), this._shared.get_string('tint'));
        } catch (e) {
            console.error(`Island: accent not applied: ${e.message}`);
        }
    }

    _flag(key, fallback) { try { return this._shared.get_boolean(key); } catch (_e) { return fallback; } }
    /** Safe mode, or GNOME's high-contrast setting: solid surfaces and no effects. */
    _safe() { return this._flag('safe-mode', false) || this._a11y.get_boolean('high-contrast'); }

    /** The old whole-window fade: saved once, windows go back to full opacity, the switch brings it back (see migrateLegacy). */
    _migrate() {
        if (!this._apps) return;
        try {
            const saved = this._shared.get_int('legacy-window-opacity'), now = this._apps.get_int('opacity');
            const next = migrateLegacy({appsOpacity: now, saved, legacyFade: this._flag('legacy-global-fade', false)});
            if (next.saved !== saved) this._shared.set_int('legacy-window-opacity', next.saved);
            if (next.appsOpacity !== now) this._apps.set_int('opacity', next.appsOpacity);
        } catch (e) { console.error(`Island: legacy fade not migrated: ${e.message}`); }
    }

    /** Top bar, Overview, menus, notifications, quick settings: the blur extension's own blur switches, in step with the look. */
    _surfaces() {
        try {
            const parts = ['panel', 'overview', 'popup'];
            const settings = Object.fromEntries(parts.map(p => [p, extensionSettings('blur@niro.local', `org.gnome.shell.extensions.blur-my-shell.${p}`)]));
            let backup = JSON.parse(this._shared.get_string('shell-surfaces-backup') || '{}');
            const blur = this._shared.get_boolean('blur') && !this._safe() && !this._flag('performance-mode', false);
            // Without blur these surfaces lose it whether the shared look dresses them or not: the blur extension blurs them on its own.
            const on = (this._flag('shell-surfaces', false) || !blur) && this._flag('universal-enabled', true) && this._flag('affect-shell', true);
            if (on) {
                if (!Object.keys(backup).length) {
                    backup = Object.fromEntries(parts.filter(p => settings[p]).map(p => [p, settings[p].get_boolean('blur')]));
                    this._shared.set_string('shell-surfaces-backup', JSON.stringify(backup));
                }
                for (const p of parts) if (settings[p] && settings[p].get_boolean('blur') !== blur) settings[p].set_boolean('blur', blur);
            } else if (Object.keys(backup).length) {
                for (const p of parts) if (settings[p] && p in backup) settings[p].set_boolean('blur', backup[p]);
                this._shared.set_string('shell-surfaces-backup', '{}');
            }
        } catch (e) { console.error(`Island: shell surfaces not synced: ${e.message}`); }
    }

    /**
     * The glass of the dock, menus, notifications and Niro's own panels, clear ("Liquid glass") or frosted: the dock's tint, and the blur
     * extension's strength and recipe. A recipe the user picked there stays.
     */
    _glass() {
        if (!this._flag('universal-enabled', true) || !this._flag('affect-shell', true)) return;
        const safe = this._safe(), liquid = this._flag('liquid-glass', true) && this._shared.get_boolean('blur') && !safe && !this._flag('performance-mode', false);
        this._dock?.set_int('dock-opacity', Math.round(tintAlpha(safe ? 100 : this._shared.get_int('opacity'), liquid) * 100));
        if (!this._blur) return;
        try {
            setBlurRadius(this._blur, this._shared.get_int('blur-strength'));
            const want = liquid ? LIQUID : FROSTED;
            for (const part of ['popup', 'dash-to-dock']) {
                const settings = extensionSettings('blur@niro.local', `org.gnome.shell.extensions.blur-my-shell.${part}`);
                const now = settings?.get_string('pipeline');
                if (now !== want && [LIQUID, FROSTED].includes(now)) settings.set_string('pipeline', want);
            }
        } catch (e) { console.error(`Island: glass not applied: ${e.message}`); }
    }

    /** The Shell stylesheet (see shellTheme.ts): loaded when shell-surfaces is on, never in high contrast, unloaded when off. Rewritten only when its text changes. */
    _shellStyle() {
        try {
            const theme = St.ThemeContext.get_for_stage(global.stage).get_theme();
            const on = this._flag('shell-surfaces', false) && this._flag('universal-enabled', true) && this._flag('affect-shell', true) && !this._a11y.get_boolean('high-contrast');
            if (!on) { this._unloadShellStyle(); return; }
            const values = Object.fromEntries(PRESET_KEYS.map(k => [k, typeof this._shared.get_value(k).unpack() === 'boolean' ? this._shared.get_boolean(k) : this._shared.get_int(k)]));
            const e = effective(values, {safeMode: this._flag('safe-mode', false), highContrast: false});
            // A theme that draws its own glass is left alone, unless solid surfaces were asked for (safe mode, the Solid preset): then the
            // surfaces are ours whatever the theme does (Fedora's top bar is see-through by default).
            const measured = this._shellMeasured();
            const solid = this._flag('safe-mode', false) || (e.sidebar >= 100 && e.content >= 100 && e.elevated >= 100);
            const own = solid ? {panel: false, popup: false, quick: false, overview: false} : measured.own;
            const css = shellStylesheet({accent: this._shared.get_string('accent'), tint: this._shared.get_string('tint'), sidebar: e.sidebar, content: e.content, elevated: e.elevated, ...measured, own});
            if (css === this._shellCss && this._shellFile) return;
            const dir = GLib.build_filenamev([GLib.get_user_cache_dir(), 'niro']);
            GLib.mkdir_with_parents(dir, 0o755);
            const path = GLib.build_filenamev([dir, 'shell-appearance.css']);
            GLib.file_set_contents(`${path}.tmp`, css);
            Gio.File.new_for_path(`${path}.tmp`).move(Gio.File.new_for_path(path), Gio.FileCopyFlags.OVERWRITE, null, null);
            if (this._shellFile) theme.unload_stylesheet(this._shellFile);
            this._shellFile = Gio.File.new_for_path(path);
            theme.load_stylesheet(this._shellFile);
            this._shellCss = css;
        } catch (e) { console.error(`Island: shell stylesheet not applied: ${e.message}`); }
    }

    /**
     * What the shell theme itself draws: which groups of surfaces have light text (so get a dark surface) and which are already
     * see-through on purpose (a glass theme: left alone). Measured with Niro's stylesheet unloaded, only when the theme could have
     * changed (first use, the user-theme name, GNOME's scheme), not on every rebuild.
     */
    _measureShell() {
        const sa = Main.panel.statusArea;
        const actors = {panel: sa.dateMenu?._clockDisplay ?? Main.panel, popup: sa.dateMenu?.menu?.box, quick: sa.quickSettings?.menu?.box, overview: Main.overview.searchEntry};
        // the actor that carries the surface's own class, found rather than assumed
        const withClass = (root, cls) => { const seen = [root]; for (let i = 0; i < seen.length && i < 200; i++) { const a = seen[i]; if (a?.has_style_class_name?.(cls)) return a; seen.push(...(a?.get_children?.() ?? [])); } return null; };
        const bgActors = {panel: Main.panel, popup: withClass(sa.dateMenu?.menu?.actor, 'popup-menu-content') ?? sa.dateMenu?.menu?.box, quick: withClass(sa.quickSettings?.menu?.actor, 'quick-settings') ?? sa.quickSettings?.menu?.box, overview: Main.overview.searchEntry};
        const dark = {}, own = {};
        for (const k of Object.keys(actors)) {
            try { dark[k] = isDarkSurface(this._rgb((actors[k] ?? Main.panel).get_theme_node().get_foreground_color())); } catch (_e) { dark[k] = true; }
            try { own[k] = isThemeTranslucent(bgActors[k].get_theme_node().get_background_color().alpha / 255); } catch (_e) { own[k] = false; }
        }
        return {dark, own};
    }

    _rgb(c) { return {r: c.red / 255, g: c.green / 255, b: c.blue / 255}; }

    _shellMeasured() {
        if (!this._measure || this._remeasure) {
            const was = this._shellFile;
            if (was) St.ThemeContext.get_for_stage(global.stage).get_theme().unload_stylesheet(was);
            this._measure = this._measureShell();
            this._remeasure = false;
            if (was) St.ThemeContext.get_for_stage(global.stage).get_theme().load_stylesheet(was);
        }
        return this._measure;
    }

    _unloadShellStyle() {
        if (!this._shellFile) return;
        St.ThemeContext.get_for_stage(global.stage).get_theme().unload_stylesheet(this._shellFile);
        this._shellFile = null; this._shellCss = null;
    }

    /** A preset or profile writes several keys at once: the Shell stylesheet is built once, shortly after the last of them. */
    _queueShell() {
        if (this._shellTimer) return;
        this._shellTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 250, () => { this._shellTimer = 0; this._shellStyle(); return GLib.SOURCE_REMOVE; });
    }

    /** Asks GTK 3 (a short-lived gjs process, no window) for its effective scheme; again only when the GTK theme changes. */
    _probeGtk3() {
        const path = GLib.getenv('NIRO_GTK3_PROBE') ?? '/usr/share/niro-control/gtk3-probe.js';
        if (!GLib.file_test(path, GLib.FileTest.EXISTS)) { this._gtk3 = 'unknown'; return; }
        try {
            const p = Gio.Subprocess.new(['gjs', '-m', path], Gio.SubprocessFlags.STDOUT_PIPE | Gio.SubprocessFlags.STDERR_SILENCE | Gio.SubprocessFlags.INHERIT_FDS);
            p.communicate_utf8_async(null, null, (proc, res) => {
                try { const [, out] = proc.communicate_utf8_finish(res); this._gtk3 = /^(dark|light)$/.test(out.trim()) ? out.trim() : 'unknown'; } catch (_e) { this._gtk3 = 'unknown'; }
                if (!this._destroyed)
                    this._queueGtk();
            });
        } catch (_e) { this._gtk3 = 'unknown'; }
    }

    /** One rewrite at a time, shortly after the last change; refreshGtk skips files whose content would not change. */
    _queueGtk() {
        if (this._gtkTimer) return;
        this._gtkTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, 400, () => {
            this._gtkTimer = 0;
            try {
                const values = Object.fromEntries(PRESET_KEYS.map(k => [k, typeof this._shared.get_value(k).unpack() === 'boolean' ? this._shared.get_boolean(k) : this._shared.get_int(k)]));
                const e = effective(values, {safeMode: this._flag('safe-mode', false), highContrast: this._a11y.get_boolean('high-contrast')});
                refreshGtk({configDir: GLib.get_user_config_dir(), // third-party GTK 4 apps follow GNOME's scheme and GTK 3 apps their theme: Niro's own light/dark choice is for its panel only
                    scheme: resolveScheme('system', this._iface.get_string('color-scheme')), scheme3: this._gtk3 === 'dark' || this._gtk3 === 'light' ? this._gtk3 : gtk3Scheme(this._iface.get_string('gtk-theme')), solid3: this._gtk3 !== 'dark' && this._gtk3 !== 'light',
                    glass: e.glass, tint: this._shared.get_string('tint'), surfaces: {sidebar: e.sidebar, content: e.content, elevated: e.elevated},
                    disabled: !this._flag('universal-enabled', true) || !this._flag('affect-gtk', true)});
            } catch (err) { console.error(`Island: GTK stylesheet not refreshed: ${err.message}`); }
            return GLib.SOURCE_REMOVE;
        });
    }

    /** Island's own highlights in the accent: the rules of its stylesheet that name the default one, again in the user's (shared/tokens.js). */
    _applyAccent(accent, tint) {
        const own = Gio.File.new_for_uri(import.meta.url).get_parent().get_parent();
        // The layouts' and the emoji's sheets too, where installed beside it.
        this._sheet ??= [own, ...['tile@niro.local', 'emoji@niro.local'].map(name => own.get_parent().get_child(name))]
            .map(dir => dir.get_child('stylesheet.css')).filter(file => file.query_exists(null))
            .map(file => new TextDecoder().decode(file.load_contents(null)[1])).join('\n');
        const css = accentRules(this._sheet, accent, tint);
        const dir = GLib.build_filenamev([GLib.get_user_cache_dir(), 'niro']);
        GLib.mkdir_with_parents(dir, 0o755);
        const path = GLib.build_filenamev([dir, 'accent.css']);
        // Every key of org.niro.control comes through _apply: reloading the stylesheet restyles the whole shell, so only when it changed.
        if (css === this._accentCss && this._accentFile)
            return;
        this._accentCss = css;
        GLib.file_set_contents(path, css);
        const theme = St.ThemeContext.get_for_stage(global.stage).get_theme();
        const file = Gio.File.new_for_path(path);
        if (this._accentFile)
            theme.unload_stylesheet(this._accentFile);
        theme.load_stylesheet(file);
        this._accentFile = file;
    }

    _apply() {
        this._migrate();
        this._surfaces();
        this._glass();
        this._queueShell();
        this._queueGtk();
        // Universal Appearance: switched off (or off for the shell), the island, dock and search keep the values they have;
        // safe mode and performance mode make the glass solid and drop the blur (mirrors effective() in control/src/appearance.ts)
        const flag = (key, fallback) => { try { return this._shared.get_boolean(key); } catch (_e) { return fallback; } };
        if (!flag('universal-enabled', true) || !flag('affect-shell', true))
            return;
        const safe = this._safe();
        const opacity = safe ? 100 : this._shared.get_int('opacity');
        const blur = this._shared.get_boolean('blur') && !safe && !flag('performance-mode', false);
        this._island.set_int('glass-tint', opacity);
        const accent = this._shared.get_string('accent');
        const tint = this._shared.get_string('tint');
        try {
            this._applyAccent(accent, tint);
        } catch (e) {
            console.error(`Island: accent not applied: ${e.message}`);
        }
        const d = deriveAccent(accent, tint) ?? {fill: accent, onFill: '#ffffff', indicator: accent}, indicator = d.indicator;
        if (this._dock) {
            this._dock.set_boolean('dock-blur-enabled', blur);
            this._dock.set_string('dock-background-color', tint);
            this._dock.set_string('custom-css',
                `#uiGroup .dock-icon:checked .dock-indicator-dot, #uiGroup .dock-icon:checked .dock-indicator-bar, #uiGroup .dock-download-bar { background-color: ${indicator}; } `
                + `#uiGroup .dock-preview-focused { border-color: ${indicator}; } `
                + `#uiGroup .dock-notification-badge { background-color: ${d.fill}; color: ${d.onFill}; }`);
        }
        if (this._apps) {
            // (the whole-window opacity is handled by _migrate: 255 unless the old fade was switched back on)
            this._apps.set_boolean('blur', blur);
        }
    }

    destroy() {
        this._destroyed = true;
        if (this._accentFile) {
            St.ThemeContext.get_for_stage(global.stage).get_theme().unload_stylesheet(this._accentFile);
            this._accentFile = null;
        }
        if (this._id)
            this._shared.disconnect(this._id);
        this._id = 0;
        if (this._ifaceId) this._iface.disconnect(this._ifaceId);
        this._unloadShellStyle();
        if (this._schemeShellId) this._iface.disconnect(this._schemeShellId);
        if (this._userThemeId) this._userTheme.disconnect(this._userThemeId);
        this._schemeShellId = this._userThemeId = 0;
        if (this._themeId) this._iface.disconnect(this._themeId);
        if (this._a11yId) this._a11y.disconnect(this._a11yId);
        this._ifaceId = this._themeId = this._a11yId = 0;
        if (this._shellTimer) GLib.source_remove(this._shellTimer);
        this._shellTimer = 0;
        if (this._gtkTimer) GLib.source_remove(this._gtkTimer);
        this._gtkTimer = 0;
    }
}
