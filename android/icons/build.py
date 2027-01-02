#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
# Copyright 2027 Niro Control contributors.
"""Makes the NOIR icons of the app from their SVG sources (pip install fonttools skia-pathops):

    android/icons/build.py <folder with svg/, icon-index.csv and appfilter.xml>

Each icon becomes one vector: the shared tile (res/color/noir_*) and its mark as a single white path, strokes
outlined and cut-outs cut (Android's vectors have no masks). Also writes appfilter.xml and drawable.xml, sorted.
"""
import csv, pathlib, re, sys
import xml.etree.ElementTree as ET
import pathops
from fontTools.misc.transform import Identity, Transform
from fontTools.pens.transformPen import TransformPen
from fontTools.svgLib.path import parse_path

RES = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/res"
NS = "{http://www.w3.org/2000/svg}"
TILE = "M18,2h28a16,16 0,0 1,16 16v28a16,16 0,0 1,-16 16h-28a16,16 0,0 1,-16 -16v-28a16,16 0,0 1,16 -16z"
RIM = "M18,2.45h28a15.55,15.55 0,0 1,15.55 15.55v28a15.55,15.55 0,0 1,-15.55 15.55h-28a15.55,15.55 0,0 1,-15.55 -15.55v-28a15.55,15.55 0,0 1,15.55 -15.55z"
INNER = "M18,3.45h28a14.55,14.55 0,0 1,14.55 14.55v28a14.55,14.55 0,0 1,-14.55 14.55h-28a14.55,14.55 0,0 1,-14.55 -14.55v-28a14.55,14.55 0,0 1,14.55 -14.55z"

LETTERS = {pathops.PathVerb.MOVE: "M", pathops.PathVerb.LINE: "L", pathops.PathVerb.QUAD: "Q", pathops.PathVerb.CUBIC: "C", pathops.PathVerb.CLOSE: "Z"}

# Launcher names an app takes only for a season, and the one it goes back to: absent from the source list, since a
# phone shows one of them at a time.
SEASONS = {
    ("id.co.nose.nosa", "nosa"): "LauncherDefault",
    ("com.neruwork.huma", "huma"): "LauncherDefault Launcher_new_year Launcher_imlek Launcher_ramadan Launcher_eid_fitri "
                                   "Launcher_idul_adha Launcher_nyepi Launcher_paskah Launcher_waisak Launcher_independence",
}
# Entries the source list does not have, for pictures that are there: Google's own apps as on Android's emulator, and two more.
TWINS = {
    "com.google.android.dialer/com.google.android.dialer.extensions.GoogleDialtactsActivity": "phone",
    "com.google.android.contacts/com.android.contacts.activities.PeopleActivity": "contacts",
    "com.google.android.deskclock/com.android.deskclock.DeskClock": "clock",
    "com.google.android.documentsui/com.android.documentsui.LauncherActivity": "files",
    "com.android.camera2/com.android.camera.CameraLauncher": "camera",
    "com.android.mms/com.android.mms.ui.MmsTabActivity": "messages",
    "net.hotplot.app/net.hotplot.app.MainActivity": "hotplot",
}
GROUPS = {
    "System": "phone messages contacts camera gallery settings clock calendar calculator files weather notes compass voice-recorder screen-recorder "
              "scanner gallery-editor wallpaper-carousel themes security downloads sim-toolkit carrier-services facemoji mi-remote mi-mover shareme "
              "xiaomi-community niro niro-glass",
    "Google": "chrome google-search gmail maps drive google-photos play-store translate lens youtube keep meet google-authenticator google-calendar "
              "google-home files-by-google find-hub key-verifier safetycore arcore google-wallet google-docs google-sheets google-slides google-news play-games",
    "Messages and social": "whatsapp whatsapp-business telegram messenger signal discord line slack teams zoom outlook skype reddit instagram facebook x "
                           "tiktok threads snapchat linkedin pinterest tumblr bereal bluesky mastodon wechat lark xing fomo-indonesia",
    "Music and video": "spotify apple-music youtube-music netflix disney-plus prime-video vlc podcasts shazam soundcloud twitch audible tix-id idlix hotplot",
    "Work and tools": "notion trello asana todoist evernote obsidian word excel powerpoint chatgpt gemini claude github vs-code figma canva lightroom "
                      "photoshop capcut snapseed adobe-acrobat nosa huma orca tailscale cloudflare-1111 ntfy remote-desktop speedtest tozed glints jobstreet pintarnya",
    "Travel and shopping": "grab gojek uber waze booking agoda traveloka tokopedia shopee lazada amazon ebay klik-indomaret midi-kriing famigo "
                           "kopi-kenangan lalamove kai mypertamina mamikos",
    "Money": "bca bri mandiri bni jenius dana ovo gopay linkaja paypal binance tradingview wondr brimo cimb-niaga permata bank-mega shopeepay bybit",
}  # what is in none of them: "Health, home and leisure"


def outline(element, fill, rule):
    """One shape's white (or black) area, in its own coordinates."""
    get = lambda name, default=0.0: float(element.get(name, default))
    kind = element.tag.removeprefix(NS)
    if kind == "path":
        d = element.get("d")
    elif kind in ("circle", "ellipse"):
        cx, cy = get("cx"), get("cy")
        rx, ry = (get("r"), get("r")) if kind == "circle" else (get("rx"), get("ry"))
        d = f"M{cx - rx} {cy}A{rx} {ry} 0 1 1 {cx + rx} {cy}A{rx} {ry} 0 1 1 {cx - rx} {cy}Z"
    elif kind == "rect":
        x, y, w, h = get("x"), get("y"), get("width"), get("height")
        r = min(get("rx", element.get("ry", 0)), w / 2, h / 2)
        d = (f"M{x + r} {y}H{x + w - r}A{r} {r} 0 0 1 {x + w} {y + r}V{y + h - r}A{r} {r} 0 0 1 {x + w - r} {y + h}"
             f"H{x + r}A{r} {r} 0 0 1 {x} {y + h - r}V{y + r}A{r} {r} 0 0 1 {x + r} {y}Z") if r else f"M{x} {y}H{x + w}V{y + h}H{x}Z"
    else:
        raise ValueError(f"no rule for <{kind}>")
    path = pathops.Path(fillType=pathops.FillType.EVEN_ODD if fill and rule == "evenodd" else pathops.FillType.WINDING)
    parse_path(d, path.getPen(glyphSet=None))
    return path


def placed(path, transform):
    out = pathops.Path(fillType=path.fillType)
    path.draw(TransformPen(out.getPen(glyphSet=None), transform))
    return out


def matrix(text):
    t = Identity
    for name, args in re.findall(r"(\w+)\(([^)]*)\)", text or ""):
        n = [float(v) for v in re.split(r"[ ,]+", args.strip())]
        if name == "translate": t = t.translate(*n)
        elif name == "scale": t = t.scale(*n)
        elif name == "rotate":
            x, y = n[1:] or (0, 0)
            t = t.translate(x, y).rotate(n[0] * 3.141592653589793 / 180).translate(-x, -y)
        else: raise ValueError(name)
    return t


def op(a, b, how):
    if how == pathops.PathOp.UNION:  # side by side: each winds once, so together they fill what either fills (Skia's own union loses pieces)
        out = pathops.Path(a)
        b.draw(out.getPen(glyphSet=None))
        return out
    if how == pathops.PathOp.DIFFERENCE and not list(b): return a  # nothing to cut, and every cut risks a piece
    return pathops.op(a, b, how, fix_winding=True, keep_starting_points=False)


def area(element, ids, transform=Identity, style=None):
    """What is white once [element] and its children are painted in order: white adds, black takes away."""
    style = {**(style or {"fill": "#000", "stroke": "none", "stroke-width": "1", "stroke-linecap": "butt", "stroke-linejoin": "miter",
                          "stroke-miterlimit": "4", "fill-rule": "nonzero"}), **{k: v for k, v in element.attrib.items()}}
    for k in ("transform", "mask", "clip-path", "id"): style.pop(k, None)
    transform = transform.transform(matrix(element.get("transform")))
    white, black = pathops.Path(), pathops.Path()
    if element.tag in (NS + "g", NS + "mask", NS + "clipPath", NS + "svg"):
        for child in element:
            if child.tag in (NS + "title", NS + "defs", NS + "mask", NS + "clipPath"): continue
            w, b = area(child, ids, transform, style)
            white = op(op(white, b, pathops.PathOp.DIFFERENCE), w, pathops.PathOp.UNION)
            black = op(op(black, w, pathops.PathOp.DIFFERENCE), b, pathops.PathOp.UNION)
    else:
        for paint in ("fill", "stroke"):
            colour = style[paint]
            if colour == "none": continue
            path = outline(element, paint == "fill", style["fill-rule"])
            if paint == "stroke":
                path.stroke(float(style["stroke-width"]), pathops.LineCap[{"butt": "BUTT_CAP", "round": "ROUND_CAP", "square": "SQUARE_CAP"}[style["stroke-linecap"]]],
                            pathops.LineJoin[{"miter": "MITER_JOIN", "round": "ROUND_JOIN", "bevel": "BEVEL_JOIN"}[style["stroke-linejoin"]]], float(style["stroke-miterlimit"]))
                path.convertConicsToQuads(0.01)  # round ends and corners
            path = placed(path, transform)
            path.simplify(fix_winding=True, keep_starting_points=False)
            if colour.lower() in ("#fff", "#ffffff", "white"):
                white, black = op(white, path, pathops.PathOp.UNION), op(black, path, pathops.PathOp.DIFFERENCE)
            elif colour.lower() in ("#000", "#000000", "black"):
                black, white = op(black, path, pathops.PathOp.UNION), op(white, path, pathops.PathOp.DIFFERENCE)
            else: raise ValueError(f"neither black nor white: {colour}")
    for kind in ("mask", "clip-path"):
        if element.get(kind):
            holder = ids[re.search(r"#([^)]+)", element.get(kind))[1]]
            shape, dark = area(holder, ids, transform)
            shape = dark if kind == "clip-path" else shape
            white, black = op(white, shape, pathops.PathOp.INTERSECTION), op(black, shape, pathops.PathOp.INTERSECTION)
    return white, black


def text(path):
    """The path as a vector's pathData, to a hundredth of the 64 units."""
    n = lambda v: f"{v:.2f}".rstrip("0").rstrip(".") if abs(v) >= 0.005 else "0"
    out = []
    for contour in path.contours:
        if abs(contour.area) < 0.02: continue  # slivers the cutting left
        for verb, points in contour:
            out.append(LETTERS[verb] + " ".join(f"{n(x)},{n(y)}" for x, y in points))
    return "".join(out)


def mark(svg):
    root = ET.parse(svg).getroot()
    ids = {e.get("id"): e for e in root.iter() if e.get("id")}
    white = pathops.Path()
    for part in [e for e in root if e.tag not in (NS + "defs", NS + "title")][3:]:  # after the tile's three
        w, b = area(part, ids)
        white = op(op(white, b, pathops.PathOp.DIFFERENCE), w, pathops.PathOp.UNION)
    return text(white)


def name(file):
    return "noir_" + file.replace("-", "_")


def main(source):
    source = pathlib.Path(source)
    titles, packages = {}, {}
    for row in csv.DictReader(open(source / "icon-index.csv", encoding="utf-8")):
        file = pathlib.Path(row["SVG"]).stem
        titles.setdefault(file, row["App"])
        if row["Package"] and not row["Activity"]: packages.setdefault(file, row["Package"])
    for old in (RES / "drawable").glob("noir_*.xml"): old.unlink()
    for file in sorted(titles):
        (RES / "drawable" / f"{name(file)}.xml").write_text(
            '<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="64dp" android:height="64dp" android:viewportWidth="64" android:viewportHeight="64">\n'
            f'<path android:fillColor="@color/noir_body" android:pathData="{TILE}"/>\n'
            f'<path android:strokeColor="@color/noir_rim" android:strokeWidth=".9" android:pathData="{RIM}"/>\n'
            f'<path android:strokeColor="@color/noir_inner" android:strokeWidth=".55" android:pathData="{INNER}"/>\n'
            f'<path android:fillColor="#fff" android:pathData="{mark(source / "svg" / f"{file}.svg")}"/>\n</vector>\n')

    icons = {re.sub("-", "_", f): f for f in titles}
    items = {(c, name(icons[d])) for c, d in re.findall(r'component="ComponentInfo\{([^}]+)\}" drawable="([^"]+)"', (source / "appfilter.xml").read_text())}
    items |= {(f"{package}/{package}.{alias}", name(file)) for (package, file), aliases in SEASONS.items() for alias in aliases.split()} | {(entry, name(file)) for entry, file in TWINS.items()}
    head = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by android/icons/build.py. Component names partly from Arcticons (GPL-3.0), see android/NOTICE. -->\n<resources>\n'
    (RES / "xml").mkdir(exist_ok=True)
    (RES / "xml/appfilter.xml").write_text(head + "".join(f'<item component="ComponentInfo{{{c}}}" drawable="{d}"/>\n' for c, d in sorted(items)) + "</resources>\n")

    quote = lambda s: s.replace("&", "&amp;").replace('"', "&quot;")
    group = {file: title for title, files in GROUPS.items() for file in files.split()}
    lines = []
    for title in [*GROUPS, "Health, home and leisure"]:
        lines.append(f'<category title="{title}"/>')
        for file in sorted((f for f in titles if group.get(f, "Health, home and leisure") == title), key=lambda f: titles[f].lower()):
            package = f' package="{packages[file]}"' if file in packages else ""
            lines.append(f'<item drawable="{name(file)}" name="{quote(titles[file])}"{package}/>')
    (RES / "xml/drawable.xml").write_text(head.replace("Component names partly from Arcticons (GPL-3.0), see", "Credits in") + "<version>1</version>\n" + "\n".join(lines) + "\n</resources>\n")
    print(len(titles), "icons,", len(items), "components; not in a group:", *sorted(f for f in titles if f not in group))


if __name__ == "__main__":
    main(sys.argv[1])
