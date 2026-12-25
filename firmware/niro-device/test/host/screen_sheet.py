#!/usr/bin/env python3
"""Puts the frames `screen_preview sheet DIR` wrote into one picture. Needs Pillow.   screen_sheet.py DIR OUT.png [COLUMNS] [FROM] [TO]"""
import glob, os, sys
from PIL import Image, ImageDraw, ImageFont
folder, out = sys.argv[1:3]
cols, first, last = (int(v) for v in (sys.argv[3:] + ['4', '0', '99'][len(sys.argv) - 3:]))
files = sorted(glob.glob(os.path.join(folder, '*.ppm')))[first:last]
font = ImageFont.truetype(os.path.join(os.path.dirname(os.path.abspath(__file__)), '../../../../data/fonts/InterVariable.ttf'), 15)
img = Image.new('RGB', (cols * 264 + 24, (len(files) + cols - 1) // cols * 292 + 24), '#F4F2EF')
draw = ImageDraw.Draw(img)
for i, path in enumerate(files):
    x, y = 24 + i % cols * 264, 24 + i // cols * 292
    img.paste(Image.open(path), (x, y))
    name = os.path.basename(path)[3:-4]
    draw.text((x + 120, y + 246), name[0].upper() + name[1:], font=font, fill='#15161B', anchor='mt')
img.save(out)
