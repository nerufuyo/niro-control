// The control panel's global "Round window corners" switch turns the effect off for every window; a custom rule for an app decides for itself.
import {test} from 'node:test';
import assert from 'node:assert/strict';
import {registerHooks} from 'node:module';

const fake = src => ({url: `data:text/javascript,${encodeURIComponent(src)}`, shortCircuit: true});
registerHooks({resolve(spec, ctx, next) {
    if (spec === 'gi://Gio' || spec === 'gi://St') return fake('export default {};');
    if (spec === 'gi://Meta') return fake('export default {WindowType: {NORMAL: 0, DIALOG: 1, MODAL_DIALOG: 2}, WindowClientType: {X11: 0}};');
    if (spec.endsWith('/box_shadow.js')) return fake('export const boxShadowCss = () => "";');
    if (spec.endsWith('/constants.js')) return fake('export const APP_SHADOWS = {}, ROUNDED_CORNERS_EFFECT = "r", SHADOW_PADDING = 0;');
    if (spec.endsWith('/file.js')) return fake('export const readFile = () => "";');
    if (spec.endsWith('/log.js')) return fake('export const logDebug = () => {};');
    if (spec.endsWith('/settings.js')) return fake('export const getPref = key => globalThis.__prefs[key];');
    return next(spec, ctx);
}});

const window = (cls = 'org.example.App') => ({gtkApplicationId: cls, get_wm_class_instance: () => cls, windowType: 0, maximizedHorizontally: false,
    maximizedVertically: false, fullscreen: false, _appType: 'Other'});
const prefs = (global, custom = {}) => {
    globalThis.__prefs = {'global-rounded-corner-settings': {enabled: true, keepRoundedCorners: {maximized: false, fullscreen: false}, ...global},
        'custom-rounded-corner-settings': custom, 'blacklist': [], 'skip-libadwaita-app': false, 'skip-libhandy-app': false};
};

test('global switch off: no window is rounded; on: they are', async () => {
    const {shouldEnableEffect} = await import('../../shell/corners/manager/utils.js');
    prefs({enabled: true});
    assert.equal(shouldEnableEffect(window()), true);
    prefs({enabled: false});
    assert.equal(shouldEnableEffect(window()), false);
});

test('an enabled custom rule for an app still rounds it with the global switch off; a disabled one falls back to the switch', async () => {
    const {shouldEnableEffect} = await import('../../shell/corners/manager/utils.js');
    const rule = enabled => ({'org.example.App': {enabled, keepRoundedCorners: {maximized: false, fullscreen: false}}});
    prefs({enabled: false}, rule(true));
    assert.equal(shouldEnableEffect(window()), true);
    prefs({enabled: false}, rule(false));
    assert.equal(shouldEnableEffect(window()), false);
});
