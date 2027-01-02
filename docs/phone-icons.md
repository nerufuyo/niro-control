# NOIR icons on the phone

Niro Control for Android is an icon pack too: 190 NOIR icons, white marks on matte black. The Icons tab shows which of
the phone's apps have one, all of them, and how the home screen in use gets them. An icon pack needs no root and no
permission; it is the launcher that draws it, so what is possible depends on the launcher.

Niro cannot see what a launcher did with the icons. It never says that they are applied. The one thing it reports as
done is a shortcut, because Android and the launcher confirm that one. A shortcut's picture is black to its edges, and
each launcher cuts its own shape from it: a circle on a Pixel, for example.

## What works, by launcher

| Home screen | How it gets the icons | Checked |
|---|---|---|
| Lawnchair | Its own settings: **General > Icon style > Niro Control**. Icons opens those settings | Seen with Lawnchair 15 Beta 3 on an emulator |
| Nova | Icons asks it (`com.teslacoilsw.launcher.APPLY_ICON_THEME`), Nova shows its own question | From [Nova's example](https://www.github.com/teslacoil/Example_NovaTheme); not tried |
| Niagara | Icons asks it (`bitpit.launcher.APPLY_ICONS`) | From [Niagara's page for icon packs](https://niagaralauncher.helpscoutdocs.com/article/24-resources-for-icon-pack-developers); not tried |
| Smart Launcher | Icons asks it (`ginlemon.smartlauncher.setGSLTHEME`) | From [Smart Launcher's docs](https://docs.smartlauncher.net/work-with-smart-launcher/icon-packs); not tried |
| Action Launcher | Opened with `apply_icon_pack` | From [its author's note](https://gist.github.com/chrislacy/5646240); not tried |
| Others that take ADW or Nova packs | Their own setting called "Icon pack" | Not tried |
| Xiaomi's own launcher (HyperOS, MIUI) | **No icon packs.** All the icons in one go, as shortcuts: **Icons > Use these icons** | Read from the launcher's code, below, and tried with a stand-in for it on an emulator; not yet on a phone |
| POCO's launcher (`com.mi.android.globallauncher`) | The same as Xiaomi's | It names the same doors for shortcuts; its code is not read, and it is not tried |
| Pixel Launcher | **No icon packs.** A shortcut per app, or another home screen | Shortcut seen on an emulator |

A launcher finds an icon by the exact name of an app's entry ("package/activity") in
[`appfilter.xml`](../android/app/src/main/res/xml/appfilter.xml). Apps rename their entries now and then, and a few
entries in the list are not confirmed. Where the name does not match but the package does, Icons says that a pack may
miss this version of the app; its shortcut works, because it goes by package. After an update of Niro a launcher may show
its new icons only once it starts again (seen with Lawnchair).

## HyperOS, without root

**The system launcher takes no icon packs.** `com.miui.home` RELEASE-5.39.40.11719 (HyperOS 2) looks for neither ADW nor
Nova packs, and has no setting for them. It takes icons from Xiaomi's Themes app only. POCO Launcher took packs at
first and [dropped them with version 4.0](https://www.notebookcheck.net/Poco-exclusive-Poco-Launcher-4-0-gets-updated.747284.0.html),
with Themes in their place; with HyperOS 4 it
[gives way to Xiaomi's](https://www.gizchina.com/poco/poco-launcher-officially-dead-hyperos-4-forces-all-devices-to-one-interface).
Icons treats both alike.

**A theme of one's own is closed.** The phone looks after its themes itself: some 30 minutes after a start and then every
two hours `miui.drm` checks each part of the theme in use, the icons too, and takes back what comes without a rights file
signed by Xiaomi. So no way of putting a `.mtz` there lasts. The global Themes app (2.15.11.6) opens no `.mtz` file, has no
import screen and offers other apps no way to hand it one. What is left is Xiaomi's theme store, and its
[rules for designers](https://in.zhuti.designer.intl.xiaomi.com/tutorial/audit) forbid trademarks and ask for copyright
papers, which a set of other companies' marks cannot give. Niro does not get around that check.

**Shortcuts work, all in one go.** Every app with a NOIR icon is ticked, what is not wanted is unticked, and one key puts
the rest on the home screen. In the launcher's code:

- It adds a shortcut at once, without a question, and confirms it once it is in its place. Only then does Niro count it.
  Niro asks for the next one after that, in the order of its page, and only while the page is in sight.
- Each goes after the last icon on the last page that has any, and a full page is followed by a new one, up to 30 pages.
  An app cannot ask for a folder or a page.
- New apps may not do so until **Home screen shortcuts** is allowed for them (Security > Permissions, or the app's own
  page). Without it nothing happens, and the app is told nothing. Niro looks at that switch first, says what it is for and
  opens its page. When the launcher does not answer even for the first icon, Niro stops and says so.
- The same shortcut is not added twice, and Android's limit of 100 counts only those that are not on the home screen.
- It has no small app mark in its corner. A theme may still change its shape.
- It never shows a count or a dot of new messages. The app's first icon keeps those.

**The apps' first icons.** With **With app drawer** chosen for the home screen they can be taken off it and stay in the
drawer: pinch the home screen, tick them, **Remove**. In **Classic** an app's icon goes only with the app, so there a folder
is the place for them. Choose this before adding the icons: after a change the launcher sets its pages anew, and it puts
the shortcuts back in an order of its own.

**Taking them away.** **Remove all NOIR icons**, on the same page, asks the launcher for it and counts what Android says is
gone. One alone: hold it, **Remove**. They go with Niro too when it is uninstalled.

**Another home screen** would change every icon at once, but Xiaomi
[turns its swipe gestures off](https://docs.lawnchair.app/troubleshooting/gesture-navigation-issues) while another
launcher is the default. Icons does not suggest one there.

On other phones the shortcut has the same limits, and some launchers put a small mark of Niro in its corner.

## Where the icons come from

`android/icons/build.py <folder>` turns a folder of SVG files with an index into vector drawables, `drawable.xml` and
`appfilter.xml`; `NoirIconsTest` checks that every icon named is there, that no entry is named twice, and how an app is
matched. Licences and credits are in [`android/NOTICE`](../android/NOTICE) and in the app, under "About these icons".
The set is unofficial: names and logos belong to their owners.
