// @ts-nocheck: actors and GObject classes, as the island is
// SPDX-License-Identifier: GPL-3.0-or-later

// Widgets on the desktop, between the wallpaper and the windows: the time and the weather, the month and what comes next, how the computer
// does, and the music. All one size (desktopWidgetRules.ts), on the island's glass. A press opens the island's page about it, a drag takes it to
// another place, a right click goes to its settings; each has its switch (`widget-…`). What changes by itself is read only while it can be seen.
// shortcut: on the main display only, as the corners of the screen; and none while desktop icons are on, whose window lies over them.

import Atk from 'gi://Atk';
import Clutter from 'gi://Clutter';
import Gio from 'gi://Gio';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Meta from 'gi://Meta';
import Pango from 'gi://Pango';
import Soup from 'gi://Soup?version=3.0';
import St from 'gi://St';

import {InjectionManager} from 'resource:///org/gnome/shell/extensions/extension.js';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {WorkspaceAnimationController} from 'resource:///org/gnome/shell/ui/workspaceAnimation.js';

import {HEIGHT, WIDTH, arrange, cornerOf, drop, inTheWay, nearest, skyIcon} from './desktopWidgetRules.js';
import {VERTICAL, eventActor, onUiScale, px, uiScale} from './compat.js';
import {cpuLoad, cpuTimes, memInfo, memUsed} from './cornerRules.js';
import * as Format from './format.js';
import {GlassBackdrop} from './glass.js';
import {dur} from './motion.js';
import {extensionSettings} from './niroSync.js';
import {monthPicture} from './pages/calendar.js';
import {Meter, heatShare} from './pages/system.js';
import * as Playback from './playback.js';
import {celsius, findCpuTempPath, readText} from './sensors.js';
import {openPanel} from './shared/panel.js';
import {Battery} from './systemControls.js';
import * as Theme from './theme.js';
import {watchClock} from './wallClock.js';
import {forecastUrl, geocodeUrl, parsePlace, sky} from './weather.js';
import {Art, iconButton, label, setButtonIcon, setEnabled} from './widgets.js';

/** What is inside a widget: 16 px from its edges. */
const INSIDE = HEIGHT - 32;
const TICK_S = 2;
/** Every so many ticks: the disk and what comes next. */
const SLOW_TICKS = 15;
const WEEK_DAYS = 7;
const WEATHER_MS = 30 * 60 * 1000;
const RETRY_MS = 5 * 60 * 1000;
/** `page` is the island's that a press opens. */
const WIDGETS = [
    {key: 'clock', name: 'Clock', page: 'focus'},
    {key: 'calendar', name: 'Calendar', page: 'calendar'},
    {key: 'system', name: 'System', page: 'system'},
    {key: 'music', name: 'Music', page: 'music'},
];
const CENTER = Clutter.ActorAlign.CENTER, START = Clutter.ActorAlign.START;

const row = props => new St.BoxLayout({x_expand: true, y_expand: true, ...props});
const column = props => row({...VERTICAL, ...props});
const line = (style, props = {}) => {
    const text = label('', style, props);
    text.clutter_text.ellipsize = Pango.EllipsizeMode.END;
    return text;
};

/** Half a widget: a line, a large value with something small beside it, a line. */
function half(beside) {
    const box = column({y_align: CENTER, visible: false}), middle = new St.BoxLayout({x_align: CENTER, style_class: 'island-desk-middle'});
    const [above, below] = [0, 1].map(() => line('island-desk-note', {x_align: CENTER})), value = label('', 'island-desk-large', {y_align: CENTER});
    for (const part of beside instanceof St.Icon ? [beside, value] : [value, beside])
        middle.add_child(part);
    for (const part of [above, middle, below])
        box.add_child(part);
    return {box, above, value, beside, below};
}

/** One widget: the glass, and `content` on it. */
const DesktopWidget = GObject.registerClass({
    Signals: {'pressed': {}, 'asked': {}, 'dropped': {}},
}, class DesktopWidget extends St.Widget {
    _init(name, content) {
        super._init({style_class: 'island-desk', layout_manager: new Clutter.BinLayout(), reactive: true, track_hover: true, visible: false,
            accessible_name: name, accessible_role: Atk.Role.PUSH_BUTTON});
        this._glass = new GlassBackdrop({desktop: true});
        this._face = new St.Bin({style_class: 'island-desk-face', child: content, x_expand: true, y_expand: true});
        this.add_child(this._glass);
        this.add_child(this._face);
        /** The button or finger down on it (`slot` tells fingers apart): where that was, whether it moved, and its grab. */
        this._held = null;
        this.connect('event', (_widget, event) => this._onEvent(event));
        this.connect('destroy', () => this._letGo());
        onUiScale(this, scale => {
            this.set_size(WIDTH * scale, HEIGHT * scale);
            this.restyle();
        });
    }

    /** In the island's look as it is now (theme.ts). */
    restyle() {
        const [r, g, b, a] = Theme.fill();
        this._face.style = `background-color: rgba(${[r, g, b].map(c => Math.round(c * 255)).join(', ')}, ${a});`;
        this._glass.look = Theme.blur();
        this._placeGlass();
    }

    /** (`fixed_x`: where it goes; `x` says the old place until Clutter has laid it out.) */
    _placeGlass() {
        const [width, height, radius] = [px(WIDTH), px(HEIGHT), px(28)];
        if (Theme.blur())
            this._glass.place({stageX: this.fixed_x, stageY: this.fixed_y, width, height, left: 0, right: width, radius, crown: radius, reach: px(12), open: 0});
    }

    /** Its corner to `x`, `y` of the stage; with `glide` it slides there, its glass already as it is at the end. */
    moveTo(x, y, glide = false) {
        this.translation_x += this.fixed_x - x;
        this.translation_y += this.fixed_y - y;
        this.set_position(x, y);
        this._placeGlass();
        this.ease({translation_x: 0, translation_y: 0, duration: glide ? dur(250) : 0, mode: Clutter.AnimationMode.EASE_OUT_QUAD});
    }

    _onEvent(event) {
        const type = event.type(), T = Clutter.EventType, slot = event.get_event_sequence()?.get_slot();
        if (type === T.BUTTON_PRESS || type === T.TOUCH_BEGIN) {
            // (a button on it takes its own)
            const button = type === T.TOUCH_BEGIN ? Clutter.BUTTON_PRIMARY : event.get_button();
            if (this._held || eventActor(event) !== this || button === Clutter.BUTTON_MIDDLE)
                return Clutter.EVENT_PROPAGATE;
            const [x, y] = event.get_coords();
            if (button === Clutter.BUTTON_SECONDARY)
                this.emit('asked');
            else
                this._held = {slot, x, y, fromX: this.x, fromY: this.y, moved: false, grab: global.stage.grab(this)};
            return Clutter.EVENT_STOP;
        }
        if (!this._held || this._held.slot !== slot)
            return Clutter.EVENT_PROPAGATE;
        if (type === T.MOTION || type === T.TOUCH_UPDATE) {
            const [x, y] = event.get_coords(), {_held: held} = this;
            if (!held.moved && Math.hypot(x - held.x, y - held.y) > St.Settings.get().drag_threshold) {
                held.moved = true;
                this.get_parent().set_child_above_sibling(this, null);
            }
            if (held.moved)
                this.moveTo(held.fromX + x - held.x, held.fromY + y - held.y);
            return Clutter.EVENT_STOP;
        }
        if (![T.BUTTON_RELEASE, T.TOUCH_END, T.TOUCH_CANCEL].includes(type))
            return Clutter.EVENT_PROPAGATE;
        const {moved} = this._held;
        this._letGo();
        this.emit(moved || type === T.TOUCH_CANCEL ? 'dropped' : 'pressed');
        return Clutter.EVENT_STOP;
    }

    _letGo() {
        this._held?.grab.dismiss();
        this._held = null;
    }
});

export class DesktopWidgets {
    /** `calendar` is the island's page, `isPrivate()` whether what is written must stay out of sight (the screen is shared). */
    constructor(settings, daemon, {calendar, isPrivate, onPress}) {
        this._settings = settings;
        this._daemon = daemon;
        this._calendar = calendar;
        this._isPrivate = isPrivate;
        /** Where each stands now, by its name; and what the island takes (`leaveRoom`). */
        this._at = {};
        this._island = {width: 0, height: 0};
        // Mutter keeps a background group under every window. Not in the wallpaper's own: the glass copies that, and would copy itself.
        this._group = new Meta.BackgroundGroup({name: 'niroWidgets'});
        global.window_group.insert_child_above(this._group, Main.layoutManager._backgroundGroup);
        this._group.connect('destroy', () => this._stop());
        this._widgets = new Map(WIDGETS.map(({key, name, page}) => {
            const widget = new DesktopWidget(name, this[`_${key}Widget`]());
            widget.connect('pressed', () => onPress(page));
            widget.connect('asked', () => openPanel('island', 'widget'));
            widget.connect('dropped', () => this._drop(key));
            this._group.add_child(widget);
            return [key, widget];
        }));

        this._tempPath = findCpuTempPath();
        this._battery = new Battery();
        this._dock = extensionSettings('dock@niro.local', 'org.gnome.shell.extensions.dock');
        this._dock?.connectObject('changed', () => this._place(true), this);
        this._soup = new Soup.Session({timeout: 6});
        this._cancellable = new Gio.Cancellable();
        this._changed = WIDGETS.map(({key}) => settings.connect(`changed::widget-${key}`, () => this._start()));
        this._changed.push(settings.connect('changed::widget-places', () => this._place(true)), settings.connect('changed::weather-city', () => this._syncWeather()));
        daemon.connectObject('changed', (_daemon, key) => key === 'nowPlaying' ? this._syncMusic() : ['events', 'reminders'].includes(key) && this._syncCalendar(), this);
        Main.layoutManager.connectObject('monitors-changed', () => this._start(), this);
        global.display.connectObject('workareas-changed', () => this._start(), this);
        // The overview takes the desktop away at once: back from it, they fade in.
        Main.overview.connectObject('hidden', () => {
            this._group.opacity = 0;
            this._group.ease({opacity: 255, duration: dur(150), mode: Clutter.AnimationMode.EASE_OUT_QUAD});
        }, this);
        // Between workspaces GNOME slides copies of the wallpaper and the windows: a copy of the widgets goes along on each.
        const layer = this._group;
        this._injections = new InjectionManager();
        this._injections.overrideMethod(WorkspaceAnimationController.prototype, '_prepareWorkspaceSwitch', prepare => function (...args) {
            const under = this._switchData, {index, x, y} = Main.layoutManager.primaryMonitor ?? {};
            prepare.apply(this, args);
            const shown = !under && layer.visible && this._switchData?.monitors.find(monitor => monitor.index === index);
            for (const {_background: wallpaper} of shown ? shown._workspaceGroups : [])
                wallpaper?.add_child(new Clutter.Clone({source: layer, x: -x, y: -y}));
        });
        this._unwatchClock = watchClock(() => this._syncClock());
        onUiScale(this._group, () => this._start());
    }

    // What is on each.

    _clockWidget() {
        this._now = half(label('', 'island-desk-title', {y_align: CENTER}));
        this._sky = half(new St.Icon({icon_size: 28, y_align: CENTER}));
        const content = row();
        content.layout_manager.homogeneous = true;
        content.add_child(this._now.box);
        content.add_child(this._sky.box);
        this._now.box.show();
        return content;
    }

    _calendarWidget() {
        const content = row({style_class: 'island-desk-parts'});
        this._next = column({style_class: 'island-desk-list'});
        this._month = new St.Bin({y_align: Clutter.ActorAlign.END});
        content.add_child(this._next);
        content.add_child(this._month);
        return content;
    }

    _systemWidget() {
        const layout = new Clutter.GridLayout({column_homogeneous: true, row_homogeneous: true});
        const content = new St.Widget({layout_manager: layout, x_expand: true, y_expand: true});
        onUiScale(content, scale => (layout.column_spacing = layout.row_spacing = 16 * scale));
        this._readings = Object.fromEntries(['Processor', 'Memory', 'Storage', 'Battery'].map((name, i) => {
            const box = column({y_align: CENTER, style_class: 'island-desk-list'}), title = line('island-desk-note', {x_align: START});
            const value = label('–', 'island-sys-value', {x_align: START}), meter = new Meter();
            title.text = name;
            for (const part of [title, value, meter])
                box.add_child(part);
            layout.attach(box, i % 2, Math.floor(i / 2), 1, 1);
            return [name, {title, value, meter}];
        }));
        return content;
    }

    _musicWidget() {
        const content = row({style_class: 'island-desk-parts'}), text = column(), buttons = new St.BoxLayout({style_class: 'island-desk-buttons', x_align: CENTER});
        const button = (glyph, name, method, size = 18) => iconButton(glyph, 'island-button-flat', () => this._daemon.call('media', method), {size, accessibleName: name});
        this._music = {
            art: new Art({size: INSIDE, radius: 12}),
            title: line('island-desk-title', {x_align: START}),
            artist: line('island-desk-note', {x_align: START, y_expand: true, y_align: START}),
            previous: button('island-backward-symbolic', 'Previous', 'Previous'),
            play: button('island-play-symbolic', 'Play or pause', 'PlayPause', 22),
            next: button('island-forward-symbolic', 'Next', 'Next'),
        };
        const {art, title, artist, previous, play, next} = this._music;
        for (const part of [previous, play, next])
            buttons.add_child(part);
        for (const part of [title, artist, buttons])
            text.add_child(part);
        content.add_child(art);
        content.add_child(text);
        return content;
    }

    // Where they stand.

    /** Puts out the widgets that are switched on, fills them, and reads on as time goes. */
    _start() {
        this._stopTimer();
        this._place();
        this._cpu = null;
        this._ticks = 0;
        if (!Object.keys(this._at).length)
            return;
        this._syncClock();
        this._syncMusic();
        this._tick();
        this._timer = GLib.timeout_add_seconds(GLib.PRIORITY_DEFAULT, TICK_S, () => {
            this._tick();
            return GLib.SOURCE_CONTINUE;
        });
    }

    /** The main display less what a panel or a dock keeps of it, in stage pixels. Niro's dock keeps nothing while it hides, but comes back over what is there. */
    _area() {
        const {primaryIndex, primaryMonitor} = Main.layoutManager;
        if (!primaryMonitor)
            return {x: 0, y: 0, width: 0, height: 0};
        const {x, y, width, height} = Main.layoutManager.getWorkAreaForMonitor(primaryIndex), dock = key => this._dock?.get_int(key);
        const room = this._dock?.get_boolean('auto-hide') ? px(dock('icon-size') + 2 * dock('dock-padding') + 12) : 0, at = dock('dock-style') === 1 ? 0 : dock('dock-position');
        const across = at === 1 || at === 2 ? room : 0, down = room - across;   // (1 the left, 2 the right, 3 the top, 0 the bottom, where the Windows 11 look always is)
        return {x: at === 1 ? x + room : x, y: at === 3 ? y + room : y, width: width - across, height: height - down};
    }

    _place(glide = false) {
        const area = this._area(), screen = {width: area.width / uiScale(), height: area.height / uiScale()};
        this._at = arrange([...this._widgets.keys()].filter(key => this._settings.get_boolean(`widget-${key}`)), this._settings.get_value('widget-places').recursiveUnpack(), screen);
        for (const [key, widget] of this._widgets) {
            widget.visible = Boolean(this._at[key]);
            if (!widget.visible)
                continue;
            const {x, y} = cornerOf(this._at[key], screen);
            widget.moveTo(Math.round(area.x + px(x)), Math.round(area.y + px(y)), glide);
        }
        this._fit();
    }

    /** The island takes `width` × `height` stage pixels from the top middle of the main display (0: it is on another one). */
    leaveRoom(width, height) {
        this._island = {width: width / uiScale(), height: height / uiScale()};
        this._fit();
    }

    /** What stands where the island is open fades out, and comes back as it closes. */
    _fit() {
        const {x, y, width} = Main.layoutManager.primaryMonitor ?? {x: 0, y: 0, width: 0}, scale = uiScale();
        for (const widget of this._widgets.values()) {
            const free = !inTheWay({x: (widget.fixed_x - x) / scale, y: (widget.fixed_y - y) / scale}, this._island, width / scale);
            if (free !== widget.reactive) {
                widget.reactive = free;
                widget.ease({opacity: free ? 255 : 0, duration: dur(150), mode: Clutter.AnimationMode.EASE_OUT_QUAD});
            }
        }
    }

    _drop(key) {
        const area = this._area(), widget = this._widgets.get(key), scale = uiScale(), kept = this._settings.get_value('widget-places').recursiveUnpack();
        const place = nearest({x: (widget.fixed_x - area.x) / scale, y: (widget.fixed_y - area.y) / scale}, {width: area.width / scale, height: area.height / scale});
        this._settings.set_value('widget-places', new GLib.Variant('a{s(ii)}', {...kept, ...drop(key, place, this._at)}));
        // Also with nothing to keep: dropped where it came from, it goes back into line.
        this._place(true);
    }

    /** Whether any of it shows: the desktop is on screen, and no window alone covers it. */
    _seen(key) {
        const widget = this._widgets.get(key);
        return widget.mapped && !global.get_window_actors().some(({visible, meta_window: window}) => {
            const {x, y, width, height} = visible && window ? window.get_frame_rect() : {};
            return x <= widget.x && y <= widget.y && x + width >= widget.x + widget.width && y + height >= widget.y + widget.height;
        });
    }

    // What they say.

    _tick() {
        this._group.visible = !global.get_window_actors().some(({meta_window: window}) => window?.window_type === Meta.WindowType.DESKTOP);
        if (this._seen('system'))
            this._syncSystem();
        this._syncWeather();
        if (this._ticks++ % SLOW_TICKS)
            return;
        this._syncCalendar();
        this._syncStorage();
    }

    /** What others may not read goes while the screen is shared. */
    sync() {
        this._syncCalendar();
    }

    restyle() {
        this._widgets.forEach(widget => widget.restyle());
    }

    _syncClock() {
        const now = GLib.DateTime.new_now_local(), {time, meridiem} = Format.clockParts(now);
        this._now.above.text = now.format('%A');
        this._now.value.text = time;
        this._now.beside.text = meridiem;
        this._now.beside.visible = Boolean(meridiem);
        this._now.below.text = now.format('%-d %B');
        this._syncCalendar();
    }

    _syncCalendar() {
        if (!this._widgets.get('calendar').visible)
            return;
        const now = GLib.DateTime.new_now_local(), today = now.format('%F'), hidden = this._isPrivate();
        const next = hidden ? [] : this._calendar.upcoming(WEEK_DAYS, 2).map(({title, at}) => [title, Format.whenShort(at)]);
        const said = JSON.stringify([today, hidden, next]);
        if (said === this._said)
            return;
        this._said = said;
        if (today !== this._today) {
            this._today = today;
            this._month.child?.destroy();
            this._month.child = monthPicture(INSIDE - 16);
        }
        this._next.destroy_all_children();
        const add = (text, style) => {
            const words = line(style, {x_align: START});
            words.text = text;
            this._next.add_child(words);
            return words.clutter_text;
        };
        add(now.format('%OB %Y'), 'island-desk-note');
        for (const [title, when] of next) {
            add(title, 'island-desk-item');
            add(when, 'island-desk-note');
        }
        if (!next.length)   // (wider than the room beside the month: on two lines)
            Object.assign(add(hidden ? 'Hidden while sharing' : 'Nothing this week', 'island-desk-item'), {ellipsize: Pango.EllipsizeMode.NONE, line_wrap: true});
    }

    _read(name, text, share) {
        const {value, meter} = this._readings[name];
        value.text = text;
        meter.share = share;
    }

    _syncSystem() {
        const percent = share => `${Math.round(share * 100)}%`;
        const cpu = cpuTimes(readText('/proc/stat')), load = cpuLoad(this._cpu, cpu), memory = memInfo(readText('/proc/meminfo'));
        this._cpu = cpu;
        if (load !== null)
            this._read('Processor', percent(load), load);
        if (memory.MemTotal)
            this._read('Memory', percent(memUsed(memory) / memory.MemTotal), memUsed(memory) / memory.MemTotal);
        // The fourth is the battery, or how warm the processor is where there is none.
        const {available, percent: charge} = this._battery, heat = available ? null : this._tempPath && celsius(this._tempPath);
        this._readings.Battery.title.text = available || !heat ? 'Battery' : 'Temperature';
        this._read('Battery', available ? `${Math.round(charge)}%` : heat ? `${Math.round(heat)}°` : 'None', available ? charge / 100 : heat ? heatShare(heat) : 0);
    }

    /** How full the disk with the user's files is. */
    _syncStorage() {
        Gio.File.new_for_path(GLib.get_home_dir()).query_filesystem_info_async('filesystem::size,filesystem::free', GLib.PRIORITY_LOW, this._cancellable, (file, result) => {
            try {
                const info = file.query_filesystem_info_finish(result), size = info.get_attribute_uint64('filesystem::size');
                const used = size ? 1 - info.get_attribute_uint64('filesystem::free') / size : 0;
                this._read('Storage', `${Math.round(used * 100)}%`, used);
            } catch (e) {
                if (!this._cancellable.is_cancelled())
                    console.warn(`Island: could not read how full the disk is: ${e.message}`);
            }
        });
    }

    _syncMusic() {
        const playing = this._daemon.state.nowPlaying, has = Playback.showsClosed(playing), {art, title, artist, previous, play, next} = this._music;
        title.text = has ? playing.title : 'Nothing playing';
        artist.text = has ? playing.artist || playing.identity : '';
        art.setPath(has ? playing.art_path : '');
        setButtonIcon(play, Playback.isPlaying(playing) ? 'island-pause-symbolic' : 'island-play-symbolic');
        setEnabled(previous, has && playing.can_go_previous);
        setEnabled(play, has && playing.can_play_pause);
        setEnabled(next, has && playing.can_go_next);
    }

    _get(url) {
        return new Promise((resolve, reject) => {
            const message = Soup.Message.new('GET', url);
            this._soup.send_and_read_async(message, GLib.PRIORITY_DEFAULT, this._cancellable, (session, result) => {
                try {
                    const bytes = session.send_and_read_finish(result);
                    if (message.get_status() !== Soup.Status.OK)
                        throw new Error(`HTTP ${message.get_status()}`);
                    resolve(JSON.parse(new TextDecoder().decode(bytes.get_data())));
                } catch (e) {
                    reject(e);
                }
            });
        });
    }

    /** Only with a city typed in, and only while the widget can be seen: its name goes to Open-Meteo, nothing else does (weather.ts). */
    async _syncWeather() {
        const city = this._settings.get_string('weather-city').trim(), now = Date.now(), {box, above, value, beside, below} = this._sky;
        if (city !== this._city) {
            this._city = city;
            this._spot = null;
            this._askedAt = this._toldAt = 0;
        }
        // Hours old (no network since), it says nothing.
        box.visible = Boolean(city) && now - this._toldAt < 4 * WEATHER_MS;
        if (!city || now - this._toldAt < WEATHER_MS || now - this._askedAt < RETRY_MS || !this._seen('clock'))
            return;
        this._askedAt = now;
        try {
            const place = this._spot ?? parsePlace(await this._get(geocodeUrl(city)));
            const {current} = place ? await this._get(forecastUrl(place, 1)) : {};
            if (city !== this._city)
                return;
            this._spot = place;
            this._toldAt = now;
            above.text = place?.name ?? city;
            value.text = place ? `${Math.round(current.temperature_2m)}°` : '';
            beside.visible = Boolean(place);
            beside.icon_name = place ? skyIcon(current.weather_code, current.is_day !== 0) : '';
            below.text = place ? sky(current.weather_code).replace(/^./, first => first.toUpperCase()) : 'No such city';
            box.show();
        } catch (e) {
            if (!this._cancellable.is_cancelled())
                console.warn(`Island: no weather: ${e.message}`);
        }
    }

    _stopTimer() {
        if (this._timer)
            GLib.source_remove(this._timer);
        this._timer = 0;
    }

    /** The actors are gone, or go now: nothing runs on for them. */
    _stop() {
        this._stopTimer();
        this._cancellable?.cancel();
        this._unwatchClock?.();
        this._injections?.clear();
        this._changed?.forEach(id => this._settings.disconnect(id));
        this._changed = null;
        for (const object of [this._daemon, this._dock, Main.layoutManager, Main.overview, global.display])
            object?.disconnectObject(this);
        this._battery?.destroy();
        this._battery = null;
    }

    destroy() {
        this._group.destroy();
    }
}
