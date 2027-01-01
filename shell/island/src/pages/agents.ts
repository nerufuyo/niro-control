// @ts-nocheck: actors and GObject classes, as the other pages are
// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright (C) 2026 zickrian

// Orca's agents at work, a card each: its AI's mark on a tile, its name over its project and the tool it is using, and at the end how
// long it has been at it over "Working" or "Needs you", those that wait for you first. Cards sit as the Devices page's do. The tab
// shows only while one is at work. island-daemon reads them only while this page is not left out in Settings, more often while it is open.

import Clutter from 'gi://Clutter';
import GObject from 'gi://GObject';
import Pango from 'gi://Pango';
import St from 'gi://St';

import {VERTICAL} from '../compat.js';
import * as Format from '../format.js';
import {icon, label} from '../widgets.js';
import {CardGrid, PAGE_TOP, isDense} from './devices.js';
import {Page} from './page.js';
import {LOGOS} from './usage.js';

const TICK_MS = 1000;

/** "mcp__github__create_issue" as "create issue"; "Bash" as it is. */
const toolName = tool => tool.split('__').at(-1).replaceAll('_', ' ');

const AgentCard = GObject.registerClass(
class AgentCard extends St.BoxLayout {
    _init() {
        super._init({style_class: 'island-device-card island-agent-card', accessible_role: 'list-item'});
        const tile = new St.Bin({style_class: 'island-device-tile', y_align: Clutter.ActorAlign.CENTER});
        this._icon = new St.Icon({style_class: 'island-device-icon'});
        tile.set_child(this._icon);
        const column = params => new St.BoxLayout({...VERTICAL, style_class: 'island-device-texts', y_align: Clutter.ActorAlign.CENTER, ...params});
        const texts = column({x_expand: true}), end = column({});
        this._name = label('', 'island-device-name');
        this._about = label('', 'island-device-connected island-agent-about');
        for (const each of [this._name, this._about]) {
            each.clutter_text.ellipsize = Pango.EllipsizeMode.END;
            texts.add_child(each);
        }
        this._time = label('', 'island-device-level', {x_align: Clutter.ActorAlign.END});
        const status = new St.BoxLayout({style_class: 'island-device-status', x_align: Clutter.ActorAlign.END});
        status.add_child(new St.Widget({style_class: 'island-device-dot', y_align: Clutter.ActorAlign.CENTER}));
        this._status = label('', 'island-device-connected');
        status.add_child(this._status);
        end.add_child(this._time);
        end.add_child(status);
        for (const child of [tile, texts, end])
            this.add_child(child);
    }

    /** Shows `agent` (Orca1's `{name, project, agent, waiting, tool, since_ms}`) as it is now. */
    update(agent) {
        this._agent = agent;
        this._icon.gicon = icon(LOGOS[agent.agent] ?? 'island-terminal-symbolic');
        this._name.text = agent.name;
        this._about.text = [agent.project, !agent.waiting && agent.tool && `using ${toolName(agent.tool)}`].filter(Boolean).join(' · ');
        this._status.text = agent.waiting ? 'Needs you' : 'Working';
        if (agent.waiting)
            this.add_style_class_name('waiting');
        else
            this.remove_style_class_name('waiting');
        this.tick();
    }

    /** The time it has been at it (or waiting), now. */
    tick() {
        const {name, since_ms: since} = this._agent;
        this._time.text = since ? Format.duration(Date.now() - since) : '';
        this.accessible_name = [name, this._about.text, this._status.text, this._time.text].filter(Boolean).join(', ');
    }
});

export const AgentsPage = GObject.registerClass(
class AgentsPage extends Page {
    /** `height` is the expanded island's page height. */
    _init(daemon, {height}) {
        super._init(daemon, {
            style_class: 'island-page island-agents-page',
            layout_manager: new Clutter.BoxLayout({orientation: Clutter.Orientation.VERTICAL}),
            height,
        });
        this.name = 'agents';
        /** Cards by the agent's id, in the order island-daemon lists them. */
        this._cards = new Map();
        this._layout = new CardGrid(height - PAGE_TOP);
        this._grid = new St.Viewport({layout_manager: this._layout});
        const scroll = new St.ScrollView({
            style_class: 'island-devices-scroll',
            hscrollbar_policy: St.PolicyType.NEVER,
            vscrollbar_policy: St.PolicyType.EXTERNAL,
            x_expand: true,
            y_expand: true,
        });
        scroll.set_child(this._grid);
        this.add_child(scroll);
        this.watch(['orcaAgents'], () => this._update());
        this._update();
    }

    onPageHeight(height) {
        this._layout.height = height - PAGE_TOP;
    }

    get available() {
        return !this.hidden && this._cards.size > 0;
    }

    get relevant() {
        return this.available;
    }

    onActivate() {
        this.look();
        this._tick();
    }

    onDeactivate() {
        this.look();
    }

    /** Tells island-daemon whether the agents are shown, and whether on this page now. */
    look() {
        this.daemon.attemptQuietly('orca', 'SetWatching', !this.hidden, this.active && !this.hidden);
    }

    _tick() {
        this._cards.forEach(card => card.tick());
        this.later('tick', TICK_MS, () => this._tick());
    }

    _update() {
        const agents = this.daemon.state.orcaAgents ?? [];
        const had = this._cards.size > 0;
        const ids = new Set(agents.map(({id}) => id));
        for (const [id, card] of this._cards) {
            if (!ids.has(id)) {
                card.destroy();
                this._cards.delete(id);
            }
        }
        agents.forEach((agent, index) => {
            let card = this._cards.get(agent.id);
            if (!card) {
                card = new AgentCard();
                this._cards.set(agent.id, card);
                this._grid.insert_child_at_index(card, index);
            } else if (this._grid.get_child_at_index(index) !== card) {
                this._grid.set_child_at_index(card, index);
            }
            card.update(agent);
        });
        if (isDense(agents.length))
            this._grid.add_style_class_name('island-devices-dense');
        else
            this._grid.remove_style_class_name('island-devices-dense');
        this._layout.layout_changed();
        if ((this._cards.size > 0) !== had)
            this.emit('availability-changed');
    }
});
