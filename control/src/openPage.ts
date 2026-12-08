// What another process may ask a running panel to do: show a page, with a search typed in. The text comes over D-Bus, so it is checked.
export interface OpenRequest { page: string; query: string }

/** `{"page": "...", "query": "..."}` for a page the panel has, or null for anything else. */
export function parseOpen(text: string, pages: string[]): OpenRequest | null {
    let v: any;
    try { v = JSON.parse(text); } catch (_e) { return null; }
    if (!v || typeof v.page !== 'string' || !pages.includes(v.page)) return null;
    const query = typeof v.query === 'string' ? v.query.slice(0, 120) : '';
    return {page: v.page, query};
}
