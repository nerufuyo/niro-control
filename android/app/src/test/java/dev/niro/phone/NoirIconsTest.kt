// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright 2027 Niro Control contributors.
package dev.niro.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The icon pack as launchers read it: res/xml/appfilter.xml and drawable.xml, and the same names looked up by the app. */
class NoirIconsTest {
    private val res = File("src/main/res")
    private fun items(file: String): List<Element> = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, "xml/$file"))
        .getElementsByTagName("item").let { all -> (0 until all.length).map { all.item(it) as Element } }

    private val entries = items("appfilter.xml").map { IconMap.entry(it.getAttribute("component")) to it.getAttribute("drawable") }
    private val icons = items("drawable.xml")

    @Test fun everyEntryIsOneALauncherCanRead() {
        assertTrue("an entry is not ComponentInfo{package/activity}", entries.none { it.first == null })
        assertEquals("an entry is there twice", entries.size, entries.map { it.first }.distinct().size)
    }

    @Test fun everyIconNamedIsInTheApp() {
        val files = File(res, "drawable").list()!!.filter { it.startsWith("noir_") }.map { it.removeSuffix(".xml") }.toSet()
        val listed = icons.map { it.getAttribute("drawable") }
        assertEquals("an icon is listed twice", listed.size, listed.toSet().size)
        assertEquals("the list and the drawings differ", files, listed.toSet())
        assertTrue("an entry names an icon that is not listed", files.containsAll(entries.map { it.second }))
        assertTrue("an icon has no name to search for", icons.none { it.getAttribute("name").isBlank() })
    }

    @Test fun anAppThatChangesItsEntryWithTheSeasonKeepsItsIcon() {
        val seasons = listOf("christmas", "eid_fitri", "idul_adha", "imlek", "independence", "new_year", "nyepi", "paskah", "ramadan", "waisak")
        val apps = entries.mapNotNull { it.first }.filter { it.endsWith(".Launcher_christmas") }.map { it.removeSuffix("christmas") }
        assertTrue(apps.isNotEmpty())
        apps.forEach { app -> assertEquals(app, 1, seasons.map { season -> entries.toMap()[app + season] }.distinct().size) }
    }

    @Test fun theNameOfTheEntryComesFirstThenThePackage() {
        val map = IconMap(mapOf("a/.Main" to "noir_a", "a/.Other" to "noir_a", "people/.Contacts" to "noir_contacts", "people/.Dialer" to "noir_phone"), mapOf("b" to "noir_b"))
        assertEquals(IconMap.Found("noir_a", launcher = true), map.find("a", ".Main"))
        assertEquals("a renamed entry", IconMap.Found("noir_a", launcher = false), map.find("a", ".New"))
        assertEquals("known by package only", IconMap.Found("noir_b", launcher = false), map.find("b", ".Main"))
        assertEquals(IconMap.Found("noir_phone", launcher = true), map.find("people", ".Dialer"))
        assertNull("one package with two icons is not guessed at", map.find("people", ".New"))
        assertNull(map.find("c", ".Main"))
    }

    @Test fun otherLinesOfAnAppfilterAreNoEntries() {
        assertEquals("a/a.Main", IconMap.entry("ComponentInfo{a/a.Main}"))
        listOf(null, "", ":BROWSER", "ComponentInfo{a}", "a/a.Main").forEach { assertNull(it, IconMap.entry(it)) }
    }

    @Test fun iconsAreAskedForOneAfterTheOther() {
        val row = InARow(listOf("a", "b", "b", "c"))
        assertEquals("a", row.now)
        row.answered("c"); assertEquals("only its own answer moves it on", "a", row.now)
        row.answered("a"); assertEquals("b", row.now)
        row.silent(); assertNull("c is there already, so that was the last", row.now)
        assertEquals(setOf("b"), row.failed); assertEquals(listOf("b"), row.rest)
        row.answered("b"); assertEquals("a late answer counts", listOf("c", "a", "b"), row.done.toList())
        assertTrue(row.failed.isEmpty() && row.rest.isEmpty())
    }

    @Test fun whenTheVeryFirstIsNotAnsweredTheRestIsNotTried() {
        val row = InARow(listOf("a", "b", "c"))
        row.silent()
        assertNull(row.now); assertEquals(setOf("a"), row.failed); assertEquals(listOf("a", "b", "c"), row.rest)
    }

    @Test fun stoppedItSaysWhatIsLeft() {
        val row = InARow(listOf("a", "b", "c"))
        row.answered("a"); row.stop(); row.answered("b"); row.silent()
        assertNull(row.now); assertEquals("the one on its way may still come", listOf("a", "b"), row.done.toList())
        assertEquals(listOf("c"), row.rest); assertTrue(row.failed.isEmpty())
    }

    /** Icons on a home screen carry this name: another one would leave them there without an app that knows them. */
    @Test fun aShortcutKeepsItsName() = assertEquals("noir:com.example/com.example.Main", NoirIcons.App("com.example", "com.example.Main", "Example", null).shortcut)

    /** HyperOS 4 draws an app's single-colour layer on all its shortcuts, where icons are tinted: every NOIR icon would be Niro's. */
    @Test fun niroHasNoSingleColourLayer() = assertFalse("<monochrome" in File("src/main/res/mipmap-anydpi/ic_launcher.xml").readText())
}
