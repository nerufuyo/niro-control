// Run: GSETTINGS_BACKEND=memory GSETTINGS_SCHEMA_DIR=<blur schemas> gjs -m tests/gjs/blurPipeline.test.js
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import {blurRadius, LIQUID, setBlurRadius} from '../../shell/island/build/src/blurPipeline.js';

const root = new Gio.Settings({schema_id: 'org.gnome.shell.extensions.blur-my-shell'});
const before = blurRadius(root);
if (before !== 30) throw new Error(`default radius should be 30, got ${before}`);
if (!setBlurRadius(root, 12)) throw new Error('setBlurRadius found no blur effect');
if (blurRadius(root) !== 12) throw new Error(`radius should be 12, got ${blurRadius(root)}`);
// the clear glass blurs less, also when the dictionary was saved by a version whose recipe was another
const effects = () => root.get_value('pipelines').deep_unpack()[LIQUID].effects.deep_unpack().map(e => e.deep_unpack());
const old = root.get_value('pipelines').deep_unpack();
old[LIQUID] = {name: old[LIQUID].name, effects: new GLib.Variant('av', [new GLib.Variant('a{sv}', {type: new GLib.Variant('s', 'noise'), id: new GLib.Variant('s', 'x'), params: new GLib.Variant('a{sv}', {})})])};
root.set_value('pipelines', new GLib.Variant('a{sa{sv}}', old));
setBlurRadius(root, 60);
const [glass, ...more] = effects(), {blur_radius: radius, light_ceiling: ceiling} = glass.params.deep_unpack();
if (more.length || glass.type.deep_unpack() !== 'refraction' || radius.deep_unpack() !== 24 || ceiling?.deep_unpack() !== 0.45) throw new Error('the clear glass is not the new recipe at 0.4 of the strength');
const light = root.get_value('pipelines').deep_unpack().pipeline_default_light.effects.deep_unpack().length;
if (light !== 2) throw new Error('other pipelines must stay as they were');
print('blurPipeline: ok');
