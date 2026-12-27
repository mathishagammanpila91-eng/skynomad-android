package com.skydive.assistant.agent

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/**
 * Creates and edits real .xlsx and .pptx files (a zip of XML parts). Only the touched parts are rewritten,
 * so charts, pictures and formatting in the user's file stay as they are. Android-free and unit-tested.
 */
object OfficeFiles {
    class OfficeException(message: String) : Exception(message)
    data class Slide(val title: String, val bullets: List<String> = emptyList())

    private const val MAX_BYTES = 80L * 1024 * 1024
    private const val NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val NS_PKG = "http://schemas.openxmlformats.org/package/2006"
    private const val HEAD = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""

    // ---- Zip and XML ----

    private fun unzip(bytes: ByteArray): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        var total = 0L
        runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(16_384)
                    while (true) {
                        val n = zip.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_BYTES) throw OfficeException("That file is too big for me to edit.")
                        buf.write(chunk, 0, n)
                    }
                    out[e.name] = buf.toByteArray()
                }
            }
        }.onFailure { throw it as? OfficeException ?: OfficeException("I couldn't read that file.") }
        // Old .xls/.ppt and password-protected files are not zips at all.
        if ("[Content_Types].xml" !in out) throw OfficeException("I can only edit .xlsx and .pptx files without a password.")
        return out
    }

    private fun zip(parts: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            parts.entries.sortedBy { it.key != "[Content_Types].xml" }.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun parse(data: ByteArray?): Document {
        data ?: throw OfficeException("Something is missing inside that file.")
        // Office never writes a DOCTYPE; one here could only be an attempt to pull in other files.
        if (String(data, 0, minOf(data.size, 2_000), Charsets.UTF_8).contains("<!DOCTYPE", true)) throw OfficeException("I can't safely open that file.")
        // Not namespace-aware on purpose: prefixes then survive untouched when the part is written back.
        return runCatching { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(data)) }
            .getOrElse { throw OfficeException("I couldn't read that file.") }
    }

    private fun Document.bytes(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((HEAD + "\n").toByteArray())
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        }.transform(DOMSource(documentElement), StreamResult(out))
        return out.toByteArray()
    }

    private val Node.local: String get() = nodeName.substringAfter(':')
    private fun Element.kids(name: String? = null): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }.filter { name == null || it.local == name }
    private fun Element.kid(name: String): Element? = kids(name).firstOrNull()
    private fun Element.all(name: String): List<Element> = kids().flatMap { (if (it.local == name) listOf(it) else emptyList()) + it.all(name) }
    private fun Element.add(name: String, before: Node? = null): Element {
        val prefix = nodeName.substringBefore(':', "")
        val e = ownerDocument.createElement(if (prefix.isEmpty()) name else "$prefix:$name")
        insertBefore(e, before)
        return e
    }
    private fun Element.relId(): String {
        for (i in 0 until attributes.length) attributes.item(i).let { if (it.nodeName.endsWith(":id")) return it.nodeValue }
        return ""
    }

    /** Relationship id -> full part name, for the part at [owner]. */
    private fun rels(parts: Map<String, ByteArray>, owner: String): Map<String, String> {
        val dir = owner.substringBeforeLast('/', "")
        val file = "$dir/_rels/${owner.substringAfterLast('/')}.rels".trimStart('/')
        val data = parts[file] ?: return emptyMap()
        return parse(data).documentElement.kids("Relationship").associate { it.getAttribute("Id") to resolve(dir, it.getAttribute("Target")) }
    }

    private fun resolve(dir: String, target: String): String {
        if (target.startsWith("/")) return target.drop(1)
        val path = ArrayDeque(dir.split('/').filter { it.isNotEmpty() })
        target.split('/').forEach { if (it == "..") path.removeLastOrNull() else if (it != ".") path.addLast(it) }
        return path.joinToString("/")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")

    // ---- Excel ----

    private val number = Regex("""-?\d+(?:\.\d+)?|-?\d{1,3}(?:,\d{3})+(?:\.\d+)?""")
    private fun numberOrNull(s: String): String? = s.trim().takeIf { number.matches(it) && !Regex("0\\d+").matches(it) }?.replace(",", "")

    private fun colIndex(ref: String): Int = ref.takeWhile { it.isLetter() }.uppercase().fold(0) { a, c -> a * 26 + (c - 'A' + 1) }
    private fun colName(index: Int): String {
        var i = index
        val s = StringBuilder()
        while (i > 0) { s.insert(0, 'A' + (i - 1) % 26); i = (i - 1) / 26 }
        return s.toString()
    }
    private fun rowIndex(ref: String): Int = ref.dropWhile { it.isLetter() }.toInt()

    /** The first row becomes the header. Values starting with "=" become formulas. */
    fun createXlsx(rows: List<List<String>>): ByteArray {
        val width = rows.maxOfOrNull { it.size } ?: 0
        val sheet = buildString {
            append(HEAD).append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
            append("""<sheetViews><sheetView workbookViewId="0">""")
            if (rows.size > 1) append("""<pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" state="frozen"/>""")
            append("</sheetView></sheetViews>")
            if (width > 0) {
                append("<cols>")
                for (c in 0 until width) {
                    val w = rows.maxOf { it.getOrElse(c) { "" }.let { v -> if (v.startsWith("=")) 8 else v.length } }.coerceIn(8, 48) + 3
                    append("""<col min="${c + 1}" max="${c + 1}" width="$w" customWidth="1"/>""")
                }
                append("</cols>")
            }
            append("<sheetData>")
            rows.forEachIndexed { r, row ->
                append("""<row r="${r + 1}">""")
                row.forEachIndexed { c, v ->
                    val at = """r="${colName(c + 1)}${r + 1}" s="${if (r == 0 && rows.size > 1) 1 else 0}""""
                    val n = numberOrNull(v)
                    when {
                        v.isBlank() -> Unit
                        v.startsWith("=") && v.length > 1 -> append("<c $at><f>${esc(v.drop(1))}</f></c>")
                        n != null -> append("<c $at><v>$n</v></c>")
                        else -> append("""<c $at t="inlineStr"><is><t xml:space="preserve">${esc(v)}</t></is></c>""")
                    }
                }
                append("</row>")
            }
            append("</sheetData></worksheet>")
        }
        val main = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        return zip(
            linkedMapOf(
                "[Content_Types].xml" to """$HEAD<Types xmlns="$NS_PKG/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="$main.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="$main.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="$main.styles+xml"/></Types>""",
                "_rels/.rels" to """$HEAD<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
                "xl/workbook.xml" to """$HEAD<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="$NS_R"><bookViews><workbookView/></bookViews><sheets><sheet name="Sheet1" sheetId="1" r:id="rId1"/></sheets><calcPr calcId="191029" fullCalcOnLoad="1"/></workbook>""",
                "xl/_rels/workbook.xml.rels" to """$HEAD<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="$NS_R/styles" Target="styles.xml"/></Relationships>""",
                "xl/styles.xml" to """$HEAD<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><color rgb="FFFFFFFF"/><name val="Calibri"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FF1D4ED8"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="2"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/></cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>""",
                "xl/worksheets/sheet1.xml" to sheet
            ).mapValues { it.value.toByteArray() }
        )
    }

    fun setCell(file: ByteArray, cell: String, value: String): ByteArray = editSheet(file) { data ->
        if (colIndex(cell) > 16_384 || rowIndex(cell) !in 1..1_048_576) throw OfficeException("There is no cell $cell.")
        write(cellAt(data, cell), value)
    }

    fun addRow(file: ByteArray, values: List<String>): ByteArray = editSheet(file) { data ->
        val last = lastRow(data)
        values.forEachIndexed { i, v ->
            val c = cellAt(data, "${colName(i + 1)}${last + 1}")
            find(data, i + 1, last)?.getAttribute("s")?.takeIf { it.isNotEmpty() && last > 1 }?.let { c.setAttribute("s", it) }
            write(c, v)
        }
    }

    /** Returns the new file and the cell that now holds the total. */
    fun addTotal(file: ByteArray, column: String?): Pair<ByteArray, String> {
        var at = ""
        val out = editSheet(file) { data ->
            val cells = data.kids("row").flatMap { it.kids("c") }
            val numbers = cells.mapNotNull { c -> value(c)?.let { c.getAttribute("r") to it } }
            val col = column?.let { colIndex(it) } ?: numbers.maxOfOrNull { colIndex(it.first) } ?: throw OfficeException("I couldn't find any numbers to add up.")
            val inCol = numbers.filter { colIndex(it.first) == col }.sortedBy { rowIndex(it.first) }
            if (inCol.isEmpty()) throw OfficeException("Column ${colName(col)} has no numbers to add up.")
            val bottom = cells.filter { colIndex(it.getAttribute("r")) == col && it.kids().isNotEmpty() }.maxBy { rowIndex(it.getAttribute("r")) }
            if (bottom.kid("f")?.textContent.orEmpty().startsWith("SUM(", true)) {
                throw OfficeException("Column ${colName(col)} already has a total in ${bottom.getAttribute("r")}.")
            }
            at = "${colName(col)}${rowIndex(bottom.getAttribute("r")) + 1}"
            val total = cellAt(data, at)
            bottom.getAttribute("s").takeIf { it.isNotEmpty() }?.let { total.setAttribute("s", it) }
            write(total, "=SUM(${inCol.first().first}:${inCol.last().first})")
            // The result is stored too, so previews that don't calculate still show it.
            total.add("v").textContent = inCol.sumOf { it.second.toBigDecimal() }.stripTrailingZeros().toPlainString()
            // Label the total when the cell on its left is free.
            if (col > 1 && find(data, col - 1, rowIndex(at)) == null) write(cellAt(data, "${colName(col - 1)}${rowIndex(at)}"), "Total")
        }
        return out to at
    }

    private fun value(c: Element): Double? =
        if (c.getAttribute("t").let { it.isEmpty() || it == "n" }) c.kid("v")?.textContent?.toDoubleOrNull() else null

    private fun lastRow(data: Element): Int =
        data.kids("row").filter { r -> r.kids("c").any { it.kids().isNotEmpty() } }.maxOfOrNull { it.getAttribute("r").toInt() } ?: 0

    private fun find(data: Element, col: Int, row: Int): Element? =
        data.kids("row").firstOrNull { it.getAttribute("r") == "$row" }?.kids("c")?.firstOrNull { it.getAttribute("r") == "${colName(col)}$row" }

    private fun cellAt(data: Element, ref: String): Element {
        val r = rowIndex(ref)
        val rows = data.kids("row")
        // Rows and cells must stay in order or Excel calls the file damaged.
        val row = rows.firstOrNull { it.getAttribute("r").toInt() == r }
            ?: data.add("row", rows.firstOrNull { it.getAttribute("r").toInt() > r }).apply { setAttribute("r", "$r") }
        val cells = row.kids("c")
        return cells.firstOrNull { it.getAttribute("r") == ref }
            ?: row.add("c", cells.firstOrNull { colIndex(it.getAttribute("r")) > colIndex(ref) } ?: row.kid("extLst")).apply {
                setAttribute("r", ref)
                row.removeAttribute("spans")
            }
    }

    private fun write(c: Element, value: String) {
        if (c.kid("f")?.hasAttribute("ref") == true) throw OfficeException("Other cells depend on the formula in ${c.getAttribute("r")}, so I left it alone.")
        while (c.firstChild != null) c.removeChild(c.firstChild)
        c.removeAttribute("t")
        c.removeAttribute("cm")
        val n = numberOrNull(value)
        when {
            value.startsWith("=") && value.length > 1 -> c.add("f").textContent = value.drop(1)
            n != null -> c.add("v").textContent = n
            else -> {
                c.setAttribute("t", "inlineStr")
                c.add("is").add("t").apply { setAttribute("xml:space", "preserve"); textContent = value }
            }
        }
    }

    /** Edits the sheet that was on screen when the file was last saved. */
    private fun editSheet(file: ByteArray, edit: (Element) -> Unit): ByteArray {
        val parts = unzip(file)
        val bookPath = rels(parts, "").values.firstOrNull { it.endsWith("workbook.xml") } ?: "xl/workbook.xml"
        val book = parse(parts[bookPath])
        val root = book.documentElement
        val active = root.kid("bookViews")?.kid("workbookView")?.getAttribute("activeTab")?.toIntOrNull() ?: 0
        val sheets = root.kid("sheets")?.kids("sheet").orEmpty()
        val sheet = sheets.getOrNull(active) ?: sheets.firstOrNull() ?: throw OfficeException("That file has no sheets.")
        val path = rels(parts, bookPath)[sheet.relId()] ?: throw OfficeException("I couldn't find the sheet in that file.")
        val doc = parse(parts[path])
        edit(doc.documentElement.kid("sheetData") ?: throw OfficeException("That sheet can't be edited."))
        parts[path] = doc.bytes()

        // Excel rebuilds the calculation order itself; a stale one makes it report the file as damaged.
        val chain = parts.keys.firstOrNull { it.endsWith("/calcChain.xml") }
        if (chain != null) {
            parts.remove(chain)
            val types = parse(parts["[Content_Types].xml"])
            types.documentElement.kids("Override").filter { it.getAttribute("PartName") == "/$chain" }.forEach { it.parentNode.removeChild(it) }
            parts["[Content_Types].xml"] = types.bytes()
            val relPath = "${bookPath.substringBeforeLast('/')}/_rels/${bookPath.substringAfterLast('/')}.rels"
            val r = parse(parts[relPath])
            r.documentElement.kids("Relationship").filter { it.getAttribute("Target").endsWith("calcChain.xml") }.forEach { it.parentNode.removeChild(it) }
            parts[relPath] = r.bytes()
        }
        val calc = root.kid("calcPr") ?: run {
            val after = listOf("oleSize", "customWorkbookViews", "pivotCaches", "smartTagPr", "smartTagTypes", "webPublishing", "fileRecoveryPr", "webPublishObjects", "extLst")
            root.add("calcPr", root.kids().firstOrNull { it.local in after })
        }
        calc.setAttribute("fullCalcOnLoad", "1")
        parts[bookPath] = book.bytes()
        return zip(parts)
    }

    // ---- PowerPoint ----

    private const val NS_P = """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="$NS_R" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main""""
    private const val PML = "application/vnd.openxmlformats-officedocument.presentationml"
    private const val GROUP = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>"""

    private fun shape(id: Int, name: String, ph: String, box: String = "", text: String = "", body: String = "<a:bodyPr/>", list: String = "<a:lstStyle/>") =
        """<p:sp><p:nvSpPr><p:cNvPr id="$id" name="$name"/><p:cNvSpPr><a:spLocks noGrp="1"/></p:cNvSpPr><p:nvPr><p:ph $ph/></p:nvPr></p:nvSpPr><p:spPr>$box</p:spPr><p:txBody>$body$list$text</p:txBody></p:sp>"""

    private fun box(x: Int, y: Int, w: Int, h: Int) = """<a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/></a:xfrm>"""
    private fun paragraphs(lines: List<String>) =
        lines.ifEmpty { listOf("") }.joinToString("") { if (it.isBlank()) "<a:p><a:endParaRPr lang=\"en-US\"/></a:p>" else "<a:p><a:r><a:rPr lang=\"en-US\"/><a:t>${esc(it)}</a:t></a:r></a:p>" }

    private fun slideXml(slide: Slide, titlePh: String, bodyPh: String?) = HEAD + """<p:sld $NS_P><p:cSld><p:spTree>$GROUP""" +
        shape(2, "Title 1", titlePh, text = paragraphs(listOf(slide.title))) +
        (if (bodyPh != null) shape(3, "Content 2", bodyPh, text = paragraphs(slide.bullets), body = "<a:bodyPr><a:normAutofit/></a:bodyPr>") else "") +
        "</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"

    /** The first slide is the cover; its bullets are the subtitle. */
    fun createPptx(slides: List<Slide>): ByteArray {
        val accent = """<p:sp><p:nvSpPr><p:cNvPr id="9" name="Accent"/><p:cNvSpPr/><p:nvPr userDrawn="1"/></p:nvSpPr><p:spPr>${box(0, 0, 182880, 6858000)}<a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:solidFill><a:schemeClr val="accent1"/></a:solidFill><a:ln><a:noFill/></a:ln></p:spPr><p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:endParaRPr lang="en-US"/></a:p></p:txBody></p:sp>"""
        val hint = paragraphs(listOf("Click to edit"))
        val levels = (1..5).joinToString("") { l ->
            """<a:lvl${l}pPr marL="${342900 * l}" indent="-342900"><a:lnSpc><a:spcPct val="100000"/></a:lnSpc><a:spcBef><a:spcPts val="1000"/></a:spcBef><a:buFont typeface="Arial"/><a:buChar char="&#8226;"/><a:defRPr sz="${2600 - 200 * l}"><a:solidFill><a:schemeClr val="tx1"/></a:solidFill><a:latin typeface="+mn-lt"/></a:defRPr></a:lvl${l}pPr>"""
        }
        fun layout(type: String, name: String, shapes: String) = HEAD + """<p:sldLayout $NS_P type="$type" preserve="1"><p:cSld name="$name"><p:spTree>$GROUP$shapes</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"""
        val parts = linkedMapOf(
            "[Content_Types].xml" to HEAD + """<Types xmlns="$NS_PKG/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/ppt/presentation.xml" ContentType="$PML.presentation.main+xml"/><Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="$PML.slideMaster+xml"/><Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="$PML.slideLayout+xml"/><Override PartName="/ppt/slideLayouts/slideLayout2.xml" ContentType="$PML.slideLayout+xml"/><Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""" +
                slides.indices.joinToString("") { """<Override PartName="/ppt/slides/slide${it + 1}.xml" ContentType="$PML.slide+xml"/>""" } + "</Types>",
            "_rels/.rels" to HEAD + """<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/officeDocument" Target="ppt/presentation.xml"/></Relationships>""",
            "ppt/presentation.xml" to HEAD + """<p:presentation $NS_P><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>""" +
                slides.indices.joinToString("") { """<p:sldId id="${256 + it}" r:id="rId${it + 3}"/>""" } + """</p:sldIdLst><p:sldSz cx="12192000" cy="6858000"/><p:notesSz cx="6858000" cy="9144000"/></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to HEAD + """<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/slideMaster" Target="slideMasters/slideMaster1.xml"/><Relationship Id="rId2" Type="$NS_R/theme" Target="theme/theme1.xml"/>""" +
                slides.indices.joinToString("") { """<Relationship Id="rId${it + 3}" Type="$NS_R/slide" Target="slides/slide${it + 1}.xml"/>""" } + "</Relationships>",
            "ppt/slideMasters/slideMaster1.xml" to HEAD + """<p:sldMaster $NS_P><p:cSld><p:bg><p:bgPr><a:solidFill><a:schemeClr val="bg1"/></a:solidFill><a:effectLst/></p:bgPr></p:bg><p:spTree>$GROUP$accent""" +
                shape(2, "Title", """type="title"""", box(838200, 365125, 10515600, 1325563) + """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>""", hint, """<a:bodyPr anchor="ctr"><a:normAutofit/></a:bodyPr>""") +
                shape(3, "Text", """type="body" idx="1"""", box(838200, 1825625, 10515600, 4351338) + """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom>""", hint, "<a:bodyPr><a:normAutofit/></a:bodyPr>") +
                """</p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/><p:sldLayoutId id="2147483650" r:id="rId2"/></p:sldLayoutIdLst><p:txStyles><p:titleStyle><a:lvl1pPr><a:lnSpc><a:spcPct val="90000"/></a:lnSpc><a:buNone/><a:defRPr sz="3600" b="1"><a:solidFill><a:schemeClr val="tx2"/></a:solidFill><a:latin typeface="+mj-lt"/></a:defRPr></a:lvl1pPr></p:titleStyle><p:bodyStyle>$levels</p:bodyStyle><p:otherStyle/></p:txStyles></p:sldMaster>""",
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to HEAD + """<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="$NS_R/slideLayout" Target="../slideLayouts/slideLayout2.xml"/><Relationship Id="rId3" Type="$NS_R/theme" Target="../theme/theme1.xml"/></Relationships>""",
            "ppt/slideLayouts/slideLayout1.xml" to layout("title", "Title Slide",
                shape(2, "Title", """type="ctrTitle"""", box(1066800, 1600200, 10058400, 2000000), hint, """<a:bodyPr anchor="b"><a:normAutofit/></a:bodyPr>""", """<a:lstStyle><a:lvl1pPr><a:defRPr sz="5000"/></a:lvl1pPr></a:lstStyle>""") +
                    shape(3, "Subtitle", """type="subTitle" idx="1"""", box(1066800, 3750000, 10058400, 1300000), hint, "<a:bodyPr><a:normAutofit/></a:bodyPr>", """<a:lstStyle><a:lvl1pPr marL="0" indent="0"><a:buNone/><a:defRPr sz="2400"/></a:lvl1pPr></a:lstStyle>""")),
            "ppt/slideLayouts/slideLayout2.xml" to layout("obj", "Title and Content",
                shape(2, "Title", """type="title"""", text = hint) + shape(3, "Content", """idx="1"""", text = hint)),
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to HEAD + """<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>""",
            "ppt/slideLayouts/_rels/slideLayout2.xml.rels" to HEAD + """<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>""",
            "ppt/theme/theme1.xml" to HEAD + """<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Skynomad"><a:themeElements><a:clrScheme name="Skynomad"><a:dk1><a:srgbClr val="1F2937"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="0F2547"/></a:dk2><a:lt2><a:srgbClr val="EEF2F7"/></a:lt2><a:accent1><a:srgbClr val="1D4ED8"/></a:accent1><a:accent2><a:srgbClr val="0891B2"/></a:accent2><a:accent3><a:srgbClr val="059669"/></a:accent3><a:accent4><a:srgbClr val="D97706"/></a:accent4><a:accent5><a:srgbClr val="DC2626"/></a:accent5><a:accent6><a:srgbClr val="7C3AED"/></a:accent6><a:hlink><a:srgbClr val="1D4ED8"/></a:hlink><a:folHlink><a:srgbClr val="7C3AED"/></a:folHlink></a:clrScheme><a:fontScheme name="Skynomad"><a:majorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont></a:fontScheme><a:fmtScheme name="Office"><a:fillStyleLst>${"""<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>""".repeat(3)}</a:fillStyleLst><a:lnStyleLst>${"""<a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln>""".repeat(3)}</a:lnStyleLst><a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst><a:bgFillStyleLst>${"""<a:solidFill><a:schemeClr val="phClr"/></a:solidFill>""".repeat(3)}</a:bgFillStyleLst></a:fmtScheme></a:themeElements></a:theme>"""
        )
        slides.forEachIndexed { i, s ->
            parts["ppt/slides/slide${i + 1}.xml"] = if (i == 0) slideXml(s, """type="ctrTitle"""", """type="subTitle" idx="1"""") else slideXml(s, """type="title"""", """idx="1"""")
            parts["ppt/slides/_rels/slide${i + 1}.xml.rels"] = HEAD + """<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/slideLayout" Target="../slideLayouts/slideLayout${if (i == 0) 1 else 2}.xml"/></Relationships>"""
        }
        return zip(parts.mapValues { it.value.toByteArray() })
    }

    private class Deck(val parts: LinkedHashMap<String, ByteArray>) {
        val path = rels(parts, "").values.firstOrNull { it.endsWith("presentation.xml") } ?: "ppt/presentation.xml"
        val doc = parse(parts[path])
        val links: Map<String, String> = rels(parts, path)
        val slides = doc.documentElement.kid("sldIdLst")?.kids("sldId").orEmpty().mapNotNull { links[it.relId()] }
    }

    fun slideCount(file: ByteArray): Int = Deck(unzip(file)).slides.size

    /** [slide] counts from 1; -1 is the last one. Returns the new file and the slide's number. */
    fun setSlideTitle(file: ByteArray, slide: Int, title: String): Pair<ByteArray, Int> {
        val deck = Deck(unzip(file))
        val n = if (slide == -1) deck.slides.size else slide
        val path = deck.slides.getOrNull(n - 1) ?: throw OfficeException("There is no slide $n. This presentation has ${deck.slides.size}.")
        val doc = parse(deck.parts[path])
        val shape = doc.documentElement.all("sp").firstOrNull { sp -> sp.all("ph").any { it.getAttribute("type") in setOf("title", "ctrTitle") } }
            ?: throw OfficeException("Slide $n has no title to change.")
        val body = shape.kid("txBody") ?: throw OfficeException("Slide $n has no title to change.")
        val paras = body.kids("p")
        val p = paras.firstOrNull() ?: throw OfficeException("Slide $n has no title to change.")
        paras.drop(1).forEach { body.removeChild(it) }
        // Keep the first run, so the title's own font and colour stay.
        val run = p.kids("r").firstOrNull()
        p.kids().filter { it !== run && it.local in setOf("r", "br", "fld") }.forEach { p.removeChild(it) }
        if (run != null) {
            (run.kid("t") ?: run.add("t")).textContent = title
        } else {
            p.add("r", p.kid("endParaRPr")).add("t").textContent = title
        }
        deck.parts[path] = doc.bytes()
        return zip(deck.parts) to n
    }

    /** Adds a slide at the end, in the presentation's own design. */
    fun addSlide(file: ByteArray, slide: Slide): Pair<ByteArray, Int> {
        val deck = Deck(unzip(file))
        val parts = deck.parts
        // The design's "Title and Content" layout, or any layout with a title and a text area.
        fun ph(path: String) = parse(parts[path]).documentElement.all("ph")
        val layouts = parts.keys.filter { Regex("ppt/slideLayouts/[^/]+\\.xml").matches(it) }.sortedBy { it.length * 1000 + it.last().code }
        fun bodyIdx(path: String) = ph(path).firstOrNull { it.getAttribute("idx").isNotEmpty() && it.getAttribute("type").let { t -> t.isEmpty() || t == "body" || t == "obj" } }?.getAttribute("idx")
        val layout = layouts.firstOrNull { parse(parts[it]).documentElement.getAttribute("type") == "obj" }
            ?: layouts.firstOrNull { l -> bodyIdx(l) != null && ph(l).any { it.getAttribute("type") == "title" } }
            ?: layouts.firstOrNull() ?: throw OfficeException("I couldn't find this presentation's design.")
        val number = generateSequence(1) { it + 1 }.first { "ppt/slides/slide$it.xml" !in parts }
        val path = "ppt/slides/slide$number.xml"
        parts[path] = slideXml(slide, """type="title"""", bodyIdx(layout)?.let { """idx="$it"""" }).toByteArray()
        parts["ppt/slides/_rels/slide$number.xml.rels"] = (HEAD + """<Relationships xmlns="$NS_PKG/relationships"><Relationship Id="rId1" Type="$NS_R/slideLayout" Target="../slideLayouts/${layout.substringAfterLast('/')}"/></Relationships>""").toByteArray()

        val types = parse(parts["[Content_Types].xml"])
        types.documentElement.add("Override").apply { setAttribute("PartName", "/$path"); setAttribute("ContentType", "$PML.slide+xml") }
        parts["[Content_Types].xml"] = types.bytes()

        val relPath = "${deck.path.substringBeforeLast('/')}/_rels/${deck.path.substringAfterLast('/')}.rels"
        val relDoc = parse(parts[relPath])
        val id = generateSequence(1) { it + 1 }.map { "rId$it" }.first { it !in deck.links }
        relDoc.documentElement.add("Relationship").apply { setAttribute("Id", id); setAttribute("Type", "$NS_R/slide"); setAttribute("Target", "/$path") }
        parts[relPath] = relDoc.bytes()

        val root = deck.doc.documentElement
        val list = root.kid("sldIdLst") ?: root.add("sldIdLst", root.kids().firstOrNull { it.local !in setOf("sldMasterIdLst", "notesMasterIdLst", "handoutMasterIdLst") })
        val next = (list.kids("sldId").maxOfOrNull { it.getAttribute("id").toLong() } ?: 255L) + 1
        list.add("sldId", list.kid("extLst")).apply {
            setAttribute("id", "$next")
            setAttribute("xmlns:r", NS_R)
            setAttribute("r:id", id)
        }
        parts[deck.path] = deck.doc.bytes()
        return zip(parts) to deck.slides.size + 1
    }
}
