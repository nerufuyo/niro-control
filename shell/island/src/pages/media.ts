// @ts-nocheck: converted from JavaScript; types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// Now playing: cover on the left; title, artist, scrubber and controls beside it.
// With lyrics on, a wider island with synced lyrics on the right. See docs/product-spec.md, section 5.

import Clutter from 'gi://Clutter';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import St from 'gi://St';

import {vividColorOfFile} from '../colors.js';
import {VERTICAL, onUiScale, px} from '../compat.js';
import {EXPANDED_WIDTH, LARGE_WIDTH, PAGE_HEIGHT} from '../expanded.js';
import * as Format from '../format.js';
import * as Playback from '../playback.js';
import {Art, Bars, Slider, WaveSlider, fence, icon, iconButton, label, ownIcon, restsAt, setButtonIcon, setEnabled, slideBy, smallCover, coverKey} from '../widgets.js';
import {dur, motionMode, motionOn} from '../motion.js';
import {REVEAL_RISE_PX, revealDelays} from '../surfaceMotion.js';
import {LyricsPane} from './lyrics.js';
import {Page} from './page.js';

/** The cover beside the player: as tall as its column. Sizes in CSS pixels (see `px`). */
const ART_SIZE = 80;
/** CSS px the player takes off the page's height without a line to show, and adds with one. */
const PLAYER_SHORTER = 6;
const PLAYER_TALLER = 26;
/** The island widens to this while lyrics are shown. */
const LYRICS_WIDTH = 720;
/** The lyrics fade in over the last this many px the island widens to them (see `uncover`). */
const UNCOVER_FADE = 24;
/** How often the elapsed time and scrubber move while playing. */
const PROGRESS_REFRESH_MS = 250;
/** The music bars' opacity while the song is paused, as on the closed island. */
const PAUSED_BARS_OPACITY = 110;
/** Each piece of the player fades and rises in this long (ms), the first after the island has made room (about the incoming view's own
 * delay, see island.ts FADE_IN_DELAY); a track going leaves a little quicker. */
const REVEAL_MS = 260;
const REVEAL_AFTER_MS = 90;
const RETREAT_MS = 180;

/** Lays its child out as wide as with the lyrics shown, also while laid out ahead behind the narrower
 * player (see `warmUp`): the lines wrap there once, not again in the first frame they show. */
const LyricsWidthLayout = GObject.registerClass(
class LyricsWidthLayout extends Clutter.LayoutManager {
    vfunc_get_preferred_width(container, forHeight) {
        return container.get_first_child().get_preferred_width(forHeight);
    }

    vfunc_get_preferred_height(container, forWidth) {
        return container.get_first_child().get_preferred_height(forWidth);
    }

    vfunc_allocate(container, box) {
        // The page is allocated before its children: its width now is the one it has.
        const page = container.get_parent().get_allocation_box().get_width();
        const wide = box.copy();
        wide.x2 += Math.max(0, px(container.get_parent()?._lyricsWidth ?? LYRICS_WIDTH) - page);
        container.get_first_child().allocate(wide);
    }
});

/** The music page: the player, with lyrics or volume and outputs as its other modes. */
export const MediaPage = GObject.registerClass(
class MediaPage extends Page {
    /** Builds all three layouts up front; only the mode's is shown. */
    _init(daemon, audio, {height}) {
        super._init(daemon, {
            style_class: 'island-page island-media',
            layout_manager: new Clutter.BinLayout(),
            height,
        });
        this.name = 'music';
        /** The height Settings → Size asks for; the player is shorter or taller than it (see `_fit`). */
        this._base = height;
        this._audio = audio;
        /** 'player', 'lyrics' or 'audio' (volume and outputs). */
        this._mode = 'player';
        this._tint = null;
        this._tintPath = null;
        // Each layout has its own copy of these; they update together.
        this._arts = [];
        this._badges = [];
        this._titles = [];
        this._artists = [];
        this._elapsed = [];
        this._remaining = [];
        this._scrubbers = [];
        this._playButtons = [];
        this._transports = [];
        this._muteButtons = [];
        this._volumeSliders = [];
        /** Each layout's pieces in reveal order (cover, title and artist, progress, controls); see `_reveal`. */
        this._pieces = {player: [], lyrics: []};
        /** Whether a track was shown last (a track coming after none reveals; one going leaves, see `_update`), and the retreat under way. */
        this._hadTrack = false;
        this._retreating = false;

        this._player = this._buildPlayer();
        this._lyricsLayout = this._buildLyricsLayout();
        this._audioLayout = this._buildAudioLayout();
        this._empty = this._buildEmpty();
        for (const child of [this._player, this._lyricsLayout, this._audioLayout, this._empty])
            this.add_child(child);
        fence(this);

        this.watch(['nowPlaying', 'lyrics'], () => this._update());
        // Left out of the island, it follows the songs again once it is back.
        this.connect('availability-changed', () => !this.hidden && this._update());
        this.watch(['players'], () => this._syncPlayers());
        // island-daemon forgets it when it restarts (and a shell restarted while open left it on): told again.
        this._daemonHandlers.push(daemon.connect('appeared', (_daemon, name) => {
            if (name === 'media')
                this._syncWatching({again: true});
        }));
        this._audioIds = [
            audio.connect('changed', () => this._updateVolume()),
            audio.connect('outputs-changed', () => this._updateOutputs()),
        ];
        this._update();
        this._updateVolume();
        this._updateOutputs();
        this.connect('destroy', () => this._onDestroy());
    }

    /** A track, playing or paused, unless it is a browser's that is over. */
    get relevant() {
        return Playback.showsClosed(this.daemon.state.nowPlaying);
    }

    /** Lyrics' width: as much wider as the island is (Settings → Size). */
    get _lyricsWidth() {
        return LYRICS_WIDTH + (this.pageHeight > PAGE_HEIGHT ? LARGE_WIDTH - EXPANDED_WIDTH : 0);
    }

    get pageHeight() {
        return super.pageHeight;
    }

    set pageHeight(height) {
        this._base = height;
        this._fit();
    }

    /** The player's height follows whether there is a lyric line to show. */
    _fit() {
        const height = this._shown('player') ? this._base + (this._line.visible ? PLAYER_TALLER : -PLAYER_SHORTER) : this._base;
        if (height === super.pageHeight)
            return;
        super.pageHeight = height;
        this.emit('height-changed');
    }

    /** Settings → Size: the cover as much larger as the page is taller, the lyrics as much wider as the island. */
    onPageHeight(height) {
        this._playerArt?.resize(Math.round(ART_SIZE * this._base / PAGE_HEIGHT / 2) * 2, 16);
        this.emit('width-changed');
    }

    /** Wider only with the lyrics open. */
    get preferredWidth() {
        return this._shown('lyrics') ? px(this._lyricsWidth) : null;
    }

    /** The cover's colour, behind the player and the lyrics. */
    get tint() {
        return this._shown('lyrics') || this._shown('player') ? this._tint : null;
    }

    /** Whether `mode` is on screen (the special modes need a track). */
    _shown(mode) {
        return this._mode === mode && Playback.hasTrack(this.daemon.state.nowPlaying);
    }

    // Building blocks; each layout has its own copy.

    /** Cover art with the playing app's icon on its corner. */
    _art(size, radius) {
        const art = new Art({size, radius});
        art.connect('shown', () => this._syncBadges());
        art.reactive = true;
        art.connect('button-release-event', () => {
            this.daemon.call('media', 'Raise');
            return Clutter.EVENT_STOP;
        });
        this._arts.push(art);

        const badgeIcon = new St.Icon({icon_size: Math.min(22, Math.round(size * 0.3))});
        const badge = new St.Bin({
            style_class: 'island-app-badge',
            child: badgeIcon,
            x_expand: true,
            y_expand: true,
            x_align: Clutter.ActorAlign.END,
            y_align: Clutter.ActorAlign.END,
            visible: false,
        });
        // Sits over the corner, half outside it.
        onUiScale(badge, scale => badge.set_translation(5 * scale, 5 * scale, 0));
        this._badges.push({badge, icon: badgeIcon});

        // The badge expands to reach the corner; kept from spreading to the box, which would then take a
        // share of the row and pull the art and badge apart.
        const box = new St.Widget({
            layout_manager: new Clutter.BinLayout(),
            x_expand: false,
            y_expand: false,
            y_align: Clutter.ActorAlign.CENTER,
        });
        box.add_child(art);
        box.add_child(badge);
        return box;
    }

    /** Title over artist, each cut short with an ellipsis. */
    _texts(titleClass, artistClass) {
        const box = new St.BoxLayout({...VERTICAL, x_expand: true, y_align: Clutter.ActorAlign.CENTER, style_class: 'island-player-texts'});
        const title = label('', titleClass);
        const artist = label('', artistClass);
        for (const text of [title, artist]) {
            text.clutter_text.ellipsize = Pango.EllipsizeMode.END;
            box.add_child(text);
        }
        this._titles.push(title);
        this._artists.push(artist);
        return box;
    }

    /** Elapsed time, scrubber and time left; letting go of the scrubber seeks. */
    _progress({wave = false} = {}) {
        const row = new St.BoxLayout({...wave ? VERTICAL : {}, style_class: 'island-player-progress'});
        const elapsed = label('0:00', 'island-time');
        const remaining = label('\u22120:00', 'island-time island-time-end');
        const scrubber = wave ? new WaveSlider() : new Slider();
        scrubber.connect('released', (_slider, fraction) => {
            const length = this.daemon.state.nowPlaying?.length_us ?? 0;
            if (length > 0)
                this.daemon.call('media', 'SetPosition', Math.round(fraction * length));
        });
        if (wave) {
            elapsed.x_expand = true;
            const times = new St.BoxLayout();
            times.add_child(elapsed);
            times.add_child(remaining);
            row.add_child(scrubber);
            row.add_child(times);
        } else {
            row.add_child(elapsed);
            row.add_child(scrubber);
            row.add_child(remaining);
        }
        this._elapsed.push(elapsed);
        this._remaining.push(remaining);
        this._scrubbers.push(scrubber);
        return row;
    }

    /** Previous, play or pause, and next. */
    _transport() {
        const row = new St.BoxLayout({style_class: 'island-transport', y_align: Clutter.ActorAlign.CENTER});
        const play = iconButton('island-play-symbolic', 'island-button-flat island-play',
            () => this.daemon.call('media', 'PlayPause'), {size: 22, accessibleName: 'Play or pause'});
        const previous = iconButton('island-backward-symbolic', 'island-button-flat',
            () => this.daemon.call('media', 'Previous'), {size: 18, accessibleName: 'Previous'});
        const next = iconButton('island-forward-symbolic', 'island-button-flat',
            () => this.daemon.call('media', 'Next'), {size: 18, accessibleName: 'Next'});
        for (const button of [previous, play, next])
            row.add_child(button);
        this._playButtons.push(play);
        this._transports.push({previous, play, next});
        return row;
    }

    /** A button switching to `mode` and back; while its mode is shown it is lit and its icon fills in. */
    _modeButton(mode, iconName, accessibleName, on) {
        return iconButton(on ? `${iconName}-fill` : iconName, `island-button-flat island-mode-toggle${on ? ' on' : ''}`,
            () => this._toggleMode(mode), {size: 18, accessibleName});
    }

    // Layouts.

    /** The standard view: cover, title and controls with the volume under them, the progress across, and the line sung. */
    _buildPlayer() {
        const player = new St.BoxLayout({...VERTICAL, style_class: 'island-player', x_expand: true, y_expand: true,
            y_align: Clutter.ActorAlign.CENTER});
        const top = new St.BoxLayout({style_class: 'island-player-top'});
        const artBox = this._art(ART_SIZE, 16);
        top.add_child(artBox);
        // The cover itself (`_art` gives it with its badge round it), resized with the page (`onPageHeight`).
        this._playerArt = this._arts[this._arts.length - 1];
        top.add_child(this._texts('island-track-title', 'island-track-subtitle'));

        const side = new St.BoxLayout({...VERTICAL, style_class: 'island-player-side', y_align: Clutter.ActorAlign.CENTER});
        const buttons = new St.BoxLayout({style_class: 'island-player-modes', x_align: Clutter.ActorAlign.END});
        // With more than one player running: switch to the next, shown by its app's icon.
        this._playerIcon = new St.Icon({icon_size: 16});
        this._playerSwitch = new St.Button({style_class: 'island-button island-button-flat island-player-switch', child: this._playerIcon,
            can_focus: true, visible: false});
        this._playerSwitch.connect('clicked', () => {
            if (this._nextPlayer)
                this.daemon.call('media', 'Choose', this._nextPlayer.name);
        });
        buttons.add_child(this._playerSwitch);
        // Lyrics without times have no line to show here: the whole text is a button away.
        this._plainButton = this._modeButton('lyrics', 'island-lyrics', 'Show lyrics', false);
        buttons.add_child(this._plainButton);
        // While paused: put this player away until it plays again (a tab's video that is over).
        this._dismiss = iconButton('island-close-symbolic', 'island-button-flat island-player-dismiss',
            () => this.daemon.call('media', 'Dismiss'), {size: 14, accessibleName: 'Hide until it plays again'});
        this._dismiss.visible = false;
        buttons.add_child(this._dismiss);
        buttons.add_child(this._transport());
        side.add_child(buttons);

        const volume = new St.BoxLayout({style_class: 'island-player-volume'});
        volume.add_child(this._modeButton('audio', 'island-output', 'Volume and output', false));
        volume.add_child(this._volume());
        side.add_child(volume);
        top.add_child(side);
        player.add_child(top);

        const progress = this._progress({wave: true});
        player.add_child(progress);

        this._lineNow = label('', 'island-player-line', {x_align: Clutter.ActorAlign.CENTER});
        this._lineNext = label('', 'island-player-line next', {x_align: Clutter.ActorAlign.CENTER});
        const lines = new St.BoxLayout({...VERTICAL});
        for (const text of [this._lineNow, this._lineNext]) {
            text.clutter_text.ellipsize = Pango.EllipsizeMode.END;
            lines.add_child(text);
        }
        this._line = new St.Button({style_class: 'island-player-lines', child: lines, x_expand: true, can_focus: true,
            visible: false, accessible_name: 'Show all lyrics'});
        this._line.connect('clicked', () => this._toggleMode('lyrics'));
        player.add_child(this._line);
        this._pieces.player = [artBox, top.get_child_at_index(1), progress, side];
        return player;
    }

    /** A volume slider on the default output. */
    _volume() {
        const slider = new Slider({scrollStep: 0.05});
        slider.connect('value-changed', (_slider, value) => {
            // Over 100% (boosted in Settings) the slider stays full: its end leaves the boost be.
            if (value >= 1 && this._audio.volume > 1)
                return;
            this._audio.volume = value;
        });
        this._volumeSliders.push(slider);
        return slider;
    }

    /** The line being sung and the next, for synced lyrics; hidden without them. Again at the next line while playing. */
    _syncLine() {
        const {nowPlaying, lyrics} = this.daemon.state;
        const lines = lyrics?.status === 'synced' && Playback.hasTrack(nowPlaying) ? lyrics.lines ?? [] : [];
        this._line.visible = lines.length > 0;
        this._plainButton.visible = lyrics?.status === 'plain';
        this.cancel('line');
        if (lines.length) {
            const index = Playback.lineIndexAt(lines, Playback.positionMs(nowPlaying));
            this._lineNow.text = lines[index]?.text.trim() || '♪';
            this._lineNext.text = lines.slice(index + 1).find(line => line.text.trim())?.text.trim() ?? '';
            const wait = Playback.isPlaying(nowPlaying) ? Playback.msUntilLine(nowPlaying, lines, index) : null;
            if (wait !== null && this.active)
                this.later('line', wait + 30, () => this._syncLine());
        }
        this._fit();
    }

    /** The player in a column beside the lyrics. */
    _buildLyricsLayout() {
        const layout = new St.BoxLayout({style_class: 'island-lyrics-layout', x_expand: true, y_expand: true});

        const side = new St.BoxLayout({...VERTICAL, style_class: 'island-lyrics-side', y_align: Clutter.ActorAlign.CENTER});
        const top = new St.BoxLayout({style_class: 'island-player-top'});
        const artBox = this._art(64, 12);
        top.add_child(artBox);
        const texts = this._texts('island-side-title', 'island-side-artist');
        this._lyricsBars = new Bars({height: 11});
        this._lyricsBars.x_align = Clutter.ActorAlign.START;
        this._lyricsBars.add_style_class_name('island-side-bars');
        texts.add_child(this._lyricsBars);
        top.add_child(texts);
        side.add_child(top);
        const progress = this._progress();
        side.add_child(progress);

        const controls = new St.BoxLayout({style_class: 'island-lyrics-controls'});
        controls.add_child(this._modeButton('lyrics', 'island-lyrics', 'Hide lyrics', true));
        const transport = this._transport();
        transport.set({x_expand: true, x_align: Clutter.ActorAlign.CENTER});
        controls.add_child(transport);
        controls.add_child(this._modeButton('audio', 'island-output', 'Volume and output', false));
        side.add_child(controls);
        this._pieces.lyrics = [artBox, texts, progress, controls];

        this._lyricsPane = new LyricsPane(this);
        layout.add_child(side);
        layout.add_child(this._lyricsPane);
        const box = new St.Widget({layout_manager: new LyricsWidthLayout(), x_expand: true, y_expand: true, visible: false});
        box.add_child(layout);
        return box;
    }

    /** Volume, then the outputs to choose from. */
    _buildAudioLayout() {
        const layout = new St.BoxLayout({...VERTICAL, style_class: 'island-audio-layout', x_expand: true, y_expand: true, visible: false});

        const volume = new St.BoxLayout({style_class: 'island-volume-row'});
        const mute = iconButton('audio-volume-high-symbolic', 'island-button-flat',
            () => this._audio.toggleMuted(), {size: 18, accessibleName: 'Mute'});
        this._muteButtons.push(mute);
        this._volumeText = label('', 'island-volume-text');
        volume.add_child(mute);
        volume.add_child(this._volume());
        volume.add_child(this._volumeText);
        volume.add_child(this._modeButton('audio', 'island-output', 'Back to the player', true));
        layout.add_child(volume);

        this._outputList = new St.BoxLayout({...VERTICAL, style_class: 'island-output-list'});
        const scroll = new St.ScrollView({
            hscrollbar_policy: St.PolicyType.NEVER,
            // Scrolls with the wheel or touchpad; no scrollbar over the rows.
            vscrollbar_policy: St.PolicyType.EXTERNAL,
            x_expand: true,
            y_expand: true,
        });
        scroll.set_child(this._outputList);
        layout.add_child(scroll);
        return layout;
    }

    /** Shown when no player has a track. */
    _buildEmpty() {
        const box = new St.BoxLayout({
            ...VERTICAL,
            style_class: 'island-empty',
            x_align: Clutter.ActorAlign.CENTER,
            y_align: Clutter.ActorAlign.CENTER,
        });
        box.add_child(new St.Icon({gicon: icon('island-music'), icon_size: 28, style_class: 'island-empty-icon'}));
        box.add_child(label('Nothing playing', 'island-empty-title', {x_align: Clutter.ActorAlign.CENTER}));
        box.add_child(label('Play something in Spotify or on YouTube', 'island-empty-hint', {x_align: Clutter.ActorAlign.CENTER}));
        return box;
    }

    /** The lines show as the island makes room for them: never cut by its edge. */
    uncover(past) {
        const covered = past - this.get_theme_node().get_padding(St.Side.RIGHT);
        this._lyricsPane.opacity = Math.round(255 * Math.min(1, Math.max(0, 1 - covered / px(UNCOVER_FADE))));
    }

    /** Opens `mode`, or goes back to the player if it is open already. */
    _toggleMode(mode) {
        this._mode = this._mode === mode ? 'player' : mode;
        this._syncWatching();
        this._update();
        this._fit();
        this.emit('width-changed');
        this.emit('tint-changed');
    }

    /** Shows the lyrics and the outputs too, out of sight, so opening them costs no frames (see `coolDown`). */
    warmUp() {
        if (!Playback.hasTrack(this.daemon.state.nowPlaying))
            return;
        this._lyricsLayout.show();
        this._audioLayout.show();
    }

    /** Hides again whatever the mode doesn't show. */
    coolDown() {
        this._syncMode();
    }

    /** Shows the layout for the mode; returns whether there is a song. */
    _syncMode() {
        const hasTrack = Playback.hasTrack(this.daemon.state.nowPlaying);
        this._empty.visible = !hasTrack;
        this._player.visible = hasTrack && this._mode === 'player';
        this._lyricsLayout.visible = this._shown('lyrics');
        this._audioLayout.visible = this._shown('audio');
        return hasTrack;
    }

    /** The shown layout's pieces in reveal order (cover, title and artist, progress, controls); null in the volume view. */
    _shownPieces() {
        return this._pieces[this._mode] ?? null;
    }

    /** Brings the pieces in one after another, each rising into place (see surfaceMotion.ts `revealDelays`); all at once with
     * reduced motion, none with it off. `fromCurrent`: a retreat under way is turned round from where each piece is. */
    _reveal({fromCurrent = false} = {}) {
        const pieces = this._shownPieces();
        if (!pieces || !this.active)
            return;
        const mode = motionMode();
        const delays = revealDelays(pieces.length, {reduced: mode !== 'full'});
        const rise = px(REVEAL_RISE_PX);
        pieces.forEach((piece, i) => {
            piece.remove_transition('opacity');
            if (mode === 'off') {
                piece.opacity = 255;
                slideBy(piece, 'y', 0, 0);
                return;
            }
            const from = fromCurrent ? piece.translation_y : rise;
            if (!fromCurrent)
                piece.opacity = 0;
            const delay = dur(REVEAL_AFTER_MS + delays[i]);
            piece.ease({opacity: 255, delay, duration: dur(REVEAL_MS), mode: Clutter.AnimationMode.EASE_OUT_QUAD});
            slideBy(piece, 'y', from, 0, {delay, duration: dur(REVEAL_MS + 80)});
        });
    }

    /** The track is gone while the page shows it: its pieces leave in the reverse order (controls first, cover last), each from
     * wherever its own reveal had got to, and only then does the empty page show. False when there is nothing to animate. */
    _retreat() {
        const pieces = this._shownPieces();
        const mode = motionMode();
        if (!pieces || !this.active || !this.mapped || mode === 'off')
            return false;
        if (this._retreating)
            return true;
        this._retreating = true;
        const delays = revealDelays(pieces.length, {reduced: mode !== 'full'});
        const rise = px(REVEAL_RISE_PX);
        pieces.forEach((piece, i) => {
            const delay = dur(delays[pieces.length - 1 - i]);
            piece.remove_transition('opacity');
            piece.ease({opacity: 0, delay, duration: dur(RETREAT_MS), mode: Clutter.AnimationMode.EASE_IN_QUAD});
            slideBy(piece, 'y', piece.translation_y, rise, {delay, duration: dur(RETREAT_MS)});
        });
        this.later('retreat', dur(delays[delays.length - 1] + RETREAT_MS) + 30, () => this._finishRetreat());
        return true;
    }

    /** The pieces have left: the pieces are put back whole (out of sight) and the empty page shows, fading in. */
    _finishRetreat() {
        this.cancel('retreat');
        this._retreating = false;
        this._hadTrack = false;
        this._update();
        for (const piece of Object.values(this._pieces).flat()) {
            piece.remove_transition('opacity');
            piece.opacity = 255;
            slideBy(piece, 'y', 0, 0);
        }
        if (this._empty.visible && motionOn()) {
            this._empty.opacity = 0;
            this._empty.ease({opacity: 255, duration: dur(220), mode: Clutter.AnimationMode.EASE_OUT_QUAD});
        }
    }

    /** Fills every layout from `nowPlaying`. */
    _update() {
        // Left out in Settings: no covers loaded or tinted for a page that can't be shown.
        if (this.hidden)
            return;
        const {nowPlaying} = this.daemon.state;
        if (!Playback.hasTrack(nowPlaying) && this._hadTrack && this._retreat())
            return;
        // A track back while it was leaving: turned round from where it is, not restarted from nothing.
        const resumed = this._retreating && Playback.hasTrack(nowPlaying);
        if (resumed) {
            this.cancel('retreat');
            this._retreating = false;
        }
        const hadTrack = this._hadTrack;
        if (!this._syncMode()) {
            this._fit();
            this._hadTrack = false;
            return;
        }
        this._hadTrack = true;
        if (!hadTrack || resumed)
            this._reveal({fromCurrent: resumed});
        // A new song changes the layouts not shown too: they are laid out ahead (see `Page.markCold`).
        const track = [nowPlaying.title, nowPlaying.artist, nowPlaying.album, nowPlaying.identity, nowPlaying.art_path].join('\u001f');
        if (track !== this._track) {
            this._track = track;
            this.markCold({force: true});
        }

        const [playerTitle, sideTitle] = this._titles;
        const [playerArtist, sideArtist] = this._artists;
        playerTitle.text = sideTitle.text = nowPlaying.title;
        playerArtist.text = nowPlaying.artist || nowPlaying.identity;
        sideArtist.text = nowPlaying.artist || nowPlaying.identity;
        for (const art of this._arts)
            art.setPath(nowPlaying.art_path);
        this._updateTint(nowPlaying.art_path);

        const playIcon = nowPlaying.status === 'Playing' ? 'island-pause-symbolic' : 'island-play-symbolic';
        this._dismiss.visible = nowPlaying.status !== 'Playing';
        for (const button of this._playButtons)
            setButtonIcon(button, playIcon);
        // Dimmed where the player can't (no next song, a stream that can't pause).
        for (const {previous, play, next} of this._transports) {
            setEnabled(previous, nowPlaying.can_go_previous);
            setEnabled(play, nowPlaying.can_play_pause);
            setEnabled(next, nowPlaying.can_go_next);
        }

        this._syncBadges();

        for (const scrubber of this._scrubbers)
            scrubber.reactive = nowPlaying.can_seek && nowPlaying.length_us > 0;
        this._lyricsPane.update();
        this._syncLine();
        this._syncBars();
        this._tickProgress();
    }

    /** The switch to the next running player, after the one shown; hidden with only one. */
    _syncPlayers() {
        const players = this.daemon.state.players ?? [];
        const index = players.findIndex(player => player.active);
        this._nextPlayer = players.length > 1 ? players[(index + 1) % players.length] : null;
        this._playerSwitch.visible = Boolean(this._nextPlayer);
        if (!this._nextPlayer)
            return;
        this._playerIcon.gicon = Playback.playerApp(this._nextPlayer)?.get_icon() ?? icon('island-music');
        this._playerSwitch.accessible_name = `Switch to ${this._nextPlayer.identity}`;
    }

    /** Which app plays it, unless the cover already is that app's logo. */
    _syncBadges() {
        const nowPlaying = this.daemon.state.nowPlaying;
        const appIcon = nowPlaying ? Playback.playerApp(nowPlaying)?.get_icon() ?? null : null;
        for (const {badge, icon: badgeIcon} of this._badges) {
            badgeIcon.gicon = appIcon;
            badge.visible = Boolean(appIcon) && !this._arts[0].showsIcon;
        }
    }

    /** Mute icon, slider and percentage, from the default output. */
    _updateVolume() {
        const audio = this._audio;
        for (const button of this._muteButtons)
            setButtonIcon(button, audio.iconName);
        for (const slider of this._volumeSliders)
            slider.value = audio.muted ? 0 : audio.volume;
        this._volumeText.text = audio.muted ? 'Muted' : `${Math.round(audio.volume * 100)}%`;
    }

    /** One row per output, the current one checked; a click switches to it. */
    _updateOutputs() {
        const audio = this._audio;
        const outputs = audio.outputs;
        // The mixer reports more than the rows show (its state); they are built again only when theirs differ.
        const key = JSON.stringify(outputs.map(({id, name, detail, active}) => [id, name, detail, active]));
        if (key === this._outputsKey)
            return;
        this._outputsKey = key;
        this._outputList.destroy_all_children();
        for (const output of outputs) {
            const row = new St.BoxLayout({style_class: 'island-output-row', x_expand: true, x_align: Clutter.ActorAlign.FILL});
            row.add_child(new St.Icon({gicon: output.gicon ? ownIcon(output.gicon) : icon('audio-speakers-symbolic'), fallback_icon_name: 'audio-speakers-symbolic', icon_size: 18, y_align: Clutter.ActorAlign.CENTER}));
            const texts = new St.BoxLayout({...VERTICAL, x_expand: true, y_align: Clutter.ActorAlign.CENTER});
            texts.add_child(label(output.name, 'island-output-name'));
            if (output.detail)
                texts.add_child(label(output.detail, 'island-output-detail'));
            row.add_child(texts);
            // The current output is marked with a check.
            const check = new St.Icon({gicon: icon('island-check-symbolic'), icon_size: 14, opacity: output.active ? 255 : 0, y_align: Clutter.ActorAlign.CENTER});
            row.add_child(check);

            const button = new St.Button({
                style_class: `island-output-button${output.active ? ' active' : ''}`,
                child: row,
                x_expand: true,
                x_align: Clutter.ActorAlign.FILL,
                can_focus: true,
            });
            button.connect('clicked', () => audio.activate(output.id));
            this._outputList.add_child(button);
        }
        if (!this._outputList.mapped)
            this.markCold({force: true});
    }

    /** Takes the lyrics' tint from the cover at `path`, once per cover. */
    _updateTint(path) {
        // A player may write the next song's cover under the same name: its time tells them apart.
        const key = coverKey(path);
        if (key === this._tintPath)
            return;
        this._tintPath = key;
        // From the small copy the art shows: the cover itself may be big.
        smallCover(path).then(cover => {
            if (key !== this._tintPath || this._destroyed)
                return;
            this._tint = vividColorOfFile(cover ?? path);
            if (this.tint)
                this.emit('tint-changed');
        });
    }

    /** Moves the times and scrubbers, and again shortly while playing on an open page. */
    _tickProgress() {
        const {nowPlaying} = this.daemon.state;
        if (!Playback.hasTrack(nowPlaying))
            return;
        const position = Playback.positionMs(nowPlaying);
        const length = Playback.lengthMs(nowPlaying);
        const elapsed = Format.duration(position);
        // A minus sign, not a hyphen.
        const remaining = length > 0 ? `\u2212${Format.duration(length - position)}` : '';
        this._elapsed.forEach(text => (text.text = elapsed));
        this._remaining.forEach(text => (text.text = remaining));
        for (const scrubber of this._scrubbers)
            scrubber.value = length > 0 ? position / length : 0;

        if (this.active && Playback.isPlaying(nowPlaying))
            this.later('progress', PROGRESS_REFRESH_MS, () => this._tickProgress());
    }

    /** The bars by the title dance while the song plays and the page is open. */
    _syncBars() {
        const playing = Playback.isPlaying(this.daemon.state.nowPlaying);
        this._lyricsBars.playing = this.active && playing;
        const opacity = playing ? 255 : PAUSED_BARS_OPACITY;
        if (!restsAt(this._lyricsBars, 'opacity', opacity))
            this._lyricsBars.ease({opacity, duration: dur(200)});
    }

    /** Starts the bars, the clock and the lyrics' scrolling. */
    onActivate() {
        this._syncWatching();
        this._syncBars();
        this._tickProgress();
        this._lyricsPane.follow();
        this._syncLine();
        if (Playback.hasTrack(this.daemon.state.nowPlaying))
            this._reveal();
    }

    /** Stops the bars and leaves the audio view. */
    onDeactivate() {
        this._lyricsBars.playing = false;
        // Away mid-retreat: the empty page is what it finds when it is back.
        if (this._retreating)
            this._finishRetreat();
        // Reopening the island starts on the player, not a sub-view.
        if (this._mode === 'audio')
            this._toggleMode('audio');
        this._syncWatching();
    }

    /** Has island-daemon read the player every second while the position shows (see Media1.SetWatching); never
     * while closed, so a closed island costs nothing. `again` tells island-daemon even if unchanged. */
    _syncWatching({again = false} = {}) {
        const watching = this.active && this._mode !== 'audio' && !this._destroyed;
        if (watching === Boolean(this._watching) && !again)
            return;
        this._watching = watching;
        // An island-daemon from before SetWatching only keeps the old timing.
        this.daemon.attemptQuietly('media', 'SetWatching', watching);
    }

    /** Stops listening to the audio outputs, and island-daemon reading the player. */
    _onDestroy() {
        this._audioIds.forEach(id => this._audio.disconnect(id));
        if (this._watching)
            this.daemon.attemptQuietly('media', 'SetWatching', false);
    }
});
