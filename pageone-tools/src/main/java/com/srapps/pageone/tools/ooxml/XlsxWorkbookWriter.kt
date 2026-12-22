package com.srapps.pageone.tools.ooxml

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Lightweight, crash-free native Kotlin OOXML `.xlsx` and UTF-8 `.csv` workbook writer.
 * Produces spec-compliant Excel workbooks containing:
 * - `[Content_Types].xml`
 * - `_rels/.rels`
 * - `xl/workbook.xml`
 * - `xl/_rels/workbook.xml.rels`
 * - `xl/styles.xml`
 * - `xl/sharedStrings.xml`
 * - `xl/worksheets/sheet1.xml`
 */
object XlsxWorkbookWriter {

    const val XLSX_MIME_TYPE =
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    const val CSV_MIME_TYPE = "text/csv"

    suspend fun writeXlsx(
        sheetName: String,
        rows: List<List<String>>,
        outputFile: File,
        treatFirstRowAsHeader: Boolean = true
    ): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()

        val safeSheetName = sanitizeSheetName(sheetName)
        val normalizedRows = normalizeRectangularRows(rows)
        val sharedStringIndex = LinkedHashMap<String, Int>()
        val sharedStrings = ArrayList<String>()
        var totalStringRefs = 0

        fun internString(text: String): Int {
            totalStringRefs++
            return sharedStringIndex.getOrPut(text) {
                val id = sharedStrings.size
                sharedStrings.add(text)
                id
            }
        }

        val worksheetXml = buildWorksheetXml(
            rows = normalizedRows,
            treatFirstRowAsHeader = treatFirstRowAsHeader,
            internString = ::internString
        )
        val sharedStringsXml = buildSharedStringsXml(sharedStrings, totalStringRefs)

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile))).use { zip ->
            writeEntry(zip, "[Content_Types].xml", buildContentTypesXml())
            writeEntry(zip, "_rels/.rels", buildRootRelsXml())
            writeEntry(zip, "xl/workbook.xml", buildWorkbookXml(safeSheetName))
            writeEntry(zip, "xl/_rels/workbook.xml.rels", buildWorkbookRelsXml())
            writeEntry(zip, "xl/styles.xml", buildStylesXml())
            writeEntry(zip, "xl/sharedStrings.xml", sharedStringsXml)
            writeEntry(zip, "xl/worksheets/sheet1.xml", worksheetXml)
        }
        outputFile
    }

    /**
     * Writes an RFC-4180 CSV file prefixed with UTF-8 BOM so Microsoft Excel renders
     * Indian scripts (Hindi, Bengali, Tamil, Urdu, etc.) accurately on open.
     */
    suspend fun writeCsv(
        rows: List<List<String>>,
        outputFile: File
    ): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()
        val sb = StringBuilder(2048)
        sb.append('\uFEFF') // UTF-8 BOM for Excel Unicode compatibility
        rows.forEach { row ->
            row.forEachIndexed { idx, cell ->
                if (idx > 0) sb.append(',')
                val cleaned = cell.replace("\r\n", "\n").replace("\r", "\n")
                val needsQuotes = cleaned.contains(',') ||
                    cleaned.contains('"') ||
                    cleaned.contains('\n')
                if (needsQuotes) {
                    sb.append('"')
                    sb.append(cleaned.replace("\"", "\"\""))
                    sb.append('"')
                } else {
                    sb.append(cleaned)
                }
            }
            sb.append("\r\n")
        }
        FileOutputStream(outputFile).use { out ->
            out.write(sb.toString().toByteArray(Charsets.UTF_8))
            out.fd.sync()
        }
        outputFile
    }

    private fun writeEntry(zip: ZipOutputStream, entryName: String, content: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun normalizeRectangularRows(rows: List<List<String>>): List<List<String>> {
        if (rows.isEmpty()) return listOf(listOf(""))
        val maxCols = rows.maxOf { it.size }.coerceAtLeast(1)
        return rows.map { row ->
            if (row.size == maxCols) row else row + List(maxCols - row.size) { "" }
        }
    }

    private fun sanitizeSheetName(raw: String): String {
        val stripped = raw.replace(Regex("[\\\\/*?:\\[\\]]"), " ").trim()
        return stripped.ifBlank { "Extracted Table" }.take(31)
    }

    internal fun columnIndexToLetters(zeroBasedCol: Int): String {
        var n = zeroBasedCol + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.append(('A'.code + rem).toChar())
            n = (n - 1) / 26
        }
        return sb.reverse().toString()
    }

    private fun parsePureNumber(raw: String): Double? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // Preserve leading-zero IDs (e.g., phone numbers, postal codes, invoice codes) as text
        if (trimmed.length > 1 && trimmed.startsWith("0") && !trimmed.startsWith("0.")) return null
        if (trimmed.length > 15) return null
        return trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
    }

    private fun buildContentTypesXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
          <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
          <Default Extension="xml" ContentType="application/xml"/>
          <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
          <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
          <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
          <Override PartName="/xl/sharedStrings.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sharedStrings+xml"/>
        </Types>
    """.trimIndent()

    private fun buildRootRelsXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
        </Relationships>
    """.trimIndent()

    private fun buildWorkbookXml(sheetName: String): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
          <sheets>
            <sheet name="${OoxmlDocxWriter.escapeXml(sheetName)}" sheetId="1" r:id="rId1"/>
          </sheets>
        </workbook>
    """.trimIndent()

    private fun buildWorkbookRelsXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
          <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
          <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/sharedStrings" Target="sharedStrings.xml"/>
        </Relationships>
    """.trimIndent()

    private fun buildStylesXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
          <fonts count="2">
            <font><sz val="11"/><name val="Noto Sans"/></font>
            <font><b/><sz val="11"/><color rgb="FF1B2542"/><name val="Noto Sans"/></font>
          </fonts>
          <fills count="3">
            <fill><patternFill patternType="none"/></fill>
            <fill><patternFill patternType="gray125"/></fill>
            <fill><patternFill patternType="solid"><fgColor rgb="FFE8EDF7"/><bgColor indexed="64"/></patternFill></fill>
          </fills>
          <borders count="2">
            <border><left/><right/><top/><bottom/><diagonal/></border>
            <border>
              <left style="thin"><color rgb="FFCBD5E1"/></left>
              <right style="thin"><color rgb="FFCBD5E1"/></right>
              <top style="thin"><color rgb="FFCBD5E1"/></top>
              <bottom style="thin"><color rgb="FFCBD5E1"/></bottom>
              <diagonal/>
            </border>
          </borders>
          <cellStyleXfs count="1">
            <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
          </cellStyleXfs>
          <cellXfs count="3">
            <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
            <xf numFmtId="0" fontId="1" fillId="2" borderId="1" xfId="0" applyFont="1" applyFill="1" applyBorder="1" applyAlignment="1">
              <alignment vertical="center" wrapText="1"/>
            </xf>
            <xf numFmtId="0" fontId="0" fillId="0" borderId="1" xfId="0" applyBorder="1" applyAlignment="1">
              <alignment vertical="center" wrapText="1"/>
            </xf>
          </cellXfs>
        </styleSheet>
    """.trimIndent()

    private fun buildSharedStringsXml(strings: List<String>, totalRefs: Int): String {
        val sb = StringBuilder(strings.size * 32 + 128)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append('\n')
        sb.append("""<sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" count="$totalRefs" uniqueCount="${strings.size}">""")
        strings.forEach { text ->
            sb.append("""<si><t xml:space="preserve">""")
            sb.append(OoxmlDocxWriter.escapeXml(text))
            sb.append("</t></si>")
        }
        sb.append("</sst>")
        return sb.toString()
    }

    private fun buildWorksheetXml(
        rows: List<List<String>>,
        treatFirstRowAsHeader: Boolean,
        internString: (String) -> Int
    ): String {
        val colCount = rows.firstOrNull()?.size ?: 1
        val colWidths = IntArray(colCount) { 12 }
        rows.forEach { row ->
            row.forEachIndexed { colIdx, text ->
                val longestLine = text.split('\n').maxOfOrNull { it.length } ?: 0
                colWidths[colIdx] = maxOf(colWidths[colIdx], (longestLine + 4).coerceIn(10, 44))
            }
        }

        val lastCellRef = "${columnIndexToLetters((colCount - 1).coerceAtLeast(0))}${rows.size.coerceAtLeast(1)}"
        val sb = StringBuilder(rows.size * colCount * 40 + 512)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append('\n')
        sb.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        sb.append("""<dimension ref="A1:$lastCellRef"/>""")
        sb.append("<cols>")
        colWidths.forEachIndexed { idx, width ->
            val colNum = idx + 1
            sb.append("""<col min="$colNum" max="$colNum" width="$width" customWidth="1"/>""")
        }
        sb.append("</cols>")
        sb.append("<sheetData>")

        rows.forEachIndexed { rowIdx, row ->
            val excelRow = rowIdx + 1
            val styleIdx = if (treatFirstRowAsHeader && rowIdx == 0) 1 else 2
            sb.append("""<row r="$excelRow">""")
            row.forEachIndexed { colIdx, value ->
                val cellRef = "${columnIndexToLetters(colIdx)}$excelRow"
                val trimmed = value.trim()
                val num = if (treatFirstRowAsHeader && rowIdx == 0) null else parsePureNumber(trimmed)
                if (num != null) {
                    sb.append("""<c r="$cellRef" s="$styleIdx"><v>$trimmed</v></c>""")
                } else if (value.isNotEmpty()) {
                    val strId = internString(value)
                    sb.append("""<c r="$cellRef" s="$styleIdx" t="s"><v>$strId</v></c>""")
                } else {
                    sb.append("""<c r="$cellRef" s="$styleIdx"/>""")
                }
            }
            sb.append("</row>")
        }

        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }
}
