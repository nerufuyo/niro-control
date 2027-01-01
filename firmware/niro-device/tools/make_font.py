#!/usr/bin/env python3
"""Draws the letters of Inter, Niro's own font, into main/font_inter.h: 4 bits of coverage a pixel. Needs Pillow.
   python3 firmware/niro-device/tools/make_font.py"""
import os
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
FONT = os.path.join(HERE, '../../../data/fonts/InterVariable.ttf')
TEXT = [*range(0x20, 0x7F), *range(0xA0, 0x100), *map(ord, '–—‘’“”•…€−')]
# name, pixels, weight, characters
FONTS = [('SMALL', 14, 520, TEXT), ('BODY', 17, 560, TEXT), ('TITLE', 23, 640, TEXT), ('NUMBER', 36, 620, [*map(ord, '0123456789:')]), ('CLOCK', 76, 600, [*map(ord, '0123456789:')])]

out = ['// Made by tools/make_font.py from data/fonts/InterVariable.ttf (SIL Open Font License, data/fonts/Inter-LICENSE.txt). Not edited by hand.',
       '#pragma once', '#include "draw.h"', '']
for name, size, weight, chars in FONTS:
    font = ImageFont.truetype(FONT, size)
    font.set_variation_by_axes([min(32, max(14, size)), weight])
    ascent, descent = font.getmetrics()
    data, glyphs = [], []
    digit = max(font.getlength(d) for d in '0123456789')
    for code in sorted(set(chars)):
        ch = chr(code)
        left, top, right, bottom = font.getbbox(ch)
        w, h = max(0, right - left), max(0, bottom - top)
        even = name in ('NUMBER', 'CLOCK') and ch.isdigit()  # digits of one width, so what counts does not jump
        advance = digit if even else font.getlength(ch)
        shift = (digit - font.getlength(ch)) / 2 if even else 0
        glyphs.append(f'{{{code},{len(data)},{w},{h},{round(left + shift)},{top},{round(advance * 16)}}}')
        if w and h:
            img = Image.new('L', (w, h), 0)
            ImageDraw.Draw(img).text((-left, -top), ch, font=font, fill=255)
            px = [round(v / 17) for v in img.tobytes()]
            px += [0] * (len(px) % 2)
            data += [px[i] << 4 | px[i + 1] for i in range(0, len(px), 2)]
    out.append(f'static const uint8_t {name}_DATA[] = {{')
    out += [','.join(map(str, data[i:i + 40])) + ',' for i in range(0, len(data), 40)]
    out += ['};', f'static const glyph_t {name}_GLYPHS[] = {{']
    out += [','.join(glyphs[i:i + 6]) + ',' for i in range(0, len(glyphs), 6)]
    out += ['};', f'const font_t FONT_{name} = {{{name}_DATA, {name}_GLYPHS, {len(glyphs)}, {ascent + descent}}};', '']
    print(name, len(glyphs), 'glyphs', len(data), 'bytes, line', ascent + descent)
open(os.path.join(HERE, '../main/font_inter.h'), 'w').write('\n'.join(out))
