// Where everything in the panel stands: the five parts of the desktop, the pages that are more than settings, and the way from every name a
// page ever had to where it is now. Pure (no GTK), so node checks that no setting and no old link is lost.
import type {Item, Menu} from './types.js';

/** The parts, in the order of Ctrl+1 to Ctrl+5. The id is the name links use. */
export const PARTS: {id: string; menu: Menu}[] = [{id: 'dock', menu: 'Dock'}, {id: 'island', menu: 'Island'}, {id: 'look', menu: 'Look'},
    {id: 'windows', menu: 'Windows'}, {id: 'search', menu: 'Search'}];
export const MOST_USED = 'Most used';

export interface Tool {id: string; /** the part it belongs to, where it stands after the most used settings; none: a name of its own at the left */ menu?: Menu;
    title: string; label: string; sub: string; words: string}
/** What is more than a list of settings. Each opens as a page of its own; the ids are the pages of before. */
export const TOOLS: Tool[] = [
    {id: 'start', title: 'Start here', label: 'Start here', sub: 'What is where, and what to choose first', words: 'welcome setup begin help tour first guide'},
    {id: 'profiles', title: 'Profiles', label: 'Profiles', sub: 'The whole desktop in one click', words: 'preset everyday deep work creative gaming import export duplicate rename'},
    {id: 'flow', title: 'Workflows', label: 'Workflows', sub: 'When something happens, do something', words: 'niro flow automation trigger template'},
    {id: 'connectivity', title: 'Connections', label: 'Connections', sub: 'Wi-Fi, Bluetooth and VPN', words: 'connectivity network'},
    {id: 'backup', title: 'Backup', label: 'Backup', sub: 'Go back, or move to another computer', words: 'backups & restore export import file'},
    {id: 'permissions', title: 'Permissions', label: 'Permissions', sub: 'What each program may do through Search', words: 'grants audit allow'},
    {id: 'about', title: 'About', label: 'About', sub: 'Version, updates, health, Simple or Advanced', words: 'update upgrade settings health diagnostics parts extensions simple advanced'},
    {id: 'studio', menu: 'Look', title: 'Appearance Studio', label: 'Try a whole look first', sub: 'A draft you apply or cancel', words: 'preview palette motion'},
    {id: 'compat', menu: 'Look', title: 'Apps with their own look', label: 'Apps with their own look', sub: 'Exclude an app, or restyle GTK apps', words: 'compatibility gtk theme integration rules'},
    {id: 'notifications', menu: 'Island', title: 'Notification rules', label: 'Rules for each app', sub: 'Hide, silence or snooze an app’s notifications', words: 'notifications hub quiet hours snooze'},
    {id: 'ai', menu: 'Island', title: 'AI connections', label: 'Sign in to each AI', sub: 'Claude, ChatGPT, Grok, opencode, DeepSeek', words: 'connections api key login'},
    {id: 'tiling', menu: 'Windows', title: 'Window layouts', label: 'Layouts, monitors and window groups', sub: 'Eighteen of them, one per workspace or monitor', words: 'tiling tile workspaces monitors ultrawide wide screen rules snapshots'},
];

/** `part` is a part with all of its settings (none: the settings of every part). */
export interface Place {part?: Menu; tool?: string}
/** Where a page called `name` is now; null for a name the panel never had. */
export function placeOf(name: string): Place | null {
    if (name === 'home') return {part: PARTS[0].menu};
    if (name === 'all') return {};
    const part = PARTS.find(p => name === p.id || name === `${p.id}-all`);
    if (part) return {part: part.menu};
    return TOOLS.some(t => t.id === name) ? {tool: name} : null;
}
/** Every name `open-page` and NIRO_PAGE answer to, those of before included. */
export const PAGE_IDS: string[] = ['home', 'all', ...PARTS.flatMap(p => [p.id, `${p.id}-all`]), ...TOOLS.map(t => t.id)];

/** The groups of the settings, in the order they are shown. */
export function groupsOf(catalog: Item[]): {menu: Menu; group: string; items: Item[]}[] {
    const out: {menu: Menu; group: string; items: Item[]}[] = [];
    for (const item of catalog) {
        const last = out.at(-1);
        if (last?.menu === item.menu && last.group === item.group) last.items.push(item);
        else out.push({menu: item.menu, group: item.group, items: [item]});
    }
    return out;
}

/** The pages a search finds, by name, by what they do and by the name they had before. */
export function searchTools(query: string): Tool[] {
    const words = query.toLowerCase().split(/\s+/).filter(Boolean);
    return words.length ? TOOLS.filter(t => words.every(w => `${t.title} ${t.label} ${t.sub} ${t.words}`.toLowerCase().includes(w))) : [];
}
