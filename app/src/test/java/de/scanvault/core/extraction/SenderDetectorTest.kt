package de.scanvault.core.extraction

import org.junit.Assert.assertEquals
import org.junit.Test

class SenderDetectorTest {
    private fun sender(vararg lines: String) = SenderDetector.detect(lines.toList())?.first

    @Test fun drvLetterWithPostageIsNotDeutschePost() {
        assertEquals("Deutsche Rentenversicherung", sender(
            "Deutsche Post ⬇ Entgelt bezahlt",
            "Deutsche Rentenversicherung Bund · 10704 Berlin",
            "Herrn Max Mustermann", "Musterstr. 1", "12345 Musterstadt",
            "Ihre Renteninformation",
        ))
    }

    @Test fun postageOnOwnLineAndLogoLater() {
        assertEquals("Deutsche Rentenversicherung", sender(
            "DV 01.25 Deutsche Post",
            "Herrn Max Mustermann", "Musterstr. 1", "12345 Musterstadt",
            "Deutsche Rentenversicherung Knappschaft-Bahn-See",
        ))
        assertEquals("Deutsche Rentenversicherung", sender(
            "Deutsche Post", "Herrn Max Mustermann", "Deutsche Rentenversicherung",
        ))
    }

    @Test fun realDeutschePostLetterStillDetected() {
        assertEquals("Deutsche Post", sender("Deutsche Post AG", "Charles-de-Gaulle-Str. 20", "53113 Bonn", "Ihre Rechnung"))
        assertEquals("Deutsche Post", sender("DHL Paket GmbH", "Sträßchensweg 10", "Rechnung"))
    }
}
