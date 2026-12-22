// One set of text sizes and corners for every surface. St has no variables in its CSS, so this keeps the stylesheets on the set.
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';

const TEXT = [12, 13, 15, 22];
const CORNER = [0, 8, 12, 20, 28, 999];   // none, inside a card, card, panel, surface, round
const SHEETS = ['shell/island/stylesheet.css', 'shell/search/stylesheet.css', 'shell/dock/stylesheet.css', 'shell/emoji/stylesheet.css', 'shell/tile/stylesheet.css',
    'crates/island-shelf/src/style.css'];

const rules = css => [...css.replace(/\/\*[\s\S]*?\*\//g, '').matchAll(/([^{}]+)\{([^{}]*)\}/g)].map(m => [m[1].trim().replace(/\s+/g, ' '), m[2]]);
const px = (body, property) => Number(new RegExp(`(?:^|[;\\s])${property}: ([\\d.]+)px`).exec(body)?.[1] ?? NaN);

for (const sheet of SHEETS) {
    test(`${sheet}: text and corners come from the set`, () => {
        const odd = [];
        for (const [selector, body] of rules(readFileSync(new URL(`../../${sheet}`, import.meta.url), 'utf8'))) {
            for (const [, size, unit] of body.matchAll(/font-size: ([\d.]+)(px|pt|em)/g)) {
                // 0 hides a subtitle of GNOME's; the line being sung is larger than the text round it
                if (!(unit === 'px' && TEXT.includes(Number(size))) && size !== '0' && !(selector.includes('island-lyric-line') && size === '18')
                    // a card's one large number
                    && !(selector === '.island-glance-value' && size === '30'))
                    odd.push(`${selector}: text ${size}${unit}`);
            }
            const half = Math.min(...[px(body, 'height'), px(body, 'min-height'), px(body, 'width')].filter(n => n > 0)) / 2;
            for (const [, value] of body.matchAll(/(?<!arrow-)border-radius: ([^;!]+)/g)) {
                for (const corner of value.trim().split(/\s+/).map(parseFloat)) {
                    // half its size or more is a dot, a bar or a pill (14 for the top bar's 28 px ones); up to 4 px a line's own end
                    if (!CORNER.includes(corner) && corner > 4 && !(corner >= half) && !(selector.startsWith('#panel') && corner === 14)
                        // an 18 px mark: 8 would make it a circle
                        && !(['.island-glance-mark', '.niro-switcher-mark', '.tile-switcher-mark'].includes(selector) && corner === 6))
                        odd.push(`${selector}: corner ${corner}px`);
                }
            }
        }
        assert.deepEqual(odd, []);
    });
}
