// Niro, drawn in frosted glass for the pictures (banner and poster): one body, no colour of its own, a face per mood.
// glassNiro(mood, size) gives an element whose body blurs what is behind it, so put it over something.
const NIRO_BODY = 'M100,26 C152,26 192,72 192,136 C192,174 154,192 100,192 C46,192 8,174 8,136 C8,72 48,26 100,26 Z';
let niroId = 0;
const INK = '#15161B', EMBER = '#E8472B';
const eyes = (ry = 15, dx = 0, dy = 0) => [70, 130].map(x => `<ellipse cx="${x + dx}" cy="${118 + dy}" rx="9.5" ry="${ry}" fill="${INK}"/><circle cx="${x + dx - 3}" cy="${118 + dy - ry * 0.42}" r="2.8" fill="#fff"/>`).join('');
const curve = (x, y, w, sag, width = 6) => `<path d="M${x - w} ${y} Q${x} ${y + sag * 2} ${x + w} ${y}" fill="none" stroke="${INK}" stroke-width="${width}" stroke-linecap="round"/>`;
const both = f => f(70, -1) + f(130, 1);
const mouth = (w = 9, sag = 4) => curve(100, 146, w, sag, 5), round = (rx, ry) => `<ellipse cx="100" cy="149" rx="${rx}" ry="${ry}" fill="${INK}"/>`;
const mark = (d, colour = 'currentColor') => `<path d="${d}" fill="none" stroke="${colour}" stroke-width="6" stroke-linecap="round" stroke-linejoin="round"/>`;
const heart = (x, y, s) => `<path transform="translate(${x} ${y}) scale(${s})" d="M0 10C-18-3-13-15-6-15-2-15 0-11 0-10 0-11 2-15 6-15 13-15 18-3 0 10Z" fill="${EMBER}"/>`;
const NIRO_FACES = {
    idle: () => eyes() + mouth(),
    happy: () => both(x => curve(x, 122, 12, -9)) + mouth(15, 8),
    listening: () => eyes(18) + round(5, 6) + mark('M-8 104Q-16 122-8 140M208 104Q216 122 208 140'),
    thinking: () => eyes(13, 5, -5) + curve(100, 148, 7, 0, 5) + '<g fill="currentColor"><circle cx="152" cy="20" r="5"/><circle cx="171" cy="12" r="6"/><circle cx="193" cy="6" r="7"/></g>',
    speaking: () => eyes() + round(11, 8) + mark('M206 100Q216 118 206 136'),
    alert: () => eyes(18) + round(6, 7) + mark('M100-14V2', EMBER) + `<circle cx="100" cy="14" r="4" fill="${EMBER}"/>`,
    curious: () => eyes(16, 3, -2) + mouth(7, 3) + mark('M178 14Q180 2 191 2 203 2 203 13 203 21 191 26V32') + '<circle cx="191" cy="45" r="4" fill="currentColor"/>',
    love: () => both(x => heart(x, 121, 1.15)) + mouth(13, 7),
    sleepy: () => both(x => curve(x, 120, 11, 0)) + round(4, 3) + mark('M164 26H178L164 42H178M188-6H206L188 14H206'),
    sad: () => eyes(13, 0, 3) + both((x, side) => `<path d="M${x + side * 12} 100L${x - side * 10} 92" stroke="${INK}" stroke-width="5" stroke-linecap="round"/>`) + curve(100, 152, 9, -4, 5),
    waking: () => both(x => `<path d="M${x - 12} 118H${x + 12}Q${x} 134 ${x - 12} 118Z" fill="${INK}" stroke="${INK}" stroke-width="3" stroke-linejoin="round"/>`) + round(4, 4),
    searching: () => eyes(14, -6) + curve(100, 148, 7, 0, 5) + mark('M78 6Q100-10 122 6M89 17Q100 9 111 17'),
};

function glassNiro(mood, size) {
    const id = `niro${niroId++}`, box = document.createElement('div');
    box.className = `niro ${mood}`;
    box.style.zoom = size / 200;
    box.innerHTML = `<i></i><svg viewBox="0 0 200 200" width="200" height="200"><defs>
<clipPath id="${id}c"><path d="${NIRO_BODY}"/></clipPath>
<linearGradient id="${id}r" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff"/><stop offset=".45" stop-color="#fff" stop-opacity=".25"/><stop offset="1" stop-color="#fff" stop-opacity=".8"/></linearGradient>
<filter id="${id}b" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="5"/></filter></defs>
<g clip-path="url(#${id}c)">
<path d="${NIRO_BODY}" fill="none" stroke="#10131A" stroke-opacity=".28" stroke-width="14" filter="url(#${id}b)"/>
<path d="M30 96C40 58 68 38 100 38S160 58 170 96C150 66 126 56 100 56S50 66 30 96Z" fill="#fff" opacity=".5" filter="url(#${id}b)"/>
<path d="${NIRO_BODY}" fill="none" stroke="url(#${id}r)" stroke-width="4"/></g>
${NIRO_FACES[mood]()}</svg>`;
    return box;
}
