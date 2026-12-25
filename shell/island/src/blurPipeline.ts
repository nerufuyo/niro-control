// @ts-nocheck: GLib variants are untyped here
// Blur's strength lives in its `pipelines` setting (its recipes, each a list of effects), not in the old `sigma` key.
import GLib from 'gi://GLib';

/** The two recipes Niro switches between: plain frosted, and clear glass with light on its edges. */
export const FROSTED = 'pipeline_default', LIQUID = 'pipeline_liquid_glass';
// Clear glass shows what is behind it softened, not smeared: this much of the frosted blur.
const LIQUID_BLUR = 0.4;

const typeOf = effect => effect.type.deep_unpack();
const isBlur = effect => typeOf(effect).includes('blur');

/** `pipeline` with `key` set on its first effect that `match` picks, or null when it has none. */
function withParam(pipeline, match, key, value) {
    const effects = pipeline.effects.deep_unpack().map(effect => effect.deep_unpack());
    const effect = effects.find(match);
    if (!effect)
        return null;
    effect.params = new GLib.Variant('a{sv}', {...effect.params.deep_unpack(), [key]: value});
    return {...pipeline, effects: new GLib.Variant('av', effects.map(e => new GLib.Variant('a{sv}', e)))};
}

/** Sets the blur of both recipes from one strength; `root` is Blur's own settings (the root schema). */
export function setBlurRadius(root, strength: number) {
    const now = root.get_value('pipelines'), pipelines = now.deep_unpack();
    const radius = Math.max(0, Math.round(strength));
    const frosted = withParam(pipelines[FROSTED], isBlur, 'unscaled_radius', GLib.Variant.new_int32(radius));
    if (!frosted)
        return false;
    // from the schema each time: a dictionary saved by an older version has the older recipe
    const liquid = withParam(root.get_default_value('pipelines').deep_unpack()[LIQUID], effect => typeOf(effect) === 'refraction', 'blur_radius', GLib.Variant.new_double(radius * LIQUID_BLUR));
    const next = new GLib.Variant('a{sa{sv}}', {...pipelines, [FROSTED]: frosted, [LIQUID]: liquid});
    if (!next.equal(now))
        root.set_value('pipelines', next);
    return true;
}

/** The radius now set on the default pipeline's blur, or null. */
export function blurRadius(root) {
    const blur = root.get_value('pipelines').deep_unpack()[FROSTED].effects.deep_unpack().map(effect => effect.deep_unpack()).find(isBlur);
    return blur ? blur.params.deep_unpack().unscaled_radius.deep_unpack() : null;
}
