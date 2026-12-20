// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// The Meeting page: a live transcript of a call (you, and what the computer plays), answers to the questions the
// others ask, a diagram when one explains it better, and the notes once it ends. See `Meeting1` in
// docs/island-dbus-api.md.

import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import St from 'gi://St';

import {VERTICAL, px} from '../compat.js';
import * as Format from '../format.js';
import {NO_MEETING, duration, fitText, layoutDiagram, notesText} from '../meetingRules.js';
import {aiSettings} from '../voice.js';
import {icon, label} from '../widgets.js';
import {Page} from './page.js';

/** The lines kept in the list: the transcript is longer, and kept whole by island-daemon. */
const LIST_LINES = 30;
const DIAGRAM_HEIGHT = 58;
const COPIED_MS = 1500;

/** The stage each phase shows. */
const STAGE = {idle: 'idle', failed: 'idle', recording: 'live', writing: 'writing', done: 'done'};

/** A label that wraps to the room it has. */
function wrapped(text, styleClass, props = {}) {
    const item = label(text, styleClass, {x_expand: true, y_align: Clutter.ActorAlign.START, ...props});
    item.clutter_text.set({line_wrap: true, line_wrap_mode: Pango.WrapMode.WORD_CHAR, ellipsize: Pango.EllipsizeMode.NONE});
    return item;
}

/** A scrolling column, no scrollbar over its text; `follow` keeps it at its end as it grows. */
function column(styleClass, {follow = false} = {}) {
    const list = new St.BoxLayout({...VERTICAL, style_class: styleClass, x_expand: true});
    const scroll = new St.ScrollView({
        style_class: 'island-task-scroll',
        hscrollbar_policy: St.PolicyType.NEVER,
        vscrollbar_policy: St.PolicyType.EXTERNAL,
        x_expand: true,
        y_expand: true,
    });
    scroll.set_child(list);
    if (follow) {
        const adjustment = scroll.vadjustment;
        adjustment.connect('notify::upper', () => (adjustment.value = adjustment.upper - adjustment.page_size));
    }
    return {list, scroll};
}

/** A small flat button with words; `toggle` makes it a switch (its `checked` shows). */
function textButton(text, onClick, {toggle = false} = {}) {
    const button = new St.Button({style_class: 'island-button-flat island-meeting-button', label: text, can_focus: true,
        toggle_mode: toggle, y_align: Clutter.ActorAlign.CENTER});
    button.connect('clicked', () => onClick(button));
    return button;
}

export const MeetingPage = GObject.registerClass(
class MeetingPage extends Page {
    /** `height` is the expanded island's page height. */
    _init(daemon, settings, {height}) {
        super._init(daemon, {style_class: 'island-page island-meeting', layout_manager: new Clutter.BinLayout(), height});
        this.name = 'meeting';
        this._settings = settings;
        this._meeting = NO_MEETING;
        /** Questions the others ask are answered by themselves from the next meeting on, until turned off. */
        this._auto = true;
        this._unseen = false;
        this._signature = '';
        this._copiedTimer = 0;
        this._diagram = null;
        this._stages = {idle: this._buildIdle(), live: this._buildLive(), writing: this._buildWriting(), done: this._buildDone()};
        for (const stage of Object.values(this._stages))
            this.add_child(stage);
        this.connect('destroy', () => this._copiedTimer && GLib.source_remove(this._copiedTimer));
        this.watch(['meeting'], () => this._update());
        this._update();
    }

    get relevant() {
        return ['recording', 'writing'].includes(this._meeting.phase);
    }

    get hasNews() {
        return this._unseen;
    }

    onActivate() {
        this._unseen = false;
        this.emit('news-changed');
        this._tick();
    }

    // Before a meeting: what it does, and the button.
    _buildIdle() {
        const stage = new St.BoxLayout({...VERTICAL, style_class: 'island-empty', x_expand: true, y_expand: true,
            x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
        stage.add_child(new St.Icon({gicon: icon('island-meeting'), icon_size: 24, style_class: 'island-empty-icon', x_align: Clutter.ActorAlign.CENTER}));
        this._idleTitle = label('Meeting notes', 'island-empty-title', {x_align: Clutter.ActorAlign.CENTER});
        this._idleHint = label('', 'island-empty-hint', {x_align: Clutter.ActorAlign.CENTER});
        this._idleHint.clutter_text.set({line_wrap: true, line_wrap_mode: Pango.WrapMode.WORD_CHAR, ellipsize: Pango.EllipsizeMode.NONE,
            line_alignment: Pango.Alignment.CENTER});
        const start = new St.Button({style_class: 'island-start-pill', can_focus: true, accessible_name: 'Start the meeting notes',
            child: label('Start', 'island-start-pill-label'), x_align: Clutter.ActorAlign.CENTER});
        start.connect('clicked', () => this._start());
        stage.add_child(this._idleTitle);
        stage.add_child(this._idleHint);
        stage.add_child(start);
        return stage;
    }

    // Under way: the time and the buttons over the transcript and the answer.
    _buildLive() {
        const stage = new St.BoxLayout({...VERTICAL, style_class: 'island-meeting-stage', x_expand: true, y_expand: true});
        const head = new St.BoxLayout({style_class: 'island-meeting-head'});
        head.add_child(new St.Widget({style_class: 'island-meeting-dot', y_align: Clutter.ActorAlign.CENTER}));
        this._time = label('0:00', 'island-meeting-time');
        head.add_child(this._time);
        head.add_child(new St.Widget({x_expand: true}));
        this._autoButton = textButton('Auto answer', button => this._setAuto(button.checked), {toggle: true});
        head.add_child(this._autoButton);
        head.add_child(textButton('Answer now', () => this.daemon.call('meeting', 'Ask', '')));
        const stop = new St.Button({style_class: 'island-button-flat island-meeting-stop', label: 'End', can_focus: true,
            accessible_name: 'End the meeting and write the notes', y_align: Clutter.ActorAlign.CENTER});
        stop.connect('clicked', () => this.daemon.call('meeting', 'Stop'));
        head.add_child(stop);
        stage.add_child(head);

        const body = new St.BoxLayout({style_class: 'island-meeting-body', x_expand: true, y_expand: true});
        const lines = column('island-meeting-lines', {follow: true});
        this._lines = lines.list;
        body.add_child(lines.scroll);
        body.add_child(this._buildCard());
        stage.add_child(body);
        return stage;
    }

    // The answer: the question over its words, and a diagram when it came with one.
    _buildCard() {
        const card = new St.BoxLayout({...VERTICAL, style_class: 'island-meeting-card', x_expand: true, y_expand: true});
        this._question = label('', 'island-meeting-question');
        this._question.clutter_text.ellipsize = Pango.EllipsizeMode.END;
        card.add_child(this._question);
        const answer = column('island-meeting-answer-list');
        this._answer = wrapped('', 'island-meeting-answer');
        answer.list.add_child(this._answer);
        card.add_child(answer.scroll);
        this._canvas = new St.DrawingArea({x_expand: true, visible: false});
        this._canvas.connect('repaint', area => this._paintDiagram(area));
        card.add_child(this._canvas);
        return card;
    }

    _buildWriting() {
        const stage = new St.BoxLayout({...VERTICAL, style_class: 'island-empty', x_expand: true, y_expand: true,
            x_align: Clutter.ActorAlign.CENTER, y_align: Clutter.ActorAlign.CENTER});
        stage.add_child(label('Writing the notes…', 'island-empty-title', {x_align: Clutter.ActorAlign.CENTER}));
        stage.add_child(label('The meeting stays on this computer', 'island-empty-hint', {x_align: Clutter.ActorAlign.CENTER}));
        return stage;
    }

    // After it: the notes in two columns, and what to do with them.
    _buildDone() {
        const stage = new St.BoxLayout({...VERTICAL, style_class: 'island-meeting-stage', x_expand: true, y_expand: true});
        const head = new St.BoxLayout({style_class: 'island-meeting-head'});
        this._doneTitle = label('Notes', 'island-empty-title');
        head.add_child(this._doneTitle);
        head.add_child(new St.Widget({x_expand: true}));
        this._copyEmail = textButton('Copy email', () => this._copy(this._meeting.notes?.email, this._copyEmail, 'Copy email'));
        this._copyNotes = textButton('Copy notes', () => this._copy(notesText(this._meeting.notes), this._copyNotes, 'Copy notes'));
        head.add_child(this._copyEmail);
        head.add_child(this._copyNotes);
        head.add_child(textButton('Close', () => this.daemon.call('meeting', 'Dismiss')));
        stage.add_child(head);
        const body = new St.BoxLayout({style_class: 'island-meeting-body', x_expand: true, y_expand: true});
        const summary = column('island-meeting-notes');
        const todo = column('island-meeting-notes');
        this._summary = summary.list;
        this._todo = todo.list;
        body.add_child(summary.scroll);
        body.add_child(todo.scroll);
        stage.add_child(body);
        return stage;
    }

    _start() {
        const settings = this._settings;
        const context = {...aiSettings(settings), whisper_model: settings.get_string('voice-speech-model'),
            language: settings.get_string('voice-language')};
        this.daemon.call('meeting', 'Start', JSON.stringify(context), this._auto);
    }

    _setAuto(on) {
        this._auto = on;
        this.daemon.call('meeting', 'SetAuto', on);
    }

    /** Puts `text` on the clipboard; `button` says so for a moment. */
    _copy(text, button, again) {
        if (!text)
            return;
        St.Clipboard.get_default().set_text(St.ClipboardType.CLIPBOARD, text);
        button.label = 'Copied';
        if (this._copiedTimer)
            GLib.source_remove(this._copiedTimer);
        this._copiedTimer = GLib.timeout_add(GLib.PRIORITY_DEFAULT, COPIED_MS, () => {
            this._copiedTimer = 0;
            button.label = again;
            return GLib.SOURCE_REMOVE;
        });
    }

    /** The time under way, each second while it is shown. */
    _tick() {
        const {phase, started_ms: started} = this._meeting;
        if (phase !== 'recording' || !this.active)
            return;
        this._time.text = duration(Format.nowMs() - started);
        this.later('tick', 1000, () => this._tick());
    }

    _update() {
        const meeting = this.daemon.state.meeting ?? NO_MEETING;
        this._meeting = meeting;
        const stage = STAGE[meeting.phase] ?? 'idle';
        for (const [name, actor] of Object.entries(this._stages))
            actor.visible = name === stage;
        if (stage === 'idle')
            this._updateIdle(meeting);
        else if (stage === 'live')
            this._updateLive(meeting);
        else if (stage === 'done')
            this._updateDone(meeting);
        // Something new (an answer, the notes) while it is not on show: its tab shows a dot.
        const signature = `${meeting.phase}|${meeting.reply?.status}|${meeting.reply?.question}`;
        if (signature !== this._signature) {
            const news = meeting.phase === 'done' || meeting.reply?.status === 'done';
            this._signature = signature;
            if (news && !this.active) {
                this._unseen = true;
                this.emit('news-changed');
            }
        }
        if (meeting.phase === 'recording')
            this._tick();
    }

    _updateIdle(meeting) {
        const failed = meeting.phase === 'failed';
        this._idleTitle.text = failed ? meeting.error : 'Meeting notes';
        this._idleHint.text = failed ? meeting.hint
            : 'Hears you and what the computer plays. Your AI sees the transcript to answer the others’ questions and to write the notes.';
        this._idleHint.visible = Boolean(this._idleHint.text);
    }

    _updateLive(meeting) {
        this._autoButton.checked = meeting.auto;
        this._auto = meeting.auto;
        this._time.text = duration(Format.nowMs() - meeting.started_ms);
        this._lines.destroy_all_children();
        if (!meeting.lines.length) {
            this._lines.add_child(wrapped(meeting.hint || 'Listening…', 'island-meeting-question'));
        }
        for (const {who, text} of meeting.lines.slice(-LIST_LINES)) {
            const row = new St.BoxLayout({style_class: 'island-meeting-line', x_expand: true});
            row.add_child(label(who === 'me' ? 'Me' : 'Them', `island-meeting-tag island-meeting-tag-${who}`, {y_align: Clutter.ActorAlign.START}));
            row.add_child(wrapped(text, 'island-meeting-text'));
            this._lines.add_child(row);
        }
        const {reply} = meeting;
        this._question.text = reply?.question ?? '';
        this._answer.text = !reply ? 'Questions the others ask are answered here.'
            : reply.status === 'thinking' ? 'Thinking…' : reply.say;
        this._diagram = reply?.status === 'done' ? reply.diagram : null;
        this._canvas.visible = Boolean(this._diagram);
        this._canvas.height = px(DIAGRAM_HEIGHT);
        this._canvas.queue_repaint();
    }

    _updateDone(meeting) {
        const {notes} = meeting;
        this._doneTitle.text = notes ? 'Notes' : meeting.error || 'No notes';
        this._copyEmail.visible = Boolean(notes?.email);
        this._copyNotes.visible = Boolean(notes);
        this._summary.destroy_all_children();
        this._todo.destroy_all_children();
        if (!notes) {
            this._summary.add_child(wrapped(meeting.hint, 'island-meeting-answer'));
            return;
        }
        this._summary.add_child(label('Summary', 'island-meeting-section'));
        this._summary.add_child(wrapped(notes.summary, 'island-meeting-answer'));
        for (const [title, items] of [['Decisions', notes.decisions], ['Action items', notes.actions]]) {
            if (!items.length)
                continue;
            this._todo.add_child(label(title, 'island-meeting-section'));
            for (const item of items)
                this._todo.add_child(wrapped(`• ${item}`, 'island-meeting-answer'));
        }
    }

    /** The diagram in boxes and arrows, in the card's colours. */
    _paintDiagram(area) {
        const cr = area.get_context();
        try {
            const [width, height] = area.get_surface_size();
            const plan = layoutDiagram(this._diagram, width, height, px(1));
            const size = px(10);
            cr.selectFontFace('Sans', 0, 0);
            cr.setFontSize(size);
            cr.setLineWidth(px(1.2));
            for (const {x1, y1, x2, y2, label: text} of plan.arrows) {
                cr.setSourceRGBA(1, 1, 1, 0.55);
                cr.moveTo(x1, y1);
                cr.lineTo(x2, y2);
                cr.stroke();
                // The head: two short strokes back from the end.
                const angle = Math.atan2(y2 - y1, x2 - x1);
                for (const turn of [-0.45, 0.45]) {
                    cr.moveTo(x2, y2);
                    cr.lineTo(x2 - px(5) * Math.cos(angle + turn), y2 - px(5) * Math.sin(angle + turn));
                    cr.stroke();
                }
                const room = Math.abs(x2 - x1);
                if (text && cr.textExtents(text).width <= room) {
                    cr.setSourceRGBA(1, 1, 1, 0.5);
                    cr.moveTo((x1 + x2) / 2 - cr.textExtents(text).width / 2, Math.min(y1, y2) - px(2));
                    cr.showText(text);
                }
            }
            for (const node of plan.nodes) {
                const radius = Math.min(px(5), node.h / 2);
                cr.newSubPath();
                cr.arc(node.x + node.w - radius, node.y + radius, radius, -Math.PI / 2, 0);
                cr.arc(node.x + node.w - radius, node.y + node.h - radius, radius, 0, Math.PI / 2);
                cr.arc(node.x + radius, node.y + node.h - radius, radius, Math.PI / 2, Math.PI);
                cr.arc(node.x + radius, node.y + radius, radius, Math.PI, 3 * Math.PI / 2);
                cr.closePath();
                cr.setSourceRGBA(1, 1, 1, 0.14);
                cr.fillPreserve();
                cr.setSourceRGBA(1, 1, 1, 0.4);
                cr.stroke();
                cr.setSourceRGBA(1, 1, 1, 0.95);
                const shown = fitText(node.label, node.w - px(8), s => cr.textExtents(s).width);
                const {width: textWidth, height: textHeight} = cr.textExtents(shown);
                cr.moveTo(node.x + (node.w - textWidth) / 2, node.y + (node.h + textHeight) / 2);
                cr.showText(shown);
            }
        } finally {
            cr.$dispose();
        }
    }
});
