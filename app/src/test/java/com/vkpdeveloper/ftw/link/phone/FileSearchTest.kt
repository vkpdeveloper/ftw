package com.vkpdeveloper.ftw.link.phone

import com.vkpdeveloper.ftw.link.phone.FileSearch.Hit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSearchTest {
    @Test
    fun `words split on spaces, once each, five at most`() {
        assertEquals(listOf("tax", "2025"), FileSearch.words("  tax   2025 "))
        assertEquals(listOf("Tax"), FileSearch.words("Tax tax TAX"))
        assertEquals(listOf("a", "b", "c", "d", "e"), FileSearch.words("a b c d e f g"))
        assertEquals(emptyList<String>(), FileSearch.words("   "))
    }

    @Test
    fun `like wildcards in a word match themselves`() {
        assertEquals("50\\%\\_off", FileSearch.escapeLike("50%_off"))
        assertEquals("a\\_b", FileSearch.escapeLike("a_b"))
        assertEquals("c\\\\d", FileSearch.escapeLike("c\\d"))
        assertEquals("plain", FileSearch.escapeLike("plain"))
    }

    @Test
    fun `the query matches each word in the name and skips hidden paths`() {
        val (clause, args) = FileSearch.selection(listOf("tax", "50%"), byPath = false)
        assertEquals(
            "_display_name LIKE ? ESCAPE '\\' AND _display_name LIKE ? ESCAPE '\\' AND _data IS NOT NULL AND _data NOT LIKE ?",
            clause,
        )
        assertArrayEquals(arrayOf("%tax%", "%50\\%%", "%/.%"), args)
    }

    @Test
    fun `older phones match the words in the path`() {
        val (clause, args) = FileSearch.selection(listOf("cv"), byPath = true)
        assertEquals("_data LIKE ? ESCAPE '\\' AND _data IS NOT NULL AND _data NOT LIKE ?", clause)
        assertArrayEquals(arrayOf("%cv%", "%/.%"), args)
    }

    @Test
    fun `names must hold every word, in any case`() {
        assertTrue(FileSearch.matches("Tax Return 2025.pdf", listOf("tax", "2025")))
        assertFalse(FileSearch.matches("Tax Return.pdf", listOf("tax", "2025")))
    }

    @Test
    fun `the whole name ranks first, then the start of the name, then the start of a word`() {
        val words = listOf("report")
        assertEquals(0, FileSearch.rank("Report.pdf", words))
        assertEquals(0, FileSearch.rank("report", words))
        assertEquals(1, FileSearch.rank("report-final.pdf", words))
        assertEquals(2, FileSearch.rank("Q3 report.docx", words))
        assertEquals(2, FileSearch.rank("q3_report.docx", words))
        assertEquals(3, FileSearch.rank("myreport.docx", words))
        assertEquals(0, FileSearch.rank("tax return.pdf", listOf("tax", "return")))
    }

    @Test
    fun `best keeps the index's newest-first order among equals and drops hidden names`() {
        val words = listOf("cv")
        val hits = listOf(
            Hit("/s/a/old cv.pdf", "old cv.pdf", 3),
            Hit("/s/a/mycv.pdf", "mycv.pdf", 2),
            Hit("/s/a/CV.pdf", "CV.pdf", 1),
            Hit("/s/a/.cv", ".cv", 4),
            Hit("/s/a/cv-new.doc", "cv-new.doc", 0),
            Hit("/s/a/notes.txt", "notes.txt", 5),
        )
        assertEquals(listOf("CV.pdf", "cv-new.doc", "old cv.pdf", "mycv.pdf"), FileSearch.best(hits, words, 10).map { it.name })
        assertEquals(listOf("CV.pdf", "cv-new.doc"), FileSearch.best(hits, words, 2).map { it.name })
    }

    @Test
    fun `best matches stable ranking for mixed result pages and limits`() {
        val words = listOf("report")
        val names = listOf("report.pdf", "report-final.pdf", "Q3 report.pdf", "myreport.pdf", ".report", "other.pdf")
        val hits = List(400) { index -> Hit("/s/$index", names[(index * 7) % names.size], 400L - index) }
        val ranked = hits.filter { !it.name.startsWith('.') && FileSearch.matches(it.name, words) }
            .withIndex()
            .sortedWith(compareBy({ FileSearch.rank(it.value.name, words) }, { it.index }))
            .map { it.value }
        for (limit in listOf(0, 1, 2, 30, 100, 400, 500)) {
            assertEquals(ranked.take(limit), FileSearch.best(hits, words, limit))
        }
    }
}
