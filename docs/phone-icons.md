# NOIR icons on the phone

Niro Control for Android is an icon pack too: 190 NOIR icons, white marks on matte black. The Icons tab shows which of
the phone's apps have one, all of them, and how the home screen in use gets them. An icon pack needs no root and no
permission; it is the launcher that draws it, so what is possible depends on the launcher.

Niro cannot see what a launcher did with the icons. It never says that they are applied. The one thing it reports as
done is a shortcut, because the launcher confirms that one. A shortcut's picture is black to its edges, and each launcher
cuts its own shape from it: a circle on a Pixel, for example.

## What works, by launcher

| Home screen | How it gets the icons | Checked |
|---|---|---|
| Lawnchair | Its own settings: **General > Icon style > Niro Control**. Icons opens those settings | Seen with Lawnchair 15 Beta 3 on an emulator |
| Nova | Icons asks it (`com.teslacoilsw.launcher.APPLY_ICON_THEME`), Nova shows its own question | From [Nova's example](https://www.github.com/teslacoil/Example_NovaTheme); not tried |
| Niagara | Icons asks it (`bitpit.launcher.APPLY_ICONS`) | From [Niagara's page for icon packs](https://niagaralauncher.helpscoutdocs.com/article/24-resources-for-icon-pack-developers); not tried |
| Smart Launcher | Icons asks it (`ginlemon.smartlauncher.setGSLTHEME`) | From [Smart Launcher's docs](https://docs.smartlauncher.net/work-with-smart-launcher/icon-packs); not tried |
| Action Launcher | Opened with `apply_icon_pack` | From [its author's note](https://gist.github.com/chrislacy/5646240); not tried |
| Others that take ADW or Nova packs | Their own setting called "Icon pack" | Not tried |
| Xiaomi's own launcher (HyperOS, MIUI) | **No icon packs.** A shortcut per app, or another home screen | Read from the launcher's code, below; not tried on a phone |
| POCO Launcher | The same as Xiaomi's | Reported, below; not read and not tried |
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

**A theme file (.mtz) is not something an app can apply.** The global Themes app (2.15.11.6) opens no `.mtz` file and
offers other apps no way to hand it one. Guides get there through the designer's import screen, a changed region or a
developer account, which change between versions, or through
[an app that needs extra rights](https://play.google.com/store/apps/details?id=com.htetz.zyper). Niro does not offer it.

**A shortcut works, one app at a time.** In the launcher's code:

- It adds the shortcut at once, without a question, and confirms it. Only then does Niro say that it is on the home
  screen.
- New apps may not do so until **Home screen shortcuts** is allowed for them (Security > Permissions, or the app's own
  page). Without it nothing happens, and the app is told nothing. Niro waits three seconds, says so and opens that page.
- The same shortcut is not added twice. Niro says that it is there already.
- It has no small app mark in its corner. A theme may still change its shape.
- It never shows a count or a dot of new messages. The app's first icon keeps those.
- With **With app drawer** chosen for the home screen, the app's first icon can be taken off the home screen and stays
  in the drawer, so the shortcut can take its place. Without a drawer, both icons stay.

**Another home screen changes every icon at once, at a price.** Xiaomi
[turns its swipe gestures off](https://docs.lawnchair.app/troubleshooting/gesture-navigation-issues) while another
launcher is the default and shows the three buttons. Niro says so before it opens the store. Going back is the same
setting: Settings > Home screen > Default launcher.

On other phones the shortcut has the same limits, and some launchers put a small mark of Niro in its corner.

## Where the icons come from

`android/icons/build.py <folder>` turns a folder of SVG files with an index into vector drawables, `drawable.xml` and
`appfilter.xml`; `NoirIconsTest` checks that every icon named is there, that no entry is named twice, and how an app is
matched. Licences and credits are in [`android/NOTICE`](../android/NOTICE) and in the app, under "About these icons".
The set is unofficial: names and logos belong to their owners.
