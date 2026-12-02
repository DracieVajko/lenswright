package eu.dracievajko.lenswright

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogueParserTest {

    @Test
    fun parsesAliasesAndDropsDuplicates() {
        val rows = AliasParser.parse(
            """
            {"aliases":[
              {"local_id":"local-a","catalogue_id":"cat-a","platform":"android","relation":"variant"},
              {"local_id":"local-a","catalogue_id":"cat-b","platform":"android","relation":"exact"},
              {"local_id":"x","catalogue_id":"","platform":"pc"}
            ]}
            """.trimIndent(),
        )
        assertEquals(1, rows.size)
        assertEquals("cat-a", rows.single().catalogueId)
        assertEquals("variant", rows.single().relation)
    }

    @Test
    fun parsesCatalogueMetadataAndKeepsUnknownsNull() {
        val rows = CatalogueParser.parse(
            """
            {"records":[
              {"id":"demo","name":"Demo","category":"image_generation","tier":"s",
               "role":"test","download_gb":2.0,"free_ram_target_gb":null,
               "runtime":"Local Diffusion","license":"MIT","download_url":"https://example.invalid/demo"},
              {"id":"demo","name":"Duplicate","category":"other","tier":"C"}
            ]}
            """.trimIndent(),
        )
        assertEquals(1, rows.size)
        val row = rows.single()
        assertEquals("S", row.tier)
        assertTrue(row.catalogueOnly)
        assertFalse(row.installable)
        assertNull(row.freeRamTargetGb)
        assertEquals(2.0, row.downloadGb!!, 0.0001)
    }
}
