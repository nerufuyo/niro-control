// SPDX-License-Identifier: AGPL-3.0-or-later
// Niro Control, 2027. See android/NOTICE.
package dev.niro.phone.direct

import org.junit.Assert.assertEquals
import org.junit.Test

class FilesTest {
    @Test fun namesStayInTheirFolderAndReadAsTheyAre() {
        for ((name, safe) in listOf(
            "photo.jpg" to "photo.jpg",
            "../../databases/x.db" to "x.db",
            "/etc/hosts" to "hosts",
            ".." to "file",
            ".nomedia" to "nomedia",
            "folder/" to "file",
            "" to "file",
            "a\u0000b\nc.txt" to "abc.txt",
            "invoice\u202efdp.exe" to "invoicefdp.exe",
            "a\u200bb\u2028c\ufeff.jpg" to "abc.jpg",
            "Foto Liburan 🌴.jpg" to "Foto Liburan 🌴.jpg",
            "👨\u200d👩\u200d👧.png" to "👨\u200d👩\u200d👧.png",
        )) assertEquals(safe, safeName(name))
    }
}
