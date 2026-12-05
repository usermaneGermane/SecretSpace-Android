package secretspace.core

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The README's Compatibility section is the one in the PC and server
 * repositories (their tests/test_compatibility.py holds the same hash), and
 * its Android table says what this app does.
 */
class CompatibilityTest {
    private val sectionSha256 = "5234fbb8b70df8c5bdd2466bba7a917535475765bffae13af6563355d1371bd6"

    private fun readme(): String {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "README.md").isFile) dir = dir.parentFile
        return File(dir ?: error("no README.md above the tests"), "README.md").readText()
    }

    private fun section(): String {
        val text = readme()
        val start = text.indexOf("<!-- compatibility:start")
        val end = text.indexOf("<!-- compatibility:end -->")
        assertTrue(start >= 0 && end > start, "no Compatibility section")
        return text.substring(start, end) + "<!-- compatibility:end -->\n"
    }

    private fun covers(cell: String, version: List<Int>): Boolean {
        val numbers = Regex("""(\d+)\.(\d+)""").findAll(cell)
            .map { listOf(it.groupValues[1].toInt(), it.groupValues[2].toInt()) }.toList()
        if (numbers.isEmpty()) return false
        val cmp = Comparator<List<Int>> { a, b -> if (a[0] != b[0]) a[0] - b[0] else a[1] - b[1] }
        if (cell.endsWith("and newer")) return cmp.compare(version, numbers[0]) >= 0
        return cmp.compare(numbers[0], version) <= 0 && cmp.compare(version, numbers.last()) <= 0
    }

    @Test fun theSectionIsTheOneInTheOtherRepositories() {
        val bytes = MessageDigest.getInstance("SHA-256").digest(section().toByteArray(Charsets.UTF_8))
        assertEquals(sectionSha256, bytes.joinToString("") { "%02x".format(it) })
    }

    @Test fun thisAppIsInTheAndroidTableWithTheServerItAsksFor() {
        val lines = section().lines()
        val from = lines.indexOfFirst { it.startsWith("| Android app |") }
        assertTrue(from >= 0, "no Android table")
        val rows = lines.drop(from + 2).takeWhile { it.startsWith("|") }
            .map { it.trim('|').split("|").map(String::trim) }
        val own = AppVersion.VERSION.split(".").take(2).map(String::toInt)
        val row = rows.filter { covers(it[0], own) }
        assertEquals(1, row.size, "this version has no row (or two)")
        assertEquals(AccountServer.MIN_SERVER, row[0][1])
        assertTrue(covers("0.13 and newer", listOf(1, 0)) && !covers("0.1 \u2013 0.12", listOf(0, 13)))
    }
}
