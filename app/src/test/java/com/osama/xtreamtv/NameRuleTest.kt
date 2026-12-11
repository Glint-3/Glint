package com.osama.xtreamtv

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The name keys of a fixed list of names. The shared library's keys are made with this rule on the
 * laptop; if a key changes, every TV with the old library would match differently. When this test
 * fails after a change to Versions.clean / TextRules.fold, raise Harvest.NAME_RULE_VERSION, then
 * update the keys below (and rebuild the library's keys: keeper/keys.py).
 */
class NameRuleTest {
    private val golden = linkedMapOf(
        "EN - The Matrix (1999) 4K" to KEY_MATRIX,
        "The.Island.2005" to KEY_ISLAND,
        "Pam &amp; Tommy" to KEY_PAM,
        "Amélie" to KEY_AMELIE,
        "Blade Runner 2049 4K" to KEY_BLADE,
        "It: Chapter Two" to KEY_IT,
        "Fast & Furious 7" to KEY_FAST,
        "بيت الروبي" to KEY_ROBI,
        "Shelby Oaks 2024 Multi Vfq 1080p Web Dl H265 Sla" to KEY_SHELBY,
        "Luca لوكا" to KEY_LUCA,
    )

    @Test fun keysOfTheGoldenNamesNeverChangeWithoutANewVersion() {
        val got = golden.keys.associateWith { Harvest.nameKey("MOVIE", it) }
        assertEquals("Name keys changed: raise Harvest.NAME_RULE_VERSION (now ${Harvest.NAME_RULE_VERSION}) and update NameRuleTest.\n$got", golden, got)
    }

    @Test fun theVersionIsTheOneTheseKeysWereWrittenFor() {
        assertEquals(1, Harvest.NAME_RULE_VERSION)
    }

    companion object {
        const val KEY_MATRIX = "MOVIE|the matrix"
        const val KEY_ISLAND = "MOVIE|the island 2005"
        const val KEY_PAM = "MOVIE|pam and tommy"
        const val KEY_AMELIE = "MOVIE|amelie"
        const val KEY_BLADE = "MOVIE|blade runner 2049"
        const val KEY_IT = "MOVIE|it chapter two"
        const val KEY_FAST = "MOVIE|fast and furious 7"
        const val KEY_ROBI = "MOVIE|بيت الروبي"
        const val KEY_SHELBY = "MOVIE|shelby oaks"
        const val KEY_LUCA = "MOVIE|luca لوكا"
    }
}
