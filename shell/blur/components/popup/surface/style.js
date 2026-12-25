import { get_component_style } from '../../../conveniences/style.js';
import { getRoundedCorners } from '../../../render/corner_policy.js';
import { has_style_class } from '../actors.js';
import { POPUP_BACKGROUND_STYLES } from '../targets.js';

const LIQUID_GLASS_STYLE_CLASS = 'bms-popup-liquid-glass';
const LIGHT_STYLE = 1;
// Enough to tell a light surface from the white page behind it.
const DARK_TEXT_CEILING = 0.8;

export const PopupBlurSurfaceStyle = class PopupBlurSurfaceStyle {
    constructor(surface) {
        this.surface = surface;
        this.style_before_radius = null;
        this.style_with_radius = null;
        this.liquid_glass = false;
    }

    update_target_style() {
        const { target, settings } = this.surface;
        this.update_liquid_glass_style();

        if (!settings.popup.OVERRIDE_BACKGROUND) {
            this.restore_target_style();
            return;
        }

        if (has_style_class(target, 'bms-keyboard-surface') || this.surface.uses_themed_radius())
            return;

        const current_style = target.get_style();
        if (this.style_with_radius === null || current_style !== this.style_with_radius)
            this.style_before_radius = current_style;

        const base_style = this.style_before_radius ?? '';
        const separator = base_style.trim() && !base_style.trim().endsWith(';') ? '; ' : '';
        const corners = getRoundedCorners(settings.popup.ROUNDED_CORNERS);
        const radius = this.surface.get_corner_radius();
        const top = corners.corners_top ? radius : 0;
        const bottom = corners.corners_bottom ? radius : 0;

        this.style_with_radius = `${base_style}${separator}border-radius: ${top}px ${top}px ${bottom}px ${bottom}px;`;
        target.set_style(this.style_with_radius);
    }

    restore_target_style() {
        this.set_liquid_glass(false);

        if (this.style_with_radius === null)
            return;

        const target = this.surface.target;
        // A different current style belongs to Shell or another extension.
        if (target.get_style() === this.style_with_radius)
            target.set_style(this.style_before_radius);
        this.forget_radius_style();
    }

    forget_target_style() {
        this.liquid_glass = false;
        this.forget_radius_style();
    }

    forget_radius_style() {
        this.style_before_radius = null;
        this.style_with_radius = null;
    }

    update_liquid_glass_style() {
        const { target, settings, pipeline } = this.surface;
        const glass = pipeline.effects.filter(effect =>
            effect._bms_effect_type === 'refraction'
            && effect._bms_pixelize_role !== 'refraction-blur'
        );
        this.set_liquid_glass(settings.popup.OVERRIDE_BACKGROUND && glass.length > 0);

        // The recipe's ceiling is for light text, which Niro's own surfaces have in both colour schemes.
        const dark_text = get_component_style(settings.popup.STYLE_POPUP, POPUP_BACKGROUND_STYLES) === LIGHT_STYLE
            && !has_style_class(target, 'niro-glass');
        glass.forEach(effect => {
            const ceiling = effect._bms_effect_params?.light_ceiling ?? 1;
            effect.light_ceiling = dark_text ? Math.max(DARK_TEXT_CEILING, ceiling) : ceiling;
        });
    }

    set_liquid_glass(enabled) {
        if (this.liquid_glass === enabled)
            return;

        this.liquid_glass = enabled;
        if (enabled)
            this.surface.target.add_style_class_name(LIQUID_GLASS_STYLE_CLASS);
        else
            this.surface.target.remove_style_class_name(LIQUID_GLASS_STYLE_CLASS);
    }
};
