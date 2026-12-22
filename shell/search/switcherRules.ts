// Moving around the window switcher's grid, kept apart from the shell so tests run it anywhere (tests/).

export type Dir = 'left' | 'right' | 'up' | 'down' | 'next' | 'prev';

/** How many cards of 208 px stand side by side on a screen this wide: 5 on a 1280 px laptop, never more than 8. */
export function perRow(screenWidth: number): number {
    return Math.max(1, Math.min(8, Math.floor(screenWidth / 256)));
}

/** The windows in each row: as few rows as fit `per` across, filled evenly; what is left over goes to the upper rows (7 windows: 4 and 3). */
export function rowsFor(n: number, per: number): number[] {
    const rows = Math.ceil(n / per);
    return Array.from({length: rows}, (_, i) => Math.floor(n / rows) + (i < n % rows ? 1 : 0));
}

/** Which row `index` is in, and its place there. */
export function rowOf(index: number, rows: number[]): [row: number, col: number] {
    let row = 0;
    while (row < rows.length - 1 && index >= rows[row]) index -= rows[row++];
    return [row, index];
}

/** The index after a move: left, right, Tab and Shift+Tab wrap round the whole list; up and down keep the column (or a shorter row's last) and wrap. */
export function move(index: number, rows: number[], dir: Dir): number {
    const n = rows.reduce((a, b) => a + b, 0);
    if (n <= 0) return 0;
    switch (dir) {
    case 'left': case 'prev': return (index - 1 + n) % n;
    case 'right': case 'next': return (index + 1) % n;
    case 'down': case 'up': {
        const [row, col] = rowOf(index, rows);
        const to = (row + (dir === 'down' ? 1 : -1) + rows.length) % rows.length;
        return rows.slice(0, to).reduce((a, b) => a + b, 0) + Math.min(col, rows[to] - 1);
    }
    }
}
