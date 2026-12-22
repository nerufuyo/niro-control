// Keyboard behaviour of the palette, kept free of the shell so it can be tested with node.
import type {Dir} from './switcherRules.js';

// X11 keysyms (what Clutter hands over)
const K = {Escape: 0xff1b, Down: 0xff54, Up: 0xff52, Left: 0xff51, Right: 0xff53, Tab: 0xff09, BackTab: 0xfe20, Return: 0xff0d, KPEnter: 0xff8d, n: 0x6e, p: 0x70, z: 0x7a, one: 0x31, nine: 0x39};

export type Intent = {type: 'close' | 'activate' | 'undo' | Dir} | {type: 'quick'; index: number} | null;

/** What a key press means in the palette (null: not ours, let it through to the text field). Left, Right and Ctrl+Z are the text field's too:
 * the palette takes them only where they choose, change or take back something. */
export function keyIntent(key: number, ctrl: boolean): Intent {
    if (key === K.Escape) return {type: 'close'};
    if (key === K.Down) return {type: 'down'};
    if (key === K.Up) return {type: 'up'};
    if (key === K.Tab || (ctrl && key === K.n)) return {type: 'next'};
    if (key === K.BackTab || (ctrl && key === K.p)) return {type: 'prev'};
    if (!ctrl && key === K.Left) return {type: 'left'};
    if (!ctrl && key === K.Right) return {type: 'right'};
    if (ctrl && key === K.z) return {type: 'undo'};
    if (ctrl && key >= K.one && key <= K.nine) return {type: 'quick', index: key - K.one};
    if (key === K.Return || key === K.KPEnter) return {type: 'activate'};
    return null;
}

const VERB: Record<string, string> = {'clipboard.copy': 'Copy', 'app.launch': 'Open', 'file.open': 'Open', 'snip.open': 'Open', 'window.activate': 'Go there', 'settings.open': 'Open',
    'profile.apply': 'Apply', 'layout.restore': 'Restore', 'layout.save': 'Save', 'note.add': 'Save', 'todo.add': 'Add', 'todo.done': 'Tick off', 'habit.log': 'Log', 'qr.make': 'Make'};

/** What Enter does for a result, in a word or two: it stands at the end of the chosen row. */
export function verb(result: {action?: string; permission?: string}): string {
    const id = result.action ?? '';
    if (result.permission && result.permission !== 'none') return 'Asks first';
    return VERB[id] ?? (id.endsWith('.toggle') ? 'Switch' : id ? 'Run' : '');
}

/** One at a time: a second activation while the first still runs (key repeat, a double click) is refused. */
export class Once {
    private busy = false;
    begin(): boolean { if (this.busy) return false; this.busy = true; return true; }
    end(): void { this.busy = false; }
}
