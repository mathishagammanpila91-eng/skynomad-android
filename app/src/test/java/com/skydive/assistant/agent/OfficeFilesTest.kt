package com.skydive.assistant.agent

import com.skydive.assistant.agent.OfficeFiles.Slide
import com.skydive.assistant.service.UpdateChecker
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.ZipInputStream

/** Also writes the files to build/office, where they can be opened with Excel, PowerPoint, openpyxl or python-pptx. */
class OfficeFilesTest {
    private val out = File("build/office").apply { mkdirs() }
    private fun ByteArray.save(name: String) = also { File(out, name).writeBytes(it) }
    private fun part(file: ByteArray, name: String): String {
        ZipInputStream(ByteArrayInputStream(file)).use { z -> while (true) { val e = z.nextEntry ?: break; if (e.name == name) return z.readBytes().decodeToString() } }
        error("no $name")
    }
    private fun fails(says: String, block: () -> Unit) = try { block(); fail("expected: $says") } catch (e: OfficeFiles.OfficeException) { assertTrue(e.message, says in e.message!!) }

    @Test
    fun excel() {
        var f = OfficeFiles.createXlsx(listOf(listOf("Item", "Cost"), listOf("Rent & <bills>", "45,000"), listOf("Food", "12500.50"), listOf("007", ""))).save("created.xlsx")
        f = OfficeFiles.setCell(f, "B4", "500"); f = OfficeFiles.setCell(f, "AA1", "far"); f = OfficeFiles.setCell(f, "A9", "ලංකා")
        f = OfficeFiles.setCell(f, "B4", "750"); f = OfficeFiles.addRow(f, listOf("Fuel", "3000"))
        val (g, at) = OfficeFiles.addTotal(f, null)
        assertEquals("B11", at)
        val sheet = part(g.save("edited.xlsx"), "xl/worksheets/sheet1.xml")
        assertTrue(sheet, "SUM(B2:B10)" in sheet && "<v>61250.5</v>" in sheet && "Rent &amp; &lt;bills&gt;" in sheet)
        fails("already has a total") { OfficeFiles.addTotal(g, "B") }
        fails("no numbers") { OfficeFiles.addTotal(g, "D") }
        fails("I can only edit") { OfficeFiles.setCell("not a zip".toByteArray(), "A1", "1") }
        OfficeFiles.createXlsx(emptyList()).save("blank.xlsx").let { OfficeFiles.setCell(it, "C2", "hi").save("blank-edited.xlsx") }
    }

    @Test
    fun powerPoint() {
        var f = OfficeFiles.createPptx(listOf(Slide("Healthy Food", listOf("A short guide")), Slide("Why & how", listOf("More energy", "Better sleep")))).save("created.pptx")
        f = OfficeFiles.addSlide(f, Slide("Pricing", listOf("Basic", "Pro"))).let { assertEquals(3, it.second); it.first }
        f = OfficeFiles.setSlideTitle(f, 2, "Our <Plan>").first
        assertEquals(3, OfficeFiles.setSlideTitle(f, -1, "Prices").also { f = it.first }.second)
        f.save("edited.pptx")
        assertEquals(3, OfficeFiles.slideCount(f))
        fails("There is no slide 9") { OfficeFiles.setSlideTitle(f, 9, "x") }
    }

    @Test
    fun versions() {
        assertTrue(UpdateChecker.isNewer("1.4.1", "1.4.0") && UpdateChecker.isNewer("1.10", "1.9.9") && UpdateChecker.isNewer("2.0", "1.4.0"))
        assertFalse(UpdateChecker.isNewer("1.4.0", "1.4.0") || UpdateChecker.isNewer("1.3.9", "1.4.0"))
    }
}
