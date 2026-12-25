// @ts-nocheck: written for the island, which is not typed yet
// SPDX-License-Identifier: GPL-3.0-or-later
// Temperature and GPU readings from /sys, shared by the System page and Game Mode.

import Gio from 'gi://Gio';
import GLib from 'gi://GLib';

import {parseNvidia} from './gameRules.js';

export function readText(path) {
    try {
        const [ok, bytes] = GLib.file_get_contents(path);
        return ok ? new TextDecoder().decode(bytes) : '';
    } catch (_e) {
        return '';
    }
}

/** Finds the CPU temperature input once (AMD k10temp, or Intel coretemp). */
export function findCpuTempPath() {
    for (let i = 0; i < 16; i++) {
        const dir = `/sys/class/hwmon/hwmon${i}`;
        const name = readText(`${dir}/name`).trim();
        if (name === 'k10temp' || name === 'coretemp') {
            for (const input of ['temp1_input', 'temp2_input'])
                if (readText(`${dir}/${input}`).trim() !== '')
                    return `${dir}/${input}`;
        }
    }
    return null;
}

/** An AMD GPU's busy file and temperature input ({busy, temp}, either may be null), or null without one. */
function findAmdGpu() {
    for (let i = 0; i < 4; i++) {
        const dev = `/sys/class/drm/card${i}/device`;
        const busy = `${dev}/gpu_busy_percent`;
        if (readText(busy).trim() === '')
            continue;
        let temp = null;
        for (let h = 0; h < 8 && !temp; h++) {
            const path = `${dev}/hwmon/hwmon${h}/temp1_input`;
            if (readText(path).trim() !== '')
                temp = path;
        }
        return {busy, temp};
    }
    return null;
}

/** Whole degrees Celsius from a hwmon input, or null when unreadable. */
export function celsius(path) {
    const value = Number(readText(path)) / 1000;
    return Number.isFinite(value) && value > 0 ? value : null;
}

/** Reads the first GPU: `read()` resolves {busy: 0..1, temp: degrees|null} or null; null from `findGpu()` when there is no
 * AMD (sysfs) or NVIDIA (nvidia-smi) GPU. shortcut: Intel has no busy file, so it has no reading. */
export function findGpu() {
    const amd = findAmdGpu();
    if (amd) {
        return {read: () => Promise.resolve({busy: Number(readText(amd.busy)) / 100, temp: amd.temp ? celsius(amd.temp) : null})};
    }
    if (!GLib.find_program_in_path('nvidia-smi'))
        return null;
    return {read: () => new Promise(resolve => {
        try {
            const proc = Gio.Subprocess.new(['nvidia-smi', '--query-gpu=utilization.gpu,temperature.gpu', '--format=csv,noheader,nounits'],
                // INHERIT_FDS: posix_spawn, not a fork of the whole shell (it stops the picture)
                Gio.SubprocessFlags.STDOUT_PIPE | Gio.SubprocessFlags.STDERR_SILENCE | Gio.SubprocessFlags.INHERIT_FDS);
            proc.communicate_utf8_async(null, null, (_p, res) => {
                try {
                    resolve(proc.get_successful() ? parseNvidia(proc.communicate_utf8_finish(res)[1]) : null);
                } catch (_e) {
                    resolve(null);
                }
            });
        } catch (_e) {
            resolve(null);
        }
    })};
}
