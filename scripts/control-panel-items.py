#!/usr/bin/env python3
"""Builds the control panel's catalog from the schemas: docs/control-panel-items.{md,csv} and control/src/catalog.ts.

Every setting the panel shows is one item here (261 in all). The schemas are the source of truth for keys, types, ranges and
defaults; this script adds what a person sees (title, help, group), the control to use, and a few UI-only hints
(advanced, managed by Look, depends on). Run it again after a schema changes (`make catalog`)."""
import csv, json, re, xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EXT = ROOT / 'shell'
SCHEMAS = {
    'niro': (ROOT / 'control/org.niro.control.gschema.xml', 'org.niro.control'),
    'island': (next((EXT / 'island/schemas').glob('*.gschema.xml')), 'org.gnome.shell.extensions.island'),
    'dock': (next((EXT / 'dock/schemas').glob('*.gschema.xml')), 'org.gnome.shell.extensions.dock'),
    'blur': (next((EXT / 'blur/schemas').glob('*.gschema.xml')), 'org.gnome.shell.extensions.blur-my-shell.applications'),
    'corners': (next((EXT / 'corners/schemas').glob('*.gschema.xml')), 'org.gnome.shell.extensions.rounded-window-corners-reborn'),
    'tile': (next((EXT / 'tile/schemas').glob('*.gschema.xml')), 'org.gnome.shell.extensions.tile'),
    'emoji': (next((EXT / 'emoji/schemas').glob('*.gschema.xml')), 'org.gnome.shell.extensions.emoji-copy'),
}
INTERNAL = {'system-alerts', 'update-shown', 'prefs-page', 'focus-dnd-owned', 'focus-dnd-declined', 'agents-announced', 'app-usage-clear',
            'event-calendar', 'clipboard-ignored-apps', 'check-updates', 'welcomed'}
UNITS = {'icon-size': 'px', 'dock-border-radius': 'px', 'preview-scale': 'px', 'animation-duration': 'ms', 'hover-delay': 'ms',
         'notch-depth': 'px', 'auto-hide-delay': 's', 'event-alert-minutes': 'min', 'show-threshold': 'px', 'icon-spacing': 'px', 'dock-padding': 'px',
         'magnification-falloff': 'px', 'usage-warn': '%', 'usage-critical': '%', 'dock-opacity': '%', 'glass-tint': '%',
         'top-bar-opacity': '%', 'border-width': 'px', 'opacity': '%', 'blur-strength': '%', 'magnification-framerate': 'fps'}
# Whole numbers that are really choices (the schema gives the meaning in its help text).
ENUMS = {'dock-style': ['macOS', 'Windows 11'], 'dock-position': ['Bottom', 'Left', 'Right', 'Top'], 'dock-workspace-mode': ['All workspaces', 'Current workspace only'],
         'running-indicator-style': ['Dots', 'Bar'], 'show-applications-button-position': ['Start', 'End']}
RANGES = {'icon-size': (16, 128), 'icon-spacing': (0, 24), 'dock-padding': (2, 40), 'dock-border-radius': (0, 40), 'animation-duration': (0, 1000), 'magnification-falloff': (40, 300),
          'magnification-framerate': (15, 144), 'icon-quality': (0, 4), 'show-threshold': (0, 200), 'preview-scale': (100, 400),
          'magnification-scale': (1.0, 3.0), 'dock-opacity': (0, 100)}
SLIDERS = {'icon-spacing', 'dock-padding', 'opacity', 'blur-strength', 'dock-opacity', 'glass-tint', 'top-bar-opacity', 'usage-warn', 'usage-critical'}
ADVANCED = {'app-rules', 'legacy-global-fade', 'custom-css', 'dock-background-color', 'icon-quality', 'show-threshold', 'magnification-framerate', 'animation-duration',
            'voice-claude-model', 'voice-codex-model', 'voice-grok-model', 'voice-opencode-model', 'voice-agy-model',
            'voice-speech-model', 'voice-language', 'bot-glow', 'border-width', 'skip-libhandy-app', 'whitelist', 'blacklist',
            'notch-depth', 'hover-delay', 'auto-hide-delay'}
SHORTCUT_KEYS = re.compile(r'^(shortcut-|voice-shortcut|dictation-shortcut|toggle-dock|focus-app-|search-shortcut|snip-shortcut|switcher-shortcut|emoji-keybind)')
# Look owns these: the island, the dock and the windows copy them from org.niro.control (niroSync.ts).
MANAGED = {('island', 'glass-tint'): 'niro.opacity', ('dock', 'dock-opacity'): 'niro.opacity',
           ('dock', 'dock-blur-enabled'): 'niro.blur', ('dock', 'dock-background-color'): 'niro.tint',
           ('dock', 'custom-css'): 'niro.accent'}
# What switches a setting on or off: (setting, op, value). Only the control's sensitivity follows it.
# Each rule was checked against the extension's code (2026-11): a rule stays only where the code ties the two settings together.
# Dropped as unsupported: alert-* on system-alerts (system-alerts is a pre-0.7 switch the island resets to on at start-up, each alert has its
# own switch); alert-bluetooth-battery on alert-bluetooth (bluetooth_low answers to its own switch); niro.blur-strength on niro.blur
# (the strength is applied to the blur whether or not blur is on).
UNIVERSAL = {'app-rules', 'legacy-global-fade', 'shell-surfaces', 'universal-enabled', 'preset', 'sidebar-opacity', 'content-opacity', 'elevated-opacity', 'color-scheme', 'performance-mode', 'affect-shell', 'affect-gtk', 'affect-thirdparty', 'safe-mode'}
DEPENDS = {
    'niro.liquid-glass': ('niro.blur', 'on', None), 'island.weather-city': ('island.widget-clock', 'on', None),
    'niro.adaptive-live': ('niro.adaptive-suggestions', 'on', None),
    'niro.smart-clipboard-minutes': ('niro.smart-clipboard', 'on', None), 'niro.notification-hub-apply': ('niro.notification-hub', 'on', None),
    'niro.privacy-history': ('niro.privacy-dashboard', 'on', None),
    'island.hover-delay': ('island.open-on', 'eq', 'hover'), 'island.auto-hide-delay': ('island.auto-hide', 'ne', 'off'),
    'island.event-alert-minutes': ('island.event-alerts', 'on', None),
    'island.call-preview': ('island.call-activity', 'on', None),
    # the Windows 11 style is at the bottom, square and does not magnify
    'dock.dock-position': ('dock.dock-style', 'eq', '0'), 'dock.dock-border-radius': ('dock.dock-style', 'eq', '0'),
    'dock.magnification-enabled': ('dock.dock-style', 'eq', '0'),
    'dock.preview-scale': ('dock.window-previews', 'on', None), 'dock.magnification-scale': ('dock.magnification-enabled', 'on', None),
    'dock.magnification-falloff': ('dock.magnification-enabled', 'on', None), 'dock.running-indicator-style': ('dock.running-indicators', 'on', None),
    'dock.show-applications-button-position': ('dock.show-applications-button', 'on', None), 'dock.show-threshold': ('dock.auto-hide', 'on', None),
    'island.top-bar-opacity': ('island.hide-top-bar', 'off', None), 'island.top-bar-style': ('island.hide-top-bar', 'off', None),
    'island.top-bar-black-with-windows': ('island.hide-top-bar', 'off', None), 'island.compact-top-bar': ('island.hide-top-bar', 'off', None),
    'dock.toggle-dock': ('dock.enable-keyboard-nav', 'on', None), 'dock.focus-app': ('dock.enable-keyboard-nav', 'on', None),
    'niro.snip-history-keep': ('niro.snip-history', 'on', None),
    'blur.whitelist': ('blur.enable-all', 'off', None), 'blur.blacklist': ('blur.enable-all', 'on', None),
}
# Rules whose link is only reasoned from the wiring, not seen in code: the panel shows them as a hint and never disables the row.
UNVERIFIED = {'dock.show-threshold', 'island.call-preview', 'island.auto-hide-delay', 'island.top-bar-opacity', 'island.top-bar-style'}
for k in ('usage-claude', 'usage-codex', 'usage-grok', 'usage-opencode', 'usage-deepseek', 'usage-warn', 'usage-critical'):
    DEPENDS[f'island.{k}'] = ('island.usage-enabled', 'on', None)

def clean(t):
    t = re.sub(r'&(apos|quot|amp|lt|gt);', lambda m: {'apos': "'", 'quot': '"', 'amp': '&', 'lt': '<', 'gt': '>'}[m[1]], t or '')
    return re.sub(r'\s+', ' ', t).strip()

def first_sentence(t, limit=150):
    s = re.split(r'(?<!e\.g\.)(?<!i\.e\.)(?<=[.!?])\s', t, maxsplit=1)[0]
    return s if len(s) <= limit else s[:limit].rsplit(' ', 1)[0] + '…'

def label(v):
    return v.replace('-', ' ').replace('_', ' ').capitalize()

def schema_keys(source):
    path, sid = SCHEMAS[source]
    for s in ET.parse(path).getroot().iter('schema'):
        if s.get('id') == sid:
            return {k.get('name'): k for k in s.iter('key')}

# ---- Where each setting stands: the five parts of the desktop. Per part the four used most (the panel's first page shows them, by the short name
# given here), then the named groups: (name, ids in order). Every setting is in exactly one place; the script stops otherwise.
MOST_USED = 'Most used'
LAYOUT = {
    'Look': ([('niro.accent', 'Colour'), ('niro.opacity', 'Glass'), ('niro.theme-schedule', 'Light or dark'),
         ('niro.blur', 'Blur behind the glass')], [
        ('Glass details', 'niro.liquid-glass niro.tint niro.blur-strength niro.preset niro.sidebar-opacity niro.content-opacity niro.elevated-opacity'),
        ('Light and dark', 'niro.color-scheme niro.theme-light-from niro.theme-dark-from'),
        ('Where the look applies', 'niro.universal-enabled niro.affect-shell niro.shell-surfaces niro.affect-gtk niro.affect-thirdparty '
         'niro.legacy-global-fade niro.app-rules'),
        ('Speed and safety', 'niro.performance-mode niro.safe-mode'),
    ]),
    'Island': ([('island.open-on', 'Opens when you'), ('island.beside-clock', 'Beside the clock'),
         ('island.island-shape', 'Shape'), ('island.voice-shortcut', 'Talk to Niro')], [
        ('Notifications', 'island.fullscreen-alerts island.replace-osd island.alert-power island.alert-network island.alert-bluetooth '
         'island.alert-bluetooth-battery island.alert-caps-lock island.event-alerts island.event-alert-minutes '
         'island.gnome-banners island.privacy-indicators island.call-activity island.call-preview island.chimes island.focus-dnd '
         'island.track-peek niro.notification-hub niro.notification-hub-apply niro.dnd-schedule niro.dnd-from niro.dnd-until'),
        ('Size and clock', 'island.island-theme island.open-size island.clock-date island.clock-format island.glass-tint island.motion-preset island.island-monitor'),
        ('Corners of the screen', ' '.join(f'island.corner-{k}' for k in ('ai', 'own', 'event', 'network', 'processor', 'battery', 'date'))),
        ('Widgets on the desktop', 'island.widget-clock island.weather-city island.widget-calendar island.widget-system island.widget-music'),
        ('Opening and hiding', 'island.hover-delay island.auto-hide island.auto-hide-delay island.fullscreen-reveal'),
        ('Pages', 'island.hidden-pages island.app-usage island.devices-page island.niro-device-page island.world-clocks '
         'island.lyrics-online island.clipboard-history'),
        ('Assistant', 'island.voice-assistant island.voice-provider island.voice-claude-model island.voice-codex-model island.voice-grok-model '
         'island.voice-opencode-model island.voice-agy-model island.voice-speech-model island.voice-language island.bot-shape '
         'island.bot-color island.bot-glow island.voice-keep-chat island.voice-use-selection island.voice-read-notifications'),
        ('AI use and agents', 'island.usage-enabled island.usage-claude island.usage-codex island.usage-grok island.usage-opencode '
         'island.usage-deepseek island.usage-warn island.usage-critical island.agent-alerts-claude island.agent-alerts-codex '
         'island.agent-alerts-opencode'),
        ('Top bar', 'island.hide-top-bar island.top-bar-style island.top-bar-opacity island.top-bar-black-with-windows island.compact-top-bar '
         'island.island-in-top-bar island.notch-depth island.notch-gap'),
        ('Shortcuts', 'island.dictation-shortcut island.super-v island.shortcut-music island.shortcut-notifications island.shortcut-focus island.shortcut-reminders '
         'island.shortcut-shelf island.shortcut-calendar island.shortcut-apps island.shortcut-devices island.shortcut-power '
         'island.shortcut-controls island.shortcut-system island.shortcut-usage island.shortcut-meeting island.shortcut-agents island.shortcut-commands'),
    ]),
    'Dock': ([('dock.icon-size', 'Icon size'), ('dock.dock-position', 'Place'),
         ('dock.auto-hide', 'Hide when not in use'), ('dock.magnification-enabled', 'Grow under the pointer')], [
        ('Icons', 'dock.icon-theme dock.icon-style dock.icon-color dock.magnification-scale dock.magnification-falloff dock.icon-quality '
         'dock.bounce-on-launch dock.running-indicators dock.running-indicator-style'),
        ('Colour and glass', 'dock.dock-style dock.dock-opacity dock.dock-background-color dock.dock-blur-enabled dock.dock-border-radius '
         'dock.dock-padding dock.icon-spacing dock.custom-css'),
        ('Showing and hiding', 'dock.hide-when-maximized dock.fullscreen-reveal dock.hide-system-dock dock.animation-duration dock.show-threshold'),
        ('Apps and previews', 'dock.show-applications-button dock.show-applications-button-position dock.app-button-icon dock.show-running-apps '
         'dock.drag-reorder dock.minimized-in-dock dock.dock-workspace-mode dock.window-previews dock.preview-scale '
         'dock.media-controls dock.media-indicator'),
        ('Folders and Trash', 'dock.stack-downloads dock.stack-files dock.download-active-seconds dock.stack-trash dock.stack-custom '
         'dock.stack-documents'),
        ('Shortcuts', 'dock.enable-keyboard-nav dock.toggle-dock dock.focus-app'),
    ]),
    'Windows': ([('corners.global-rounded-corner-settings.borderRadius', 'Rounded corners'), ('blur.enable-all', 'Glass behind windows'),
         ('tile.enabled', 'Arrange windows side by side'), ('tile.gap-inner', 'Space between windows')], [
        ('Tiling', 'tile.layout tile.gap-outer tile.master-factor tile.column-width tile.animate tile.floating-apps tile.monitor-recovery'),
        ('Corners and shadow', 'corners.global-rounded-corner-settings.enabled corners.global-rounded-corner-settings.keepRoundedCorners.maximized '
         'corners.global-rounded-corner-settings.keepRoundedCorners.fullscreen '
         'corners.skip-libadwaita-app corners.skip-libhandy-app corners.border-width corners.blacklist corners.shadows'),
        ('Blur behind windows', 'windows.opacity windows.blur windows.blur-strength blur.whitelist blur.blacklist blur.dynamic-opacity '
         'blur.unblur-when-fullscreen blur.blur-menus blur.blur-on-overview'),
        ('Window rules', 'tile.rules-engine tile.advanced-rules'),
        ('At login', 'island.restore-session island.restore-positions island.restore-session-delay island.restore-session-exclude'),
        ('Shortcuts', 'niro.switcher-shortcut tile.shortcut-toggle tile.shortcut-layout tile.shortcut-promote tile.shortcut-float '
         'tile.shortcut-grow tile.shortcut-shrink tile.shortcut-switcher tile.shortcut-focus-left tile.shortcut-focus-right '
         'tile.shortcut-focus-up tile.shortcut-focus-down tile.shortcut-swap-left tile.shortcut-swap-right tile.shortcut-swap-up '
         'tile.shortcut-swap-down'),
    ]),
    'Search': ([('niro.search-shortcut', 'Opens with'), ('niro.search-language', 'Language of answers'),
         ('niro.tools-above-apps', 'Show answers above apps'), ('emoji.emoji-keybind', 'Emoji open with')], [
        ('Answers and tools', 'niro.world-clock-cities niro.weather-days niro.widgets-in-search niro.audio-router niro.universal-hud '
         'niro.kill-protected niro.ha-url'),
        ('Emoji', 'emoji.active-keybind emoji.always-show emoji.window-location emoji.position emoji.nbcols emoji.emojisize '
         'emoji.recent-rows emoji.paste-on-select emoji.keep-open emoji.copy-on-close'),
        ('Screenshots', 'niro.snip-shortcut niro.snip-history niro.snip-history-keep niro.snip-upload-url'),
        ('Clipboard and shelf', 'niro.smart-clipboard niro.smart-clipboard-minutes niro.shelf-collections'),
        ('Suggestions and automation', 'niro.adaptive-suggestions niro.adaptive-live island.game-mode niro.flow-events'),
        ('Privacy and permissions', 'niro.permissions-enforced niro.privacy-dashboard niro.privacy-history niro.perf-recording'),
    ]),
}
# Titles that say it more plainly than the schema's own. The old one stays searchable (`was`).
TITLES = {
    'dock.magnification-falloff': 'How far the growing reaches',
    'dock.show-threshold': 'How close to the edge to point',
    'dock.icon-quality': 'Sharper icons',
    'dock.dock-workspace-mode': 'Show running apps from',
    'corners.skip-libadwaita-app': 'Leave apps that round themselves',
    'island.hide-top-bar': 'Hide the top bar',
    'island.super-v': 'Super V opens',
    'island.voice-agy-model': 'Model Antigravity uses',
    'niro.color-scheme': 'Style of this panel',
    'niro.legacy-global-fade': 'Fade whole windows',
    'niro.universal-hud': 'Let programs show a level',
}

# What a row says under its title, where the schema's text is written for developers. The full text stays in the tooltip when it says more.
HELP = {
    'niro.theme-schedule': 'Or by the clock, at two times you set.',
    'niro.preset': 'A whole set of glass values in one choice.',
    'niro.affect-gtk': 'This panel, and GTK apps once the theme integration is installed.',
    'niro.app-rules': 'What each app gets, as JSON. "Apps with their own look" writes it for you.',
    'dock.icon-size': 'From 16 to 128 pixels.',
    'dock.dock-position': 'The edge of the screen it sits on.',
    'dock.auto-hide': 'It slides away when the pointer leaves, and comes back at the edge.',
    'dock.magnification-enabled': 'Icons get bigger as the pointer passes over them.',
    'dock.magnification-scale': 'How big the icon under the pointer gets. 1 is no growing.',
    'dock.magnification-falloff': 'How far from the pointer icons still grow.',
    'dock.icon-quality': 'Draws icons at 1, 2 or 4 times their size. Sharp screens may raise it by themselves.',
    'dock.bounce-on-launch': 'The icon bounces while its app starts.',
    'dock.running-indicators': 'A small mark under the apps that are open.',
    'dock.running-indicator-style': 'A dot, or two for several windows. Or one bar.',
    'dock.dock-style': 'macOS floats and grows. Windows 11 is a row of small icons at the bottom edge.',
    'dock.background-color': 'What the glass of the dock is tinted with.',
    'dock.dock-blur-enabled': 'Frosted glass behind the dock.',
    'dock.dock-border-radius': 'How round the corners of the dock are.',
    'dock.dock-padding': 'The room between the edge of the dock and its icons.',
    'dock.icon-spacing': 'On top of the 8 pixels there always are.',
    'dock.custom-css': 'A stylesheet of your own for the dock.',
    'dock.animation-duration': 'How long it takes to slide in and out. 0 is at once.',
    'dock.show-threshold': 'How near the pointer has to come to bring the dock back.',
    'dock.show-applications-button': 'A button that opens all your applications.',
    'dock.show-applications-button-position': 'Which end of the dock it stands at.',
    'dock.show-running-apps': 'Apps that are open but not pinned stand in the dock too.',
    'dock.drag-reorder': 'Drag a pinned icon to another place.',
    'dock.dock-workspace-mode': 'Open apps of every workspace, or only of the one you see.',
    'dock.window-previews': 'Point at an icon to see its windows live.',
    'dock.preview-scale': 'How wide each picture is.',
    'dock.media-controls': 'Play and pause in the menu of the app that plays.',
    'dock.media-indicator': 'A note on the icon of the app that plays.',
    'dock.stack-files': 'How many of the newest files a stack lists.',
    'dock.enable-keyboard-nav': 'The shortcuts below work.',
    'dock.toggle-dock': 'Shows or hides the dock.',
    'dock.focus-app': 'Super+1 to Super+0, unless you change them.',
    'corners.border-width': 'A line around every window. 0 is none.',
    'island.top-bar-style': 'See-through, or black so that the island blends into it.',
    'island.usage-deepseek': 'The money left on your account. Its key goes in "Sign in to each AI".',
    'island.voice-provider': 'Auto takes the first one you are signed in to.',
    'island.bot-glow': 'match, classic, or a colour as #rrggbb.',
    'niro.accent': 'The colour of what is on or chosen, in every part of Niro.',
    'niro.opacity': 'How see-through the glass is: 0 is clear, 100 is solid.',
    'niro.universal-enabled': 'Off, every part goes back to its own look. Your settings are kept.',
    'niro.shell-surfaces': 'The same glass on GNOME\'s own surfaces.',
    'island.open-on': 'Resting the pointer on it is enough, or only a click.',
    'island.beside-clock': 'Something else that runs, like a timer beside the music, gets a circle.',
    'island.island-theme': 'Plain black, or clear glass over what is behind it.',
    'island.island-shape': 'Joined to the top of the screen, or floating a little below it.',
    'island.fullscreen-alerts': 'What may show over a game or a video. The rest waits until it closes.',
    'island.alert-bluetooth-battery': 'At 20, 10 and 5 percent, once each.',
    'island.call-activity': 'With mute, and a way back to the call.',
    'niro.notification-hub': 'Counts who sent what, never the title or the text, and only in memory.',
    'island.open-size': '600 pixels wide, or 720 with taller pages.',
    'island.corner-ai': 'How full each plan is, or the money left.',
    'island.corner-own': 'What a program of yours prints, at ~/.config/niro-control/corner.',
    'island.corner-event': 'With a time, within a week. Hidden while you share the screen.',
    'island.widget-clock': 'The time and the day. Drag a widget to move it.',
    'island.weather-city': 'Its name goes to open-meteo.com. Empty, nothing is asked.',
    'island.widget-calendar': 'The month and what comes next. Names are hidden while you share the screen.',
    'island.widget-system': 'Processor, memory, storage, and battery or temperature.',
    'island.clock-date': 'Like "Fri 6", while the island shows the clock alone.',
    'island.clock-format': 'As GNOME\'s own clock, 24 hours, or AM and PM.',
    'island.motion-preset': 'Its springs stay the same. GNOME\'s "reduce animations" turns them all off.',
    'island.island-monitor': 'The main one, the one you are using, or all of them.',
    'island.auto-hide': 'Alerts still show while it is hidden, and pointing at its place brings it back.',
    'island.fullscreen-reveal': 'Move the pointer to the top edge to see it.',
    'island.app-usage': 'Kept for 30 days, on this computer only.',
    'island.niro-device-page': 'Your paired Android phones: battery, notifications and their screens.',
    'island.voice-assistant': 'Answers with the AI you choose, by the shortcut or the mic button.',
    'island.voice-keep-chat': 'Then it starts a new one and deletes the old.',
    'island.voice-read-notifications': 'The last few are sent to the AI with each request.',
    'island.usage-enabled': 'A page with what is left of each plan, and a warning when one runs low.',
    'island.usage-opencode': 'Shows once you sign in with "opencode auth login".',
    'island.agent-alerts-claude': 'Adds a hook to its settings. Off removes it.',
    'island.agent-alerts-codex': 'Adds hooks to its settings. Off removes them.',
    'island.agent-alerts-opencode': 'Adds a small plugin to it. Off removes it.',
    'island.top-bar-black-with-windows': 'While a window reaches the bar, so the wallpaper does not show above it.',
    'island.island-in-top-bar': 'The bar is as tall as the island, so the island never covers a window.',
    'island.notch-gap': 'The bar is a little taller than the island.',
    'island.super-v': 'The clipboard history, the calendar, or nothing.',
    'island.shortcut-power': 'Lock, sleep, log out, restart and shut down.',
    'island.shortcut-controls': 'Volume, brightness, Bluetooth, Wi-Fi and power mode.',
    'island.shortcut-system': 'Processor, memory, temperature and network.',
    'dock.hide-when-maximized': 'It stays on the desktop and over small windows.',
    'dock.fullscreen-reveal': 'Move the pointer to its edge to see it over a game or a video. Off, it stays away there.',
    'dock.hide-system-dock': 'Ubuntu Dock and Dash to Dock are off while this one is on.',
    'dock.minimized-in-dock': 'As a small picture. Click it to bring the window back.',
    'blur.enable-all': 'Off, only the apps listed under "Only blur these" get it.',
    'blur.dynamic-opacity': 'No blur behind the window you are using, so it stays crisp.',
    'corners.global-rounded-corner-settings.enabled': 'Off, only apps with their own rule are rounded.',
    'windows.blur': 'Shows where a window is see-through by itself.',
    'windows.opacity': 'For the island, the dock and search. It does not fade windows.',
    'windows.blur-strength': 'Behind windows and the dock. The island keeps its own.',
    'tile.layout': 'How the windows share the screen.',
    'tile.floating-apps': 'Calculators, pickers and the like, by app id: org.gnome.Calculator.',
    'island.restore-session': 'With their windows where they were, a few seconds after you log in.',
    'niro.widgets-in-search': 'Processor, memory, load and battery, only when you ask.',
    'niro.audio-router': 'Set the volume of one app, or move its sound to another output.',
    'niro.universal-hud': 'Macros and plans can show a message or a level on screen.',
    'emoji.active-keybind': 'Off, it only opens from its icon in the top bar.',
    'emoji.position': 'Search and recent emoji above the rest, or below. From the next login.',
    'emoji.paste-on-select': 'Off, it is only copied and you paste it yourself.',
    'niro.snip-history': 'The last 30, in your data folder. A screenshot can hold private things.',
    'niro.snip-upload-url': 'Where the Upload button sends a picture. Empty is no upload.',
    'niro.smart-clipboard': 'Takes out what looks like a password, a key or a card number, within a minute.',
    'niro.shelf-collections': 'Named lists of files, links and short texts.',
    'niro.adaptive-suggestions': 'One row in Search, like Gaming for a game. Nothing is applied by itself.',
    'island.game-mode': 'Full power, Do Not Disturb and the Gaming profile while a game runs.',
    'niro.flow-events': 'So that a workflow can start from them. Never window titles or text.',
    'niro.permissions-enforced': 'Once or always, for each kind of thing a program wants to do.',
    'niro.privacy-dashboard': 'Type "privacy" to see what uses the microphone, the camera or the screen.',
    'niro.perf-recording': 'A reading every 30 seconds, in memory only.',
}

def build(source, name, k):
    typ = k.get('type')
    default = clean(k.findtext('default'))
    rng = k.find('range'); choices = [c.get('value') for c in k.iter('choice')]
    full = clean(k.findtext('description'))
    it = dict(id=f'{source}.{name}', title=clean(k.findtext('summary')) or label(name), help=first_sentence(full),
              detail=full, source=source, key=name, type=typ, default=default.strip("'\""), unit=UNITS.get(name, ''))
    if name in ENUMS:
        it.update(kind='select', options=[dict(value=i, label=l) for i, l in enumerate(ENUMS[name])])
    elif choices:
        it.update(kind='select', options=[dict(value=c, label=label(c)) for c in choices])
    elif typ == 'b':
        it['kind'] = 'switch'
    elif typ in ('i', 'u', 'x', 'd'):
        lo = hi = None
        if rng is not None: lo, hi = float(rng.get('min')), float(rng.get('max'))
        elif name in RANGES: lo, hi = RANGES[name]
        else:
            m = re.search(r'\((-?\d+)\s*[-–]\s*(\d+)\)', full)
            if m: lo, hi = float(m[1]), float(m[2])
        d = typ == 'd'
        it.update(kind='slider' if name in SLIDERS and lo is not None else 'stepper', digits=2 if d else 0,
                  step=0.05 if d else 1, min=lo if lo is not None else (0 if d else -2147483648),
                  max=hi if hi is not None else (100 if d else 2147483647))
    elif typ == 'as':
        it['kind'] = 'shortcut' if SHORTCUT_KEYS.match(name) else 'list'
    elif typ == 's':
        it['kind'] = 'color' if (name in ('accent', 'tint') or (name.endswith('color') and default.strip("'\"").startswith('#'))) else \
            'textarea' if name in ('custom-css', 'app-rules') else 'text'
    else:
        it['kind'] = 'text'
    if name == 'icon-theme' and source == 'dock':
        it.update(kind='select', options=[dict(value='', label='System default')], dynamic='icon-themes')
    if name in ADVANCED: it['advanced'] = True
    if (source, name) in MANAGED:
        it['managed'] = MANAGED[(source, name)]
    if it['id'] in DEPENDS:
        s, op, v = DEPENDS[it['id']]; it['depends'] = dict(id=s, op=op, **({'value': v} if v else {}), **({'unverified': True} if it['id'] in UNVERIFIED else {}))
    return it

items = []
for name, k in schema_keys('niro').items():
    if name in ('legacy-window-opacity', 'shell-surfaces-backup'): continue   # internal bookkeeping
    items.append(build('niro', name, k))
# Island
for name, k in schema_keys('island').items():
    if name in INTERNAL or re.match(r'(Internal|Deprecated)', clean(k.findtext('summary'))): continue
    items.append(build('island', name, k))
# Dock: Focus app 1 to 10 is one item (ten shortcuts)
for name, k in schema_keys('dock').items():
    if name == 'disabled-system-docks' or re.match(r'(Internal|Deprecated)', clean(k.findtext('summary'))): continue  # the dock's own bookkeeping, and keys no longer used
    if re.match(r'focus-app-(\d+)$', name):
        if name != 'focus-app-1': continue
        it = build('dock', name, k)
        it.update(id='dock.focus-app', key='focus-app', title='Focus app 1 to 10', kind='shortcuts', count=10,
                  help='Focus the Nth app in the dock: Super+1 to Super+0 by default', detail='')
        items.append(it); continue
    items.append(build('dock', name, k))

# Windows: written by hand, over the real keys (the schemas' own texts for them are developer notes)
def win(source, key, title, help='', path=None, kind=None, **extra):
    k = schema_keys(source)[key]
    it = build(source, key, k)
    it.update(title=title, help=help, detail=help)
    if path: it.update(id=f'{source}.{key}.{".".join(path)}', path=path)
    if kind: it['kind'] = kind
    it.update(extra)
    if (source, key) in MANAGED: it.pop('managed', None)
    return it

def managed(niro_key, title, help):
    k = schema_keys('niro')[niro_key]
    it = build('niro', niro_key, k)
    it.update(id=f'windows.{niro_key}', title=title, help=help, detail=help, managed=f'niro.{niro_key}')
    it.pop('depends', None)
    return it

items += [
    managed('blur', 'Blur windows', 'Frosted glass behind application windows. Shared with Look. It shows only where a window is see-through itself (a GTK app with the GTK theme integration, a terminal with its own transparency).'),
    win('blur', 'enable-all', 'Blur every app by default', 'Off: only the apps listed under "Only blur these".'),
    win('blur', 'whitelist', 'Only blur these apps', 'Window classes, used when "every app" is off.', advanced=True),
    win('blur', 'blacklist', 'Never blur these apps', 'Window classes: video players and the like.', advanced=True),
    managed('opacity', 'Glass opacity', 'How see-through the glass of the island, dock and search is. Shared with Look. It does not fade application windows: a window is see-through only if the application draws itself that way.'),
    win('blur', 'dynamic-opacity', 'Keep the focused window opaque', 'On: no blur behind the window you are using, so it stays crisp and costs less. Off: it is blurred like the others.'),
    win('blur', 'unblur-when-fullscreen', 'Unblur full-screen apps', 'No blur behind a full-screen window (a game, a video).'),
    win('blur', 'blur-menus', 'Blur application menus', 'GTK popovers and the like.'),
    win('blur', 'blur-on-overview', 'Blur apps in the overview', 'Keep the blur behind windows while the Overview is open.'),
    managed('blur-strength', 'Blur strength', 'How strong the blur is: the blur radius behind windows and the Shell parts, and the dock. The island keeps its own tuned blur. Shared with Look.'),
]
G = 'global-rounded-corner-settings'
def corner(path, title, kind, typ, default, **extra):
    k = schema_keys('corners')[G]
    it = build('corners', G, k)
    it.update(id=f'corners.{G}.{".".join(path)}', path=path, title=title, help='', detail='', kind=kind, type=typ, default=default)
    it['unit'] = ''
    it.update(extra)
    it.pop('depends', None)
    if kind == 'switch': it.pop('options', None)
    return it
cr = []
cr.append(corner(['enabled'], 'Round window corners', 'switch', 'b', 'true', help='Off: no window is rounded (an application with its own rule in the list keeps its rule).', detail='Off: no window is rounded (an application with its own rule in the list keeps its rule).'))
cr.append(corner(['borderRadius'], 'Corner radius', 'slider', 'u', '12', min=0, max=40, step=1, digits=0, unit='px'))
cr.append(corner(['keepRoundedCorners', 'maximized'], 'Keep corners on maximized windows', 'switch', 'b', 'false'))
cr.append(corner(['keepRoundedCorners', 'fullscreen'], 'Keep corners on full-screen windows', 'switch', 'b', 'false'))
for it in cr[1:]:
    it['depends'] = dict(id=f'corners.{G}.enabled', op='on')
items += cr
items += [
    win('corners', 'skip-libadwaita-app', 'Skip GTK 4 (libadwaita) apps', 'They round their own corners.'),
    win('corners', 'skip-libhandy-app', 'Skip libhandy apps', advanced=True),
    win('corners', 'border-width', 'Border width', advanced=True, kind='stepper', unit='px'),
    win('corners', 'blacklist', 'Never round these apps', 'Window classes.', advanced=True),
]
sh = build('corners', 'focused-shadow', schema_keys('corners')['focused-shadow'])
sh.update(id='corners.shadows', key='focused-shadow', title='Window shadow', help='Focused and unfocused windows: offset, blur, spread and opacity.',
          detail='', kind='dict', advanced=True, fields=['horizontalOffset', 'verticalOffset', 'blurOffset', 'spreadRadius', 'opacity'],
          keys=['focused-shadow', 'unfocused-shadow'], default='', unit='')
items.append(sh)

# Tiling: every key of the tile schema, with the schema's own texts
for name, k in schema_keys('tile').items():
    if name in ('layout-map', 'window-rules'): continue   # data the panel's own pages edit
    items.append(build('tile', name, k))
OPTION_LABELS = {'island.open-on': {'hover': 'Point at it', 'click': 'Click it'}, 'island.beside-clock': {'none': 'None', 'one': 'One', 'two': 'Up to two'}}
LAYOUT_LABELS = {'dwindle': 'Dwindle (BSP)', 'master-left': 'Master left', 'master-right': 'Master right', 'center-master': 'Center master', 'grid': 'Grid',
                 'three-columns': 'Three columns', 'horizontal': 'Horizontal split', 'vertical': 'Vertical split', 'scrolling': 'Scrolling', 'monocle': 'Monocle',
                 'spiral': 'Spiral', 'spiral-right': 'Spiral right', 'master-top': 'Master top', 'center-stage': 'Center stage', 'center-pair': 'Center pair', 'master-grid': 'Master and grid', 'grid-master': 'Grid and master',
                 'wide-grid': 'Wide grid', 'four-columns': 'Four columns', 'accordion': 'Accordion'}
for it in items:
    if it['id'] == 'tile.layout':
        for o in it['options']: o['label'] = LAYOUT_LABELS[o['value']]
    if it['id'] in OPTION_LABELS:
        for o in it['options']: o['label'] = OPTION_LABELS[it['id']][o['value']]
    if it['source'] == 'tile' and it['key'] not in ('enabled', 'shortcut-toggle'):   # (the shortcut is what switches tiling on: it must stay usable while off)
        it['depends'] = dict(id='tile.enabled', op='on')
    if it['id'] == 'tile.floating-apps': it['advanced'] = True
    if it['id'] == 'tile.master-factor': it.update(step=0.05, digits=2)
    if it['id'] == 'tile.column-width': it.update(step=0.05, digits=2)

# The emoji picker (Super+. and Super+;): its keys, with their own titles (the schema's texts are developer notes)
def emoji_item(key, title, help, **extra):
    it = build('emoji', key, schema_keys('emoji')[key])
    it.update(title=title, help=help, detail=help)
    it.update(extra)
    return it
items += [
    emoji_item('emoji-keybind', 'Open the emoji picker', 'Super+. and Super+; by default, as on Windows. Add or change them here.'),
    emoji_item('active-keybind', 'Open with the shortcut', 'Off: the picker only opens from its icon in the top bar.'),
    emoji_item('always-show', 'Show the picker\'s icon', 'The smiley in the top bar. Off: only the shortcut opens it.'),
    emoji_item('window-location', 'Where it opens', 'Under the top bar, or next to the text cursor.', options=[dict(value='top-bar', label='Top bar'), dict(value='cursor', label='At the cursor')]),
    emoji_item('position', 'Order of the pieces', 'Search and the recent row above the emoji, or below them. Takes effect the next time the emoji extension starts (log out and in).', options=[dict(value='top', label='Search on top'), dict(value='bottom', label='Search at the bottom')]),
    emoji_item('nbcols', 'Emoji per row', 'How many emoji fit in a row of the picker.', min=6, max=16, unit=''),
    emoji_item('emojisize', 'Size of the emoji', 'In pixels.', min=18, max=56, unit='px'),
    emoji_item('recent-rows', 'Rows of recent emoji', 'How many rows of the emoji used last are kept above the list.'),
    emoji_item('paste-on-select', 'Paste when one is picked', 'Off: it is only copied, and you paste it yourself.'),
    emoji_item('keep-open', 'Stay open after a pick', 'Pick several in a row.'),
    emoji_item('copy-on-close', 'Copy several at once', 'Right-click or Shift+Enter collects; the whole is copied when the picker closes.'),
]

# ---- the menu and the group of each, from LAYOUT, and the items in the order the panel shows them
by = {i['id']: i for i in items}
assert len(by) == len(items), 'duplicate ids'
places = [(i, menu, group) for menu, (top, groups) in LAYOUT.items() for i, group in [(i, MOST_USED) for i, _ in top] + [(i, g) for g, ids in groups for i in ids.split()]]
assert sorted(p[0] for p in places) == sorted(by), f'not in exactly one place: {set(by) ^ {p[0] for p in places} or "a setting stands twice"}'
short = {i: l for top, _ in LAYOUT.values() for i, l in top}
items = []
for id_, menu, group in places:
    old = by[id_]
    it = dict(id=id_, menu=menu, group=group, **{k: v for k, v in old.items() if k != 'id'})
    if id_ in short: it['label'] = short[id_]
    if id_ in HELP:
        it['help'] = HELP[id_]   # the row says it plainly; the schema's own text stays its tooltip
    if id_ in TITLES: it.update(title=TITLES[id_], was=old['title'])
    items.append(it)

# ---- checks
assert len(items) == 261, f'expected 261 items, got {len(items)}'
for i in items:
    assert '&' not in re.sub(r'&\s', '', i['title'] + i['help']) or '&apos;' not in i['title'], i

# ---- outputs
(ROOT / 'control/src/catalog.ts').write_text(
    '// Generated by scripts/control-panel-items.py from the schemas: do not edit. `make catalog` writes it again.\n'
    "import type {Item} from './types.js';\n\n/** In the order the panel shows them: a part of the desktop, then its groups. */\nexport const CATALOG: Item[] = " + json.dumps(items, indent=1, ensure_ascii=False) + ';\n')

# the search finds settings by their titles: the same list, trimmed, for the shell extension
# What it can change in the row itself also says how: the schema, the type, the range or the choices. Not the preset: the open panel is what carries it out.
def inline(i):
    if i.get('managed') or i.get('path') or i.get('dynamic') or i['id'] == 'niro.preset' or i['kind'] not in ('switch', 'slider', 'stepper', 'select'): return {}
    return {k: i[k] for k in ('source', 'type', 'unit', 'min', 'max', 'step', 'digits', 'options', 'depends') if i.get(k) not in (None, '')}
idx = [dict(id=i['id'], menu=i['menu'], group=i['group'], title=i['title'], help=i['help'], key=i['key'], kind=i['kind'], managed=bool(i.get('managed')),
            **{k: i[k] for k in ('label', 'was') if k in i}, **inline(i)) for i in items]
(ROOT / 'shell/search/settings-index.ts').write_text(
    '// Generated by scripts/control-panel-items.py: do not edit. `make catalog` writes it again.\n'
    "import type {Item} from './types.js';\n\nexport const INDEX = " + json.dumps(idx, indent=1, ensure_ascii=False) + ' as unknown as Item[];\n')

with open(ROOT / 'docs/control-panel-items.csv', 'w', newline='') as f:
    w = csv.writer(f); w.writerow(['menu', 'group', 'item', 'control', 'choices_or_range', 'default', 'help', 'key', 'id'])
    for i in items:
        opts = ' / '.join(str(o['label']) for o in i.get('options', [])) or (f"{i['min']:g}–{i['max']:g}" if 'min' in i and i['min'] > -2147483648 and i['max'] < 2147483647 else '')
        w.writerow([i['menu'], i['group'], i['title'], i['kind'], opts, i['default'], i['help'], i['key'], i['id']])

md = ['# Control panel: every item\n', f'Generated by `scripts/control-panel-items.py`: one row per setting ({len(items)}). The panel builds itself from',
      '`control/src/catalog.ts`, which the same script writes, so this list and the UI cannot drift apart.\n']
for m in LAYOUT:
    md.append(f'\n## {m}\n')
    groups = []
    for i in items:
        if i['menu'] == m and i['group'] not in groups: groups.append(i['group'])
    for g in groups:
        md.append(f'\n### {g}\n\n| Item | Control | Choices / range | Default | Notes |\n|---|---|---|---|---|')
        for i in items:
            if i['menu'] == m and i['group'] == g:
                opts = ' / '.join(str(o['label']) for o in i.get('options', [])) or (f"{i['min']:g}–{i['max']:g}" if 'min' in i and i['min'] > -2147483648 and i['max'] < 2147483647 else '')
                notes = ', '.join(x for x in [('managed in Look' if i.get('managed') else ''), ('advanced' if i.get('advanced') else ''),
                                              (f"needs {i['depends']['id']}" if i.get('depends') else '')] if x)
                md.append(f"| {i['title']} | {i['kind']} | {opts} | {i['default']} | {notes} |")
(ROOT / 'docs/control-panel-items.md').write_text('\n'.join(md) + '\n')
from collections import Counter
print(len(items), 'items;', dict(Counter(i['menu'] for i in items)))
