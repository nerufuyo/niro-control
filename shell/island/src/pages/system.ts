// @ts-nocheck: converted from JavaScript; types are added file by file
// SPDX-License-Identifier: GPL-3.0-or-later
// System page (local addition): CPU, memory, swap, temperature and network speed, read from /proc and /sys once a
// second while the page is open.

import Clutter from 'gi://Clutter';
import GLib from 'gi://GLib';
import GObject from 'gi://GObject';
import St from 'gi://St';

import {VERTICAL} from '../compat.js';
import {celsius, findCpuTempPath, findGpu, readText} from '../sensors.js';
import {label} from '../widgets.js';
import {Page} from './page.js';

const TICK_MS = 1000;

function formatSpeed(bytesPerSecond) {
    if (bytesPerSecond >= 1048576)
        return `${(bytesPerSecond / 1048576).toFixed(1)} MB/s`;
    if (bytesPerSecond >= 1024)
        return `${Math.round(bytesPerSecond / 1024)} KB/s`;
    return `${Math.round(bytesPerSecond)} B/s`;
}

// A bar filled to `share` (0..1) of its width.
const Meter = GObject.registerClass(class Meter extends St.Widget {
    _init() {
        super._init({style_class: 'island-sys-track', x_expand: true});
        this._share = 0;
        this._fill = new St.Widget({style_class: 'island-sys-fill'});
        this.add_child(this._fill);
    }

    get share() {
        return this._share;
    }

    set share(share) {
        share = Math.max(0, Math.min(1, share));
        if (Math.abs(share - this._share) < 0.004)
            return;
        this._share = share;
        this.queue_relayout();
    }

    vfunc_allocate(box) {
        this.set_allocation(box);
        const [width, height] = box.get_size();
        const fill = new Clutter.ActorBox();
        fill.set_origin(0, 0);
        fill.set_size(this._share > 0 ? Math.max(height, Math.round(width * this._share)) : 0, height);
        this._fill.allocate(fill);
    }
});

/** One card: its name, its reading big, a bar and a line of detail under it. */
function makeCard(name) {
    const box = new St.BoxLayout({...VERTICAL, style_class: 'island-sys-card', x_expand: true, y_expand: true});
    box.add_child(label(name, 'island-sys-name', {x_align: Clutter.ActorAlign.START}));
    const value = label('–', 'island-sys-value');
    const unit = label('', 'island-sys-unit', {y_align: Clutter.ActorAlign.END});
    // What the card has to spare goes round the reading, so the first and last lines stand as far from its edges.
    const reading = new St.BoxLayout({x_align: Clutter.ActorAlign.START, y_expand: true, y_align: Clutter.ActorAlign.CENTER});
    reading.add_child(value);
    reading.add_child(unit);
    box.add_child(reading);
    const meter = new Meter();
    box.add_child(meter);
    const detail = label('', 'island-sys-detail', {x_align: Clutter.ActorAlign.START});
    box.add_child(detail);
    return {box, value, unit, meter, detail};
}

function show(cell, number, unit = '') {
    cell.value.text = String(number);
    cell.unit.text = unit;
}

/** One direction of the network: an arrow and its name, and the speed. */
function makeFlow(arrow, name) {
    const box = new St.BoxLayout({style_class: 'island-sys-flow', x_expand: true});
    box.add_child(label(arrow, 'island-sys-arrow', {y_align: Clutter.ActorAlign.CENTER}));
    const text = new St.BoxLayout({...VERTICAL, y_align: Clutter.ActorAlign.CENTER, x_expand: true});
    text.add_child(label(name, 'island-sys-name', {x_align: Clutter.ActorAlign.START}));
    const value = label('–', 'island-sys-speed', {x_align: Clutter.ActorAlign.START});
    text.add_child(value);
    box.add_child(text);
    return {box, value};
}

/** The page's own height, in CSS pixels: the cards and the network under them. */
export const SYSTEM_HEIGHT = 176;

export const SystemPage = GObject.registerClass(
class SystemPage extends Page {
    _init(daemon, {height}) {
        super._init(daemon, {
            style_class: 'island-page island-sys',
            layout_manager: new Clutter.BoxLayout({orientation: Clutter.Orientation.VERTICAL}),
            height: Math.max(height, SYSTEM_HEIGHT),
        });
        this.name = 'system';
        this._cpuPrev = null;
        this._netPrev = null;
        this._tempPath = findCpuTempPath();
        this._gpu = findGpu();
        this._threads = GLib.get_num_processors?.() ?? 0;

        // Five equal cards over one strip for the network.
        const layout = new Clutter.GridLayout({column_homogeneous: true, column_spacing: 8, row_spacing: 8});
        const grid = new St.Widget({layout_manager: layout, x_expand: true, y_expand: true});
        this._cells = {cpu: makeCard('CPU'), mem: makeCard('Memory'), swap: makeCard('Swap'), temp: makeCard('Temperature'), gpu: makeCard('GPU')};
        ['cpu', 'mem', 'swap', 'temp', 'gpu'].forEach((key, column) => layout.attach(this._cells[key].box, column, 0, 1, 1));
        this._flows = {down: makeFlow('↓', 'Download'), up: makeFlow('↑', 'Upload')};
        const network = new St.BoxLayout({style_class: 'island-sys-network', x_expand: true});
        network.add_child(this._flows.down.box);
        network.add_child(new St.Widget({style_class: 'island-sys-divider', y_expand: true}));
        network.add_child(this._flows.up.box);
        layout.attach(network, 0, 1, 5, 1);
        this.add_child(grid);
        this._sample();
    }

    onActivate() {
        this._tick();
    }

    onDeactivate() {
        this.cancel('tick');
    }

    _tick() {
        this._sample();
        this.later('tick', TICK_MS, () => this._tick());
    }

    _sample() {
        this._sampleCpu();
        this._sampleMemory();
        this._sampleTemp();
        this._sampleGpu();
        this._sampleNet();
    }

    _sampleCpu() {
        const line = readText('/proc/stat').split('\n', 1)[0].trim().split(/\s+/).slice(1).map(Number);
        if (line.length < 5)
            return;
        const idle = line[3] + (line[4] ?? 0);
        const total = line.reduce((a, b) => a + b, 0);
        if (this._cpuPrev) {
            const dTotal = total - this._cpuPrev.total;
            const dIdle = idle - this._cpuPrev.idle;
            if (dTotal > 0) {
                const usage = 1 - dIdle / dTotal;
                show(this._cells.cpu, Math.round(usage * 100), '%');
                this._cells.cpu.meter.share = usage;
                this._cells.cpu.detail.text = this._threads ? `${this._threads} threads` : 'Processor';
            }
        }
        this._cpuPrev = {total, idle};
    }

    _sampleMemory() {
        const info = {};
        for (const row of readText('/proc/meminfo').split('\n')) {
            const m = row.match(/^(\w+):\s+(\d+)/);
            if (m)
                info[m[1]] = Number(m[2]);
        }
        if (info.MemTotal) {
            const used = info.MemTotal - (info.MemAvailable ?? info.MemFree);
            show(this._cells.mem, (used / 1048576).toFixed(1), 'GB');
            this._cells.mem.detail.text = `of ${(info.MemTotal / 1048576).toFixed(0)} GB`;
            this._cells.mem.meter.share = used / info.MemTotal;
        }
        if (info.SwapTotal) {
            const used = info.SwapTotal - info.SwapFree;
            show(this._cells.swap, (used / 1048576).toFixed(1), 'GB');
            this._cells.swap.detail.text = `of ${(info.SwapTotal / 1048576).toFixed(0)} GB`;
            this._cells.swap.meter.share = used / info.SwapTotal;
        } else {
            show(this._cells.swap, 'Off');
            this._cells.swap.detail.text = 'No swap';
            this._cells.swap.meter.share = 0;
        }
    }

    _sampleTemp() {
        if (!this._tempPath) {
            show(this._cells.temp, 'n/a');
            this._cells.temp.detail.text = 'No sensor';
            return;
        }
        const celsius = Number(readText(this._tempPath)) / 1000;
        if (!Number.isFinite(celsius) || celsius <= 0)
            return;
        show(this._cells.temp, Math.round(celsius), '°C');
        this._cells.temp.detail.text = 'Processor';
        // Bar: 30 °C empty to 95 °C full.
        this._cells.temp.meter.share = (celsius - 30) / 65;
    }

    async _sampleGpu() {
        const cell = this._cells.gpu;
        if (!this._gpu) {
            show(cell, 'n/a');
            cell.detail.text = 'AMD and NVIDIA only';
            return;
        }
        if (this._gpuBusy)
            return;
        this._gpuBusy = true;
        const reading = await this._gpu.read();
        this._gpuBusy = false;
        if (!reading)
            return;
        show(cell, Math.round(reading.busy * 100), '%');
        cell.meter.share = reading.busy;
        cell.detail.text = reading.temp ? `${Math.round(reading.temp)}°C` : 'Graphics';
    }

    _sampleNet() {
        let rx = 0, tx = 0;
        for (const row of readText('/proc/net/dev').split('\n').slice(2)) {
            const [name, rest] = row.split(':');
            if (!rest || name.trim() === 'lo')
                continue;
            const f = rest.trim().split(/\s+/).map(Number);
            rx += f[0] || 0;
            tx += f[8] || 0;
        }
        const now = GLib.get_monotonic_time() / 1e6;
        if (this._netPrev) {
            const dt = now - this._netPrev.time;
            if (dt > 0) {
                this._flows.down.value.text = formatSpeed(Math.max(0, (rx - this._netPrev.rx) / dt));
                this._flows.up.value.text = formatSpeed(Math.max(0, (tx - this._netPrev.tx) / dt));
            }
        }
        this._netPrev = {rx, tx, time: now};
    }
});
