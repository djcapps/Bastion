package com.bastion.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MarkImportTest {
    @Test fun preservesDistinctGlyphsAndExpandsTabsAtStops() {
        assertEquals(" /\\ |> \n!=      ⠿", MarkImport.clean(" /\\ |> \r\n!=\t⠿\n"))
    }

    @Test fun acceptsSgrButRejectsCursorMovementAndOsc() {
        assertEquals("##", MarkImport.clean("\u001b[38;2;12;34;56m##\u001b[0m"))
        assertThrows(IllegalArgumentException::class.java) { MarkImport.clean("##\u001b[2J") }
        assertThrows(IllegalArgumentException::class.java) { MarkImport.clean("##\u001b]52;c;AAAA\u0007") }
    }

    @Test fun boundsRenderedGridAfterTabExpansion() {
        assertThrows(IllegalArgumentException::class.java) { MarkImport.clean("#".repeat(161)) }
        assertThrows(IllegalArgumentException::class.java) { MarkImport.clean("#\n".repeat(65)) }
        assertThrows(IllegalArgumentException::class.java) { MarkImport.clean("\t".repeat(21) + "#") }
    }
}
