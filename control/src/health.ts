// Settings health: what is wrong, what is only unknown, and where to go about it. Pure: homePage.ts gathers the facts.
// Rules: "healthy" is said only when it was checked; a fact that could not be read is "unavailable", never a green tick.

export type State = 'healthy' | 'attention' | 'recovery' | 'unavailable';
export type Action = {kind: 'go'; page: string; label: string} | {kind: 'recover'; label: string} | {kind: 'logout'; label: string};
export interface Row {id: string; title: string; state: State; detail: string; action?: Action}

export interface ExtensionFact {name: string; uuid: string; installed: boolean; /** GNOME Shell's ExtensionState, null when the shell was not asked or did not answer */ state: number | null; error?: string}
export interface Facts {
    extensions: ExtensionFact[];
    /** null: unknown */
    daemon: boolean | null;
    islandInstalled: boolean;
    profile: {id: string | null; name: string | null; missing: boolean; modified: number};
    interrupted: {label: string} | null;
    stale: string[];
    unreachableSettings: number;
    configProblems: string[];
    /** What a game needs from the machine; absent when it was not looked at */
    gaming?: GamingFact;
    /** What keeps the system steady; absent when it was not looked at */
    stability?: StabilityFact;
}
export interface StabilityFact {
    /** the kernel in use, and the kernels installed (names in /usr/lib/modules); null when unreadable */
    running: string | null; installed: string[] | null;
    /** free bytes in the home folder, null when unreadable */
    homeFree: number | null;
}
export interface GamingFact {
    /** kernel driver of the first GPU (amdgpu, i915, xe, nouveau, nvidia), null when none was found */
    driver: string | null;
    vulkan: boolean;
    steam: boolean; gamemode: boolean; mangohud: boolean;
}

// GNOME Shell's ExtensionState values
const ACTIVE = 1, INACTIVE = 2, ERROR = 3, OUT_OF_DATE = 4, INITIALIZED = 6;
const plural = (n: number, w: string) => `${n} ${w}${n === 1 ? '' : 's'}`;
const join = (xs: string[]) => xs.join(', ');

export function extensionsRow(list: ExtensionFact[]): Row {
    const missing = list.filter(e => !e.installed);
    const known = list.filter(e => e.installed);
    const broken = known.filter(e => e.state === ERROR || e.state === OUT_OF_DATE);
    const off = known.filter(e => e.state === INACTIVE || e.state === INITIALIZED);
    const unknown = known.filter(e => e.state === null);
    if (broken.length) return {id: 'extensions', title: 'Extensions', state: 'attention', detail: `${join(broken.map(e => e.name))}: ${broken[0].error ?? (broken[0].state === OUT_OF_DATE ? 'out of date for this GNOME Shell' : 'failed to load')}`};
    if (off.length) return {id: 'extensions', title: 'Extensions', state: 'attention', detail: `${join(off.map(e => e.name))} installed but not running. Enable in Extensions, or log out and in.`};
    if (missing.length) return {id: 'extensions', title: 'Extensions', state: 'attention', detail: `${join(missing.map(e => e.name))} not installed`};
    if (unknown.length) return {id: 'extensions', title: 'Extensions', state: 'unavailable', detail: 'GNOME Shell did not report whether they are running'};
    if (known.some(e => e.state !== ACTIVE)) return {id: 'extensions', title: 'Extensions', state: 'attention', detail: 'An extension is in an unexpected state'};
    return {id: 'extensions', title: 'Extensions', state: 'healthy', detail: `${plural(known.length, 'extension')} running`};
}

/** Only a driver or Vulkan fault is attention: Steam, GameMode and MangoHud are optional, so a missing one is only named. */
export function gamingRow(g: GamingFact): Row {
    const t = (title: string, state: State, detail: string): Row => ({id: 'gaming', title, state, detail});
    if (!g.driver) return t('Gaming', 'unavailable', 'No graphics driver was found');
    if (g.driver === 'nouveau') return t('Gaming', 'attention', 'The open NVIDIA driver (nouveau) is slow for games: install the NVIDIA driver from RPM Fusion');
    if (!g.vulkan) return t('Gaming', 'attention', `No Vulkan driver found for ${g.driver}: Proton games will not start`);
    const missing = [!g.steam && 'Steam', !g.gamemode && 'GameMode', !g.mangohud && 'MangoHud'].filter(Boolean);
    return t('Gaming', 'healthy', `${g.driver} with Vulkan${missing.length ? `; not installed (optional): ${join(missing as string[])}` : ''}`);
}

/** The numbers in a kernel name, "6.12.5-200.fc41.x86_64" → [6, 12, 5, 200]; the words are left out.
 * shortcut: compares numbers only, so a rc or debug build of the same number does not rank. */
const kernelNumbers = (name: string) => name.split(/[.-]/).filter(p => /^\d+$/.test(p)).map(Number);

/** The newest installed kernel when it is newer than the running one, else null. */
export function newerKernel(running: string, installed: string[]): string | null {
    const cmp = (a: number[], b: number[]) => { for (let i = 0; i < Math.max(a.length, b.length); i++) if ((a[i] ?? 0) !== (b[i] ?? 0)) return (a[i] ?? 0) - (b[i] ?? 0); return 0; };
    const r = kernelNumbers(running);
    const best = installed.reduce<string | null>((b, k) => !b || cmp(kernelNumbers(k), kernelNumbers(b)) > 0 ? k : b, null);
    return best && cmp(kernelNumbers(best), r) > 0 ? best : null;
}

const GB = 1024 ** 3;
/** A pending restart into a newer kernel and a nearly full home folder are what break games and updates; nothing else is judged. */
export function stabilityRow(s: StabilityFact): Row {
    const t = (state: State, detail: string): Row => ({id: 'stability', title: 'System', state, detail});
    const newer = s.running && s.installed ? newerKernel(s.running, s.installed) : null;
    if (newer) return t('attention', `Kernel ${newer} is installed but ${s.running} is running: restart to use it`);
    if (s.homeFree !== null && s.homeFree < 10 * GB) return t('attention', `Only ${(s.homeFree / GB).toFixed(1)} GB free in your home folder: games and updates need room`);
    if (s.running === null && s.homeFree === null) return t('unavailable', 'Could not read the kernel or the free space');
    return t('healthy', `${s.running ?? 'Kernel unknown'}, ${s.homeFree === null ? 'free space unknown' : `${Math.round(s.homeFree / GB)} GB free`}`);
}

export function assess(f: Facts): Row[] {
    const rows: Row[] = [];
    const bad = f.configProblems.length;
    rows.push(bad ? {id: 'configuration', title: 'Configuration', state: 'attention', detail: `${plural(bad, 'problem')} in the settings catalog: ${f.configProblems[0]}`}
        : f.unreachableSettings ? {id: 'configuration', title: 'Configuration', state: 'attention', detail: `${plural(f.unreachableSettings, 'setting')} cannot be read: their extension's settings are not installed`}
        : {id: 'configuration', title: 'Configuration', state: 'healthy', detail: 'Every setting can be read'});
    rows.push(extensionsRow(f.extensions));
    rows.push(!f.islandInstalled ? {id: 'service', title: 'Background service', state: 'unavailable', detail: 'The island is not installed'}
        : f.daemon === null ? {id: 'service', title: 'Background service', state: 'unavailable', detail: 'Could not ask the session bus'}
        : f.daemon ? {id: 'service', title: 'Background service', state: 'healthy', detail: 'Running'}
        : {id: 'service', title: 'Background service', state: 'attention', detail: 'Not running: music, calls and the assistant need it'});
    const p = f.profile;
    rows.push(p.missing ? {id: 'profile', title: 'Active profile', state: 'attention', detail: 'The profile that was active has been deleted', action: {kind: 'go', page: 'profiles', label: 'Profiles'}}
        : !p.id ? {id: 'profile', title: 'Active profile', state: 'healthy', detail: 'None applied: settings are as you set them'}
        : p.modified ? {id: 'profile', title: 'Active profile', state: 'attention', detail: `${p.name}: ${plural(p.modified, 'setting')} changed by hand since it was applied`, action: {kind: 'go', page: 'profiles', label: 'Review'}}
        : {id: 'profile', title: 'Active profile', state: 'healthy', detail: `${p.name}, unmodified`});
    rows.push(f.interrupted ? {id: 'recovery', title: 'Recovery', state: 'recovery', detail: `"${f.interrupted.label}" did not finish. A backup from before it is available.`, action: {kind: 'recover', label: 'Restore backup'}}
        : {id: 'recovery', title: 'Recovery', state: 'healthy', detail: 'Nothing pending'});
    rows.push(f.stale.length ? {id: 'restart', title: 'Log out needed', state: 'attention', detail: `A newer ${join(f.stale)} is installed and loads at the next login`, action: {kind: 'logout', label: 'Log out'}}
        : {id: 'restart', title: 'Log out needed', state: 'healthy', detail: 'No'});
    if (f.gaming) rows.push(gamingRow(f.gaming));
    if (f.stability) rows.push(stabilityRow(f.stability));
    return rows;
}

const ORDER: State[] = ['healthy', 'unavailable', 'attention', 'recovery'];
/** The worst state of the rows (unavailable ranks below attention: not knowing is not the same as a fault). */
export function overall(rows: Row[]): State { return rows.reduce<State>((w, r) => ORDER.indexOf(r.state) > ORDER.indexOf(w) ? r.state : w, 'healthy'); }

export function summary(rows: Row[]): string {
    const n = (s: State) => rows.filter(r => r.state === s).length;
    if (overall(rows) === 'healthy') return 'Healthy';
    return [n('recovery') && `${n('recovery')} to recover`, n('attention') && `${n('attention')} need attention`, n('unavailable') && `${n('unavailable')} unknown`].filter(Boolean).join(', ');
}
