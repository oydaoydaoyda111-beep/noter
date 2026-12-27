package app.noter.finance

import org.w3c.dom.CDATASection
import org.w3c.dom.Comment
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.w3c.dom.ProcessingInstruction
import org.w3c.dom.Text
import org.xml.sax.InputSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.math.BigDecimal
import java.time.LocalDate
import java.util.TreeMap
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

private const val SHEET_NS = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
private const val METADATA = "xl/worksheets/noter-finance.xml"
private const val UNPACKED_LIMIT = 40_000_000
private const val DAYS_FROM_1900_TO_1970 = 25_569L

private fun unpack(bytes: ByteArray): TreeMap<String, ByteArray> {
    val files = TreeMap<String, ByteArray>()
    var total = 0
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.isDirectory) continue
            val name = entry.name
            if (files.size >= 4096 || '\\' in name || name in files || name.split('/').any { it.isEmpty() || it == "." || it == ".." }) throw FinanceException("Workbook contains invalid parts.")
            val data = ByteArrayOutputStream()
            while (true) {
                val count = zip.read(buffer)
                if (count < 0) break
                total += count
                if (total > UNPACKED_LIMIT) throw FinanceException("Workbook expands beyond the supported 40 MB limit.")
                data.write(buffer, 0, count)
            }
            files[name] = data.toByteArray()
        }
    }
    return files
}

private fun pack(files: Map<String, ByteArray>): ByteArray {
    val out = ByteArrayOutputStream()
    ZipOutputStream(out).use { zip ->
        for ((name, bytes) in files) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
    }
    return out.toByteArray()
}

private fun parse(bytes: ByteArray?): Document {
    val text = bytes?.toString(Charsets.UTF_8)?.removePrefix("\uFEFF") ?: throw FinanceException("Workbook is missing a required part.")
    // Workbooks have no document type; refusing one also refuses external entities.
    if ("<!DOCTYPE" in text) throw FinanceException("Workbook contains invalid XML.")
    return try {
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(text)))
    } catch (_: org.xml.sax.SAXException) {
        throw FinanceException("Workbook contains invalid XML.")
    }
}

private fun StringBuilder.escaped(text: String, attribute: Boolean) {
    var index = 0
    while (index < text.length) {
        val code = text.codePointAt(index)
        index += Character.charCount(code)
        when {
            code == '&'.code -> append("&amp;")
            code == '<'.code -> append("&lt;")
            code == '>'.code -> append("&gt;")
            code == '\r'.code || (attribute && (code == '"'.code || code == '\n'.code || code == '\t'.code)) -> append("&#").append(code).append(';')
            // XML cannot hold other control characters or half of a surrogate pair.
            (code < 0x20 && code != '\n'.code && code != '\t'.code) || code in 0xD800..0xDFFF || code == 0xFFFE || code == 0xFFFF -> {}
            else -> appendCodePoint(code)
        }
    }
}

/** Written here because Android's own XML writer can split emoji into invalid characters. */
private fun StringBuilder.node(node: Node) {
    when (node) {
        is Element -> {
            append('<').append(node.tagName)
            for (index in 0 until node.attributes.length) {
                val attribute = node.attributes.item(index)
                append(' ').append(attribute.nodeName).append("=\"")
                escaped(attribute.nodeValue, true)
                append('"')
            }
            if (!node.hasChildNodes()) { append("/>"); return }
            append('>')
            var child = node.firstChild
            while (child != null) { node(child); child = child.nextSibling }
            append("</").append(node.tagName).append('>')
        }
        is CDATASection, is Text -> escaped(node.nodeValue, false)
        is Comment -> append("<!--").append(node.data).append("-->")
        is ProcessingInstruction -> append("<?").append(node.target).append(' ').append(node.data).append("?>")
    }
}

private fun Document.bytes(): ByteArray = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n")
    var child = firstChild
    while (child != null) { node(child); child = child.nextSibling }
}.toByteArray()

private fun Document.all(tag: String): List<Element> = getElementsByTagName(tag).let { list -> List(list.length) { list.item(it) as Element } }
private fun Element.all(tag: String): List<Element> = getElementsByTagName(tag).let { list -> List(list.length) { list.item(it) as Element } }
private fun Element.attribute(name: String): String? = if (hasAttribute(name)) getAttribute(name) else null
private fun String.column() = filter { it !in '0'..'9' }
private fun String.row() = filter { it in '0'..'9' }.toIntOrNull() ?: 0
private fun Element.add(tag: String, vararg attributes: Pair<String, String>): Element {
    val child = ownerDocument.createElement(tag)
    for ((name, value) in attributes) child.setAttribute(name, value)
    appendChild(child)
    return child
}

/** Android's XML classes fail when an element is appended to the parent it is already in. */
private fun Element.moveToEnd(child: Element) {
    removeChild(child)
    appendChild(child)
}

private fun decimal(cents: Long) = BigDecimal.valueOf(cents, 2).stripTrailingZeros().toPlainString()

private class Numeric(val text: String)

/** Fills the imported workbook with the current ledger and balances; every other sheet stays as it is. Keep in step with `exportWorkbook` in `excel.ts`. */
fun exportWorkbook(finance: Finance): ByteArray {
    val files = unpack(finance.template)
    val workbook = parse(files["xl/workbook.xml"])
    if (workbook.all("workbookPr").firstOrNull()?.getAttribute("date1904") == "1") throw FinanceException("Excel export requires the standard Excel date system.")
    val relationships = parse(files["xl/_rels/workbook.xml.rels"])
    val sheets = workbook.all("sheet").associate { sheet ->
        val target = relationships.all("Relationship").find { it.getAttribute("Id") == sheet.getAttribute("r:id") }?.getAttribute("Target").orEmpty()
        sheet.getAttribute("name") to if (target.startsWith('/')) target.drop(1) else "xl/$target"
    }
    fun table(name: String) = files.keys.find { Regex("^xl/tables/[^/]+\\.xml$").matches(it) && parse(files[it]).documentElement.getAttribute("name") == name }
    val missing = "The imported workbook no longer has its actions and current sheets."
    val actions = sheets["actions"] ?: throw FinanceException(missing)
    val current = sheets["current"] ?: throw FinanceException(missing)
    val ledgerTable = table("Table2") ?: throw FinanceException(missing)
    val balanceTable = table("Table1") ?: throw FinanceException(missing)

    /** Replaces the table that starts at B2; [totals] gives the formula and value for columns of its last row. */
    fun update(sheetPath: String, tablePath: String, width: Int, data: List<List<Any>>, formula: String?, totals: Map<String, Pair<String, Numeric>>) {
        val doc = parse(files[sheetPath])
        val sheetData = doc.all("sheetData").firstOrNull() ?: throw FinanceException(missing)
        val table = parse(files[tablePath])
        val oldEnd = table.documentElement.getAttribute("ref").substringAfter(':').row()
        val columns = ('B' until 'B' + width).map { it.toString() }
        val oldRows = sheetData.all("row")
        val styles = (oldRows.find { it.getAttribute("r") == "3" } ?: sheetData).all("c").associate { it.getAttribute("r").column() to it.attribute("s") }
        val total = oldRows.find { it.getAttribute("r").row() == oldEnd }?.cloneNode(true) as Element? ?: doc.createElement("row")
        for (row in oldRows) if (row.getAttribute("r").row() in 3..oldEnd) {
            for (cell in row.all("c")) if (cell.getAttribute("r").column() in columns) row.removeChild(cell)
            if (row.all("c").isEmpty()) sheetData.removeChild(row)
        }
        fun cell(row: Element, ref: String, value: Any, style: String?, formula: String?) {
            val cell = row.add("c", "r" to ref)
            if (!style.isNullOrEmpty()) cell.setAttribute("s", style)
            if (formula != null) cell.add("f").textContent = formula
            if (value is Numeric) cell.add("v").textContent = value.text
            else if (value != "") {
                cell.setAttribute("t", "inlineStr")
                cell.add("is").add("t", "xml:space" to "preserve").textContent = value as String
            }
        }
        data.forEachIndexed { index, values ->
            val row = sheetData.add("row", "r" to "${index + 3}")
            values.forEachIndexed { column, value -> cell(row, "${columns[column]}${index + 3}", value, styles[columns[column]], formula?.takeIf { column == 1 }) }
        }
        val end = data.size + 3
        total.setAttribute("r", "$end")
        // Cells beside the table stay in their own row.
        for (cell in total.all("c")) if (cell.getAttribute("r").column() in columns) cell.setAttribute("r", "${cell.getAttribute("r").column()}$end") else total.removeChild(cell)
        for ((column, value) in totals) {
            val existing = total.all("c").find { it.getAttribute("r") == "$column$end" }
            existing?.let(total::removeChild)
            cell(total, "$column$end", value.second, existing?.attribute("s") ?: styles[column], value.first)
        }
        sheetData.appendChild(total)
        val merged = LinkedHashMap<Int, Element>()
        for (row in sheetData.all("row").sortedBy { it.getAttribute("r").row() }) {
            val existing = merged[row.getAttribute("r").row()]
            if (existing == null) {
                merged[row.getAttribute("r").row()] = row
                sheetData.moveToEnd(row)
            } else {
                row.all("c").forEach { existing.appendChild(it) }
                sheetData.removeChild(row)
            }
        }
        for (row in merged.values) row.all("c").sortedWith(compareBy({ it.getAttribute("r").column().length }, { it.getAttribute("r").column() })).forEach { row.moveToEnd(it) }
        val last = columns.last()
        table.documentElement.setAttribute("ref", "B2:$last$end")
        table.all("autoFilter").firstOrNull()?.setAttribute("ref", "B2:$last${end - 1}")
        doc.all("dimension").firstOrNull()?.let { dimension ->
            val previous = dimension.getAttribute("ref").substringAfter(':', "")
            val column = previous.column()
            dimension.setAttribute("ref", "A2:${if (column.length > 1 || column > last) column else last}${maxOf(end, previous.row())}")
        }
        files[sheetPath] = doc.bytes()
        files[tablePath] = table.bytes()
    }

    update(
        actions, ledgerTable, 7,
        finance.transactions.map { listOf(Numeric("${LocalDate.parse(it.date).toEpochDay() + DAYS_FROM_1900_TO_1970}"), Numeric(decimal(it.cents)), it.account, it.category, it.subcategory, it.payee, it.note) }, null,
        mapOf(
            "C" to ("SUBTOTAL(109,Table2[Amount])" to Numeric(decimal(finance.transactions.sumOf { it.cents }))),
            "H" to ("SUBTOTAL(103,Table2[Note])" to Numeric("${finance.transactions.count { it.note.isNotEmpty() }}")),
        ),
    )
    val totals = balances(finance)
    update(
        current, balanceTable, 3, finance.accounts.map { listOf(it.name, Numeric(decimal(totals[it.name] ?: 0)), it.note) },
        "SUMIF(Table2[Account],Table1[[#This Row],[Name]],Table2[Amount])",
        mapOf("C" to ("SUBTOTAL(109,Table1[Value])" to Numeric(decimal(totals.values.sum())))),
    )

    // Hidden metadata keeps stable IDs and linked transfers when the backup is imported on the desktop.
    val rows = ArrayList<List<String>>()
    rows += listOf("Ledger row", "Transaction ID", "Transfer ID")
    finance.transactions.forEachIndexed { index, row -> rows += listOf("${index + 3}", row.id, row.transferId.orEmpty()) }
    for (category in categoryCatalog(finance)) {
        rows += listOf("Category", category.name, "")
        for (subcategory in category.subcategories) rows += listOf("Category", category.name, subcategory)
    }
    for (account in finance.accounts) if (account.archived != null) rows += listOf("Account", account.name, if (account.archived) "archived" else "active")
    for (budget in finance.budgets.orEmpty()) rows += listOf("Budget", budget.month, budget.category, "${budget.cents}")
    val metadata = parse("<worksheet xmlns=\"$SHEET_NS\"><sheetData/></worksheet>".toByteArray())
    val metadataRows = metadata.all("sheetData").first()
    rows.forEachIndexed { index, values ->
        val row = metadataRows.add("row", "r" to "${index + 1}")
        values.forEachIndexed { column, value -> row.add("c", "r" to "${'A' + column}${index + 1}", "t" to "inlineStr").add("is").add("t").textContent = value }
    }
    files[METADATA] = metadata.bytes()

    if (relationships.all("Relationship").none { it.getAttribute("Target") == "worksheets/noter-finance.xml" }) {
        val id = "rIdNoterFinance${UUID.randomUUID().toString().replace("-", "")}"
        relationships.documentElement.add("Relationship", "Id" to id, "Type" to "http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet", "Target" to "worksheets/noter-finance.xml")
        val next = workbook.all("sheet").maxOf { it.getAttribute("sheetId").toLong() } + 1
        workbook.all("sheets").first().add("sheet", "name" to "_noter_finance", "state" to "hidden", "sheetId" to "$next", "r:id" to id)
    }
    val contentTypes = parse(files["[Content_Types].xml"])
    if (contentTypes.all("Override").none { it.getAttribute("PartName") == "/$METADATA" }) {
        contentTypes.documentElement.add("Override", "PartName" to "/$METADATA", "ContentType" to "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml")
    }
    val calculation = workbook.all("calcPr").firstOrNull() ?: workbook.documentElement.add("calcPr")
    calculation.setAttribute("fullCalcOnLoad", "1")
    calculation.setAttribute("forceFullCalc", "1")
    // A stale calculation chain references the old row positions. Excel rebuilds it.
    files.remove("xl/calcChain.xml")
    for (part in relationships.all("Relationship") + contentTypes.all("Override")) {
        if ((part.attribute("Target") ?: part.getAttribute("PartName")).endsWith("calcChain.xml")) part.parentNode.removeChild(part)
    }
    files["xl/workbook.xml"] = workbook.bytes()
    files["xl/_rels/workbook.xml.rels"] = relationships.bytes()
    files["[Content_Types].xml"] = contentTypes.bytes()
    return pack(files)
}
