// @ts-nocheck: GTK / libadwaita are untyped here
// Start here: what is where, the few choices worth making first, and what can wait. Opened by itself once, after the first login with Niro
// (the Island does it), and always the first name in the list at the left. The choices are the settings' own rows, so nothing has to be saved.
import Adw from 'gi://Adw?version=1';
import Gtk from 'gi://Gtk?version=4.0';

import {page} from './pages.js';

export function startPage(model, ctx) {
    const body = new Gtk.Box({orientation: Gtk.Orientation.VERTICAL, spacing: 18});
    const group = (title, rows) => { const g = new Adw.PreferencesGroup({title}); rows.forEach(r => g.add(r)); body.append(g); };
    const setting = (id, title) => { const row = model.row(model.item(id)); if (title) row.set_title(title); return row; };
    const fact = (title, subtitle) => new Adw.ActionRow({title, subtitle});
    const link = (title, subtitle, go) => {
        const row = new Adw.ActionRow({title, subtitle, activatable: true});
        row.add_suffix(new Gtk.Image({icon_name: 'go-next-symbolic'}));
        row.connect('activated', go);
        return row;
    };

    const island = fact('Island', ''), opens = model.binding(model.item('island.open-on'));
    const say = () => island.set_subtitle(`At the top, in the middle: music, alerts, your day, files and quick controls. ${opens?.read() === 'click' ? 'Click' : 'Point at'} it to open it`);
    say(); opens?.subscribe(say);
    group('What is where', [island,
        link('Corners of the screen', 'AI plans, your next event, network, processor and the date. Click one there for more; choose here which are shown', () => ctx.group('Island', 'Corners of the screen')),
        fact('Dock', 'Your apps and what is open. Right-click one for more')]);
    group('Keys to know', [setting('niro.search-shortcut', 'Search'), setting('island.voice-shortcut'), setting('niro.snip-shortcut', 'Screenshot'), setting('emoji.emoji-keybind', 'Emoji')]);
    group('Make it yours', [setting('niro.theme-schedule'), setting('niro.accent'), setting('island.open-on', 'The Island opens when you'), setting('island.island-shape', 'Shape of the Island'), setting('dock.dock-position', 'Place of the Dock')]);
    group('When you want more', [
        link('Sign in to your AI', 'To ask Niro things and to see how full each plan is', () => ctx.go('ai')),
        setting('island.niro-device-page'),
        link('Profiles', 'The whole desktop in one click: Everyday, Deep Work, Creative or Gaming', () => ctx.go('profiles')),
        link('Updates', 'Install a new version from here, or let it happen by itself', () => ctx.go('about'))]);
    return {widget: page(body)};
}
