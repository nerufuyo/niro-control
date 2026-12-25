// The look of the panel as three layers, each with its own alpha, so that the opacity of the glass never touches the text:
//   1. glass     the window material, the only layer that follows Look > Opacity (and the Look tint in the dark scheme)
//   2. surfaces  sidebar, content, controls, raised things: fixed alphas high enough to carry text over any wallpaper
//   3. foreground text and dividers: fixed, never faded by anything above
// Pure (no GTK), so tests can check the contrast. window.ts turns tokens() into a GTK stylesheet.

export type Scheme = 'dark' | 'light';
export type RGB = [number, number, number];
export interface Layer {rgb: RGB; a: number}
export interface Tokens {
    glass: Layer; sidebar: Layer; content: Layer; group: Layer; elevated: Layer; hover: Layer;
    text1: Layer; text2: Layer; text3: Layer; textDisabled: Layer; divider: Layer; border: Layer;
}

const clamp = (n: number, lo: number, hi: number) => Math.min(hi, Math.max(lo, n));
export const hexToRgb = (hex: string): RGB | null => {
    const m = /^#([0-9a-f]{6})$/i.exec((hex ?? '').trim());
    return m ? [0, 2, 4].map(i => parseInt(m[1].slice(i, i + 2), 16)) as RGB : null;
};
const luminance = ([r, g, b]: RGB) => [r, g, b].map(v => { v /= 255; return v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4; }).reduce((s, v, i) => s + v * [0.2126, 0.7152, 0.0722][i], 0);

/** Look > Opacity (0 to 100) as the alpha of the glass: 80 (the default) is half see-through; the ends are clear glass and solid. */
export function glassAlpha(opacity: number): number {
    const o = clamp(Number.isFinite(opacity) ? opacity : 80, 0, 100);
    return o <= 80 ? 0.2 + 0.3 * (o / 80) : 0.5 + 0.5 * ((o - 80) / 20);
}

/** Solidity of the surfaces, 0 to 100 each (see appearance.ts for the floors that keep text readable). */
export interface Surfaces {sidebar: number; content: number; elevated: number}
export const DEFAULT_SURFACES: Surfaces = {sidebar: 73, content: 73, elevated: 82};

export function tokens(scheme: Scheme, opacity: number, tint?: string, surfaces: Surfaces = DEFAULT_SURFACES): Tokens {
    const L = (rgb: RGB, a: number): Layer => ({rgb, a});
    const sb = clamp(surfaces.sidebar, 0, 100) / 100, ct = clamp(surfaces.content, 0, 100) / 100, el = clamp(surfaces.elevated, 0, 100) / 100;
    if (scheme === 'dark') {
        const t = hexToRgb(tint ?? '');
        return {
            glass: L(t && luminance(t) < 0.12 ? t : [20, 20, 24], glassAlpha(opacity)),
            sidebar: L([18, 18, 22], sb), content: L([16, 16, 20], ct), group: L([255, 255, 255], 0.06), elevated: L([35, 35, 42], Math.min(1, el + 0.02)), hover: L([255, 255, 255], 0.07),
            text1: L([255, 255, 255], 0.96), text2: L([255, 255, 255], 0.75), text3: L([255, 255, 255], 0.60), textDisabled: L([255, 255, 255], 0.42),
            divider: L([255, 255, 255], 0.10), border: L([255, 255, 255], 0.16),
        };
    }
    return {
        glass: L([244, 244, 248], glassAlpha(opacity)),
        sidebar: L([238, 238, 243], sb), content: L([250, 250, 252], ct), group: L([255, 255, 255], 0.45), elevated: L([255, 255, 255], Math.min(1, el + 0.02)), hover: L([0, 0, 0], 0.06),
        text1: L([0, 0, 0], 0.90), text2: L([0, 0, 0], 0.70), text3: L([0, 0, 0], 0.56), textDisabled: L([0, 0, 0], 0.38),
        divider: L([0, 0, 0], 0.10), border: L([0, 0, 0], 0.10),
    };
}

// ---- Contrast (WCAG 2): what a person sees, from the wallpaper up
const over = (top: Layer, below: RGB): RGB => top.rgb.map((c, i) => Math.round(c * top.a + below[i] * (1 - top.a))) as RGB;
export function contrast(a: RGB, b: RGB): number {
    const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
    return (hi + 0.05) / (lo + 0.05);
}
/**
 * A surface is painted over the glass, and two layers add up (0.42 and 0.78 make 0.87: all but solid). This is the alpha that makes the
 * two together as solid as the surface says, never under 0.73, where secondary text on a card still reads over white. A solid one stays solid.
 */
export function overGlass(layer: Layer, glass: number): Layer {
    const target = Math.max(layer.a, 0.73);
    return {rgb: layer.rgb, a: layer.a >= 1 ? 1 : target <= glass ? 0 : (target - glass) / (1 - glass)};
}
/** The colour behind a row of text: wallpaper, glass, content, group. `where` says which of them the text sits on. */
export function surfaceBehind(t: Tokens, wallpaper: RGB, where: 'group' | 'content' | 'sidebar'): RGB {
    const glass = over(t.glass, wallpaper), content = overGlass(t.content, t.glass.a);
    return where === 'group' ? over(t.group, over(content, glass)) : where === 'content' ? over(content, glass) : over(overGlass(t.sidebar, t.glass.a), glass);
}
export function textContrast(t: Tokens, text: keyof Tokens, wallpaper: RGB, where: 'group' | 'content' | 'sidebar'): number {
    const bg = surfaceBehind(t, wallpaper, where);
    return contrast(over(t[text], bg), bg);
}

// ---- The stylesheet
const rgba = (l: Layer) => `rgba(${l.rgb.join(', ')}, ${+l.a.toFixed(3)})`;

/** Black or white, whichever reads better on `accent`. */
export const onAccent = (accent: string) => { const c = hexToRgb(accent); return c && contrast(c, [0, 0, 0]) > contrast(c, [255, 255, 255]) * 1.6 ? '#000000' : '#FFFFFF'; };

/**
 * GTK 4 CSS: named colours for the tokens, libadwaita's foreground colours pointed at them, and the rules for the layers. The switches, the
 * sliders and the focus ring wear Niro's accent, not GNOME's (`vars`: libadwaita 1.6 and later read theirs from CSS variables).
 */
export function stylesheet(scheme: Scheme, opacity: number, tint?: string, surfaces: Surfaces = DEFAULT_SURFACES, accent = '#E8472B', vars = false): string {
    const t = tokens(scheme, opacity, tint, surfaces), hue = hexToRgb(accent) ? accent : '#E8472B', dark = scheme === 'dark';
    return `
@define-color accent_bg_color ${hue};
@define-color accent_color ${hue};
@define-color accent_fg_color ${onAccent(hue)};
${vars ? `:root { --accent-bg-color: ${hue}; --accent-color: ${hue}; --accent-fg-color: ${onAccent(hue)}; }` : ''}
@define-color niro_glass ${rgba(t.glass)};
@define-color niro_sidebar ${rgba(overGlass(t.sidebar, t.glass.a))};
@define-color niro_content ${rgba(overGlass(t.content, t.glass.a))};
@define-color niro_group ${rgba(t.group)};
@define-color niro_elevated ${rgba(t.elevated)};
@define-color niro_hover ${rgba(t.hover)};
@define-color niro_fill ${dark ? 'rgba(255, 255, 255, 0.12)' : 'rgba(0, 0, 0, 0.08)'};
@define-color niro_fill_hover ${dark ? 'rgba(255, 255, 255, 0.18)' : 'rgba(0, 0, 0, 0.13)'};
@define-color niro_text_1 ${rgba(t.text1)};
@define-color niro_text_2 ${rgba(t.text2)};
@define-color niro_text_3 ${rgba(t.text3)};
@define-color niro_border ${rgba(t.border)};
@define-color niro_divider ${rgba(t.divider)};
@define-color window_fg_color @niro_text_1;
@define-color view_fg_color @niro_text_1;
@define-color card_fg_color @niro_text_1;
@define-color headerbar_fg_color @niro_text_1;
@define-color sidebar_fg_color @niro_text_1;

/* 1. the glass: only the window's own background follows Look > Opacity */
window.niro-window { background-color: @niro_glass; border: 1px solid @niro_border; color: @niro_text_1; font-size: 13px; }
window.niro-window:not(.maximized):not(.fullscreen):not(.tiled), window.niro-window.csd:not(.maximized):not(.fullscreen):not(.tiled) { border-radius: 14px; }
/* 2. the surfaces on it: 12 for a card, 8 for what stands in one, round for what is pressed */
.niro-content { background-color: @niro_content; }
/* one measure for every page: 16 px of window all round, 12 under the header and under a heading, 18 between sections, 12 inside a card */
.niro-window headerbar { background: transparent; box-shadow: none; min-height: 28px; padding: 16px 17px 0; }   /* (libadwaita draws it over the 1 px border) */
.niro-window headerbar > windowhandle > box { padding: 0; }
.niro-preview { border-radius: 12px; background-color: @niro_elevated; border: none; }
/* rows that belong together are one card, without lines between them */
.niro-window .boxed-list, .niro-window preferencesgroup list { background-color: @niro_group; border: none; box-shadow: none; border-radius: 12px; padding: 3px 0; }
.niro-window .boxed-list row, .niro-window preferencesgroup row { background-color: transparent; border: none; box-shadow: none; border-radius: 9px; padding: 0; margin: 0 3px; }
.niro-window row row, .niro-window .boxed-list row row, .niro-window row > box > revealer list, .niro-window preferencesgroup button row { margin: 0; }
.niro-window row.expander list { background: none; padding: 0; }
.niro-window row > box.header { min-height: 44px; margin: 0 9px; border-spacing: 8px; }
.niro-window row > box.header > box.title { margin-top: 6px; margin-bottom: 6px; border-spacing: 1px; }
.niro-window row.entry > box.header { margin: 0 3px; }   /* (its text and its pencil have 6 px of their own) */
.niro-window row.entry image { padding: 0; min-width: 16px; min-height: 16px; }
.niro-window row .title { font-size: 13px; font-weight: 500; }
.niro-window .dim-label, .niro-window .dimmed, .niro-window .caption, .niro-window .body, .niro-window row .subtitle { font-size: 12px; }
.niro-window .title-4 { font-size: 15px; font-weight: 600; }
.niro-window row.activatable:hover:not(:selected) { background-color: @niro_hover; }
.niro-title, .niro-window statuspage .title { font-size: 17px; font-weight: 600; }
.niro-window statuspage .icon { -gtk-icon-size: 40px; margin-bottom: 12px; color: @niro_text_2; }
.niro-window statuspage .title { margin-bottom: 6px; }
.niro-window statuspage .description { font-size: 13px; color: @niro_text_2; }
.niro-window banner > revealer > widget { background: @niro_group; border-radius: 12px; padding: 6px 12px; }
.niro-window banner.niro-banner > revealer > widget { margin: 0 16px 8px; }
.niro-window banner .heading { font-size: 13px; font-weight: 500; }
.niro-window flowboxchild { padding: 0; }
.niro-window preferencesgroup > box > box.header { min-height: 0; margin: 0; }
.niro-window preferencesgroup > box { border-spacing: 12px; }
/* a bare pictogram at the end of a line stands on the edge the others stand on */
 .niro-window row button.niro-quiet:last-child, .niro-window row menubutton.niro-quiet:last-child, .niro-window row.entry button.flat:last-child, .niro-window row.entry > box.header > .editable-area:last-child { margin-right: -6px; }
.niro-heading, .niro-window preferencesgroup .heading.h4 { font-size: 12px; font-weight: 600; color: @niro_text_2; }
/* the list of pages, and a group of settings that opens in place: its name, what it holds, its rows */
.niro-sidebar { background-color: @niro_sidebar; }
.niro-window .sidebar-pane { background: none; }
.niro-window overlay-split-view > .background { background-color: ${dark ? '#1E1F25' : '#CFD1DA'}; }   /* (over the page, in a narrow window) */
.niro-window .niro-nav > button { background: none; border-radius: 9px; min-height: 32px; padding: 0 12px; font-size: 13px; font-weight: 500; }
.niro-window .niro-nav > button:hover { background-color: @niro_hover; }
.niro-window .niro-nav > button:checked { background-color: #FFFFFF; color: #17181D; box-shadow: 0 1px 3px rgba(0, 0, 0, 0.25); }
.niro-fold { background-color: @niro_group; border-radius: 12px; }
.niro-window .niro-fold .boxed-list { background: none; }
.niro-window button.niro-fold-head { background: none; border-radius: 12px; min-height: 28px; padding-top: 8px; padding-bottom: 8px; }
.niro-window button.niro-fold-head:hover { background-color: @niro_hover; }
.niro-fold-name { font-size: 13px; font-weight: 600; }
.niro-window .niro-fold-head .dim-label { font-weight: 400; }
/* the desktop in small */
.niro-desk { border-radius: 12px; background: linear-gradient(120deg, #23676C, #6B5A3C 55%, #B5452B); }
.niro-part-name { font-size: 12px; font-weight: 600; color: #17181D; background-color: #FFFFFF; border-radius: 999px; padding: 4px 11px; box-shadow: 0 1px 4px rgba(0, 0, 0, 0.35); }
/* what is pressed: 28 high, on a quiet fill. One main button is white; of several choices the chosen one is white; ember is for what is on */
.niro-window button { color: @niro_text_1; font-size: 12px; font-weight: 600; min-height: 28px; min-width: 0; padding: 0 12px; border: none; border-radius: 999px; background: none; background-color: @niro_fill; box-shadow: none; }
.niro-window button label { line-height: 16px; }   /* (an even number: as much above as under it in 28 px) */
.niro-window button:hover { background-color: @niro_fill_hover; }
.niro-window button:focus-visible { outline: 2px solid @accent_bg_color; outline-offset: 1px; }
.niro-window button.flat, .niro-window button.niro-quiet { background: none; }
.niro-window button.flat:hover, .niro-window button.niro-quiet:hover, .niro-window menubutton.niro-quiet > button:hover { background-color: @niro_fill; }
.niro-window button.image-button, .niro-window button.niro-round, .niro-window menubutton.niro-round > button { min-width: 28px; padding: 0; }
.niro-window menubutton.niro-quiet > button { background: none; }
.niro-window button.suggested-action, .niro-window button.suggested-action:hover { background-color: ${dark ? '#FFFFFF' : '#17181D'}; color: ${dark ? '#17181D' : '#FFFFFF'}; }
.niro-window button.destructive-action, .niro-window button.destructive-action:hover { background-color: @niro_fill; color: ${dark ? '#FF8A80' : '#B3261E'}; }
.niro-window windowcontrols { border-spacing: 6px; margin: 0; }
.niro-window windowcontrols > button, .niro-window windowcontrols > button:hover { padding: 0; min-height: 28px; min-width: 28px; margin: 0; background: none; }
.niro-window windowcontrols > button > image { padding: 6px; }
.niro-segments { background-color: @niro_fill; border-radius: 999px; padding: 2px; }
.niro-window .niro-segments > button { background: none; color: @niro_text_2; min-height: 24px; padding: 0 11px; }
.niro-window .niro-segments > button:hover { background: none; color: @niro_text_1; }
.niro-window button.toggle:checked, .niro-window .niro-segments > button:checked { background-color: #FFFFFF; color: #17181D; }
.niro-window .niro-segments > button:checked { box-shadow: 0 1px 3px rgba(0, 0, 0, 0.25); }
.niro-window button.niro-part { background: none; padding: 0; min-height: 0; border-radius: 12px; }
.niro-window button.niro-part:hover { background-color: rgba(255, 255, 255, 0.10); }
.niro-window button.niro-part:focus-visible { outline-offset: -2px; }
.niro-window button.niro-layout { padding: 10px; border-radius: 12px; background-color: @niro_group; }
.niro-window button.niro-layout:hover { background-color: @niro_fill; }
.niro-window button.niro-layout:checked { background-color: alpha(@accent_bg_color, 0.3); color: @niro_text_1; }
.niro-window switch { min-width: 32px; min-height: 16px; padding: 2px; border-radius: 999px; background-color: @niro_fill_hover; }
.niro-window switch:checked { background-color: @accent_bg_color; }
.niro-window switch > slider { min-width: 16px; min-height: 16px; border-radius: 999px; background-color: #FFFFFF; box-shadow: 0 1px 2px rgba(0, 0, 0, 0.35); }
.niro-window scale { padding: 8px 6px; }
.niro-window scale > trough { min-height: 4px; border-radius: 999px; background-color: @niro_fill_hover; }
.niro-window scale > trough > highlight { min-height: 4px; border-radius: 999px; background-color: @accent_bg_color; }
.niro-window scale > trough > slider { min-width: 12px; min-height: 12px; margin: -4px; border-radius: 999px; background-color: #FFFFFF; box-shadow: 0 1px 3px rgba(0, 0, 0, 0.4); }
.niro-window spinbutton { min-height: 28px; border-radius: 999px; background-color: @niro_fill; box-shadow: none; border: none; font-size: 13px; font-weight: 600; }
.niro-window spinbutton > text { min-height: 28px; padding: 0 2px; min-width: 20px; }
.niro-window spinbutton > button { background: none; border: none; min-width: 28px; min-height: 28px; padding: 0; margin: 0; }
.niro-window row.spin spinbutton, .niro-window row.spin spinbutton > text { min-height: 28px; margin: 0; }
.niro-window entry, .niro-window searchentry { min-height: 28px; border-radius: 999px; background-color: @niro_fill; box-shadow: none; font-size: 12px; }
.niro-window spinbutton:focus-within, .niro-window entry:focus-within { outline: 2px solid @accent_bg_color; outline-offset: -1px; }
.niro-window button.niro-keys, .niro-window button.niro-keys:hover { background: none; padding: 0; border-radius: 8px; }
.niro-key { font-size: 12px; font-weight: 600; background-color: @niro_fill; border-radius: 8px; padding: 4px 9px; min-width: 8px; }
.niro-keys:hover .niro-key { background-color: @niro_fill_hover; }
.niro-window button.niro-dot, .niro-window button.niro-dot:checked, .niro-window button.niro-dot:hover { background: none; padding: 0; min-width: 26px; min-height: 26px; color: @niro_text_1; }
/* any other colour: the swatch in a ring of all of them */
.niro-window .niro-color > button, .niro-window .niro-color > button:hover { background: conic-gradient(#FF453A, #FFD60A, #30D158, #64D2FF, #5E5CE6, #FF375F, #FF453A); padding: 3px; min-width: 20px; min-height: 20px; }
.niro-window .niro-color colorswatch, .niro-window .niro-color colorswatch > overlay { border-radius: 999px; min-width: 18px; min-height: 18px; box-shadow: none; }
/* 3. the foreground: set on the containers too, so no libadwaita palette lookup decides it
   (and libadwaita dims secondary text with opacity, which also dims it over the glass: use a colour instead) */
.niro-content, .niro-window headerbar, .niro-window row, .niro-window .boxed-list { color: @niro_text_1; }
.niro-window .dim-label, .niro-window .dimmed, .niro-window .subtitle, .niro-window row .subtitle { opacity: 1; color: @niro_text_2; }
.niro-window .caption.dim-label { color: @niro_text_3; }
.niro-window entry, .niro-window searchentry { color: @niro_text_1; }
.niro-window entry text placeholder, .niro-window searchentry text placeholder { color: @niro_text_3; opacity: 1; }
.niro-window separator { background-color: @niro_divider; }
`.replace(/font-size: (\d+)px/g, (_m, px) => `font-size: ${Number(px) * 0.75}pt`);   // (the same size, but GNOME's text size scales pt and never px)
}

/**
 * One treatment of edges for every Niro surface that floats (shell popups, Quick Settings, notifications, the Search palette):
 * the radii, the border and the shadow. Island and Dock keep their own radius settings and are not forced into it.
 */
export const EDGE = {
    radiusCard: 12, radiusPopup: 20, radiusSheet: 28,
    borderDark: 'rgba(255, 255, 255, 0.16)', borderLight: 'rgba(0, 0, 0, 0.10)',
    shadowDark: '0 8px 28px rgba(0, 0, 0, 0.45)', shadowLight: '0 8px 28px rgba(0, 0, 0, 0.25)',
};
