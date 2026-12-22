package com.srapps.pageone.tools.ooxml

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Structured paragraph block for shared OOXML `.docx` generation.
 * Used in Phase 4 for Image/PDF OCR -> DOCX export and designed to be expanded
 * in Phase 5 for rich native DOCX editing.
 */
data class DocxParagraphBlock(
    val text: String,
    val style: DocxParagraphStyle = DocxParagraphStyle.NORMAL,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isRightToLeft: Boolean = false,
    val pageBreakBefore: Boolean = false
)

enum class DocxParagraphStyle(val styleId: String) {
    TITLE("Title"),
    HEADING_1("Heading1"),
    HEADING_2("Heading2"),
    NORMAL("Normal")
}

data class DocxDocumentSpec(
    val title: String,
    val subtitle: String? = null,
    val paragraphs: List<DocxParagraphBlock>
)

/**
 * Pure-Kotlin, zero-AGPL OpenXML (`.docx`) writer producing Word/LibreOffice/Google Docs-compatible
 * packages completely offline with full UTF-8 support for Latin, Devanagari, Bengali, Gujarati,
 * Tamil, Telugu, Kannada, Malayalam, Gurmukhi, and RTL Urdu scripts.
 */
object OoxmlDocxWriter {

    suspend fun writeDocument(
        spec: DocxDocumentSpec,
        outputFile: File
    ): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()
        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile))).use { zip ->
            writeEntry(zip, "[Content_Types].xml", buildContentTypesXml())
            writeEntry(zip, "_rels/.rels", buildRootRelsXml())
            writeEntry(zip, "word/_rels/document.xml.rels", buildDocumentRelsXml())
            writeEntry(zip, "word/styles.xml", buildStylesXml())
            writeEntry(zip, "word/document.xml", buildDocumentXml(spec))
        }
        outputFile
    }

    private fun writeEntry(zip: ZipOutputStream, entryName: String, content: String) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun buildContentTypesXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
          <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
          <Default Extension="xml" ContentType="application/xml"/>
          <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
          <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
        </Types>
    """.trimIndent()

    private fun buildRootRelsXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
        </Relationships>
    """.trimIndent()

    private fun buildDocumentRelsXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
        </Relationships>
    """.trimIndent()

    private fun buildStylesXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:docDefaults>
            <w:rPrDefault>
              <w:rPr>
                <w:rFonts w:ascii="Noto Sans" w:hAnsi="Noto Sans" w:cs="Noto Sans"/>
                <w:sz w:val="22"/>
                <w:szCs w:val="22"/>
              </w:rPr>
            </w:rPrDefault>
            <w:pPrDefault>
              <w:pPr>
                <w:spacing w:after="140" w:line="276" w:lineRule="auto"/>
              </w:pPr>
            </w:pPrDefault>
          </w:docDefaults>
          <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
            <w:name w:val="Normal"/>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Title">
            <w:name w:val="Title"/>
            <w:basedOn w:val="Normal"/>
            <w:pPr><w:spacing w:after="180"/></w:pPr>
            <w:rPr><w:b/><w:color w:val="1B2542"/><w:sz w:val="36"/><w:szCs w:val="36"/></w:rPr>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Heading1">
            <w:name w:val="heading 1"/>
            <w:basedOn w:val="Normal"/>
            <w:pPr><w:spacing w:before="240" w:after="120"/></w:pPr>
            <w:rPr><w:b/><w:color w:val="2B3A67"/><w:sz w:val="28"/><w:szCs w:val="28"/></w:rPr>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Heading2">
            <w:name w:val="heading 2"/>
            <w:basedOn w:val="Normal"/>
            <w:pPr><w:spacing w:before="180" w:after="80"/></w:pPr>
            <w:rPr><w:b/><w:color w:val="334155"/><w:sz w:val="24"/><w:szCs w:val="24"/></w:rPr>
          </w:style>
        </w:styles>
    """.trimIndent()

    private fun buildDocumentXml(spec: DocxDocumentSpec): String {
        val sb = StringBuilder(4096)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append('\n')
        sb.append("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">""")
        sb.append("<w:body>")

        if (spec.title.isNotBlank()) {
            appendParagraph(
                sb,
                DocxParagraphBlock(
                    text = spec.title.trim(),
                    style = DocxParagraphStyle.TITLE
                )
            )
        }
        if (!spec.subtitle.isNullOrBlank()) {
            appendParagraph(
                sb,
                DocxParagraphBlock(
                    text = spec.subtitle.trim(),
                    style = DocxParagraphStyle.NORMAL,
                    isItalic = true
                )
            )
        }

        if (spec.paragraphs.isEmpty()) {
            appendParagraph(sb, DocxParagraphBlock(text = ""))
        } else {
            spec.paragraphs.forEach { block ->
                appendParagraph(sb, block)
            }
        }

        // Standard A4 section properties (11906 x 16838 twips, 1-inch margins)
        sb.append(
            """<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="708" w:footer="708" w:gutter="0"/></w:sectPr>"""
        )
        sb.append("</w:body></w:document>")
        return sb.toString()
    }

    private fun appendParagraph(sb: StringBuilder, block: DocxParagraphBlock) {
        sb.append("<w:p>")
        sb.append("<w:pPr>")
        sb.append("""<w:pStyle w:val="${block.style.styleId}"/>""")
        if (block.pageBreakBefore) {
            sb.append("<w:pageBreakBefore/>")
        }
        if (block.isRightToLeft) {
            sb.append("<w:bidi/>")
        }
        sb.append("</w:pPr>")

        val lines = block.text.replace("\r\n", "\n").replace("\r", "\n").split('\n')
        lines.forEachIndexed { idx, line ->
            sb.append("<w:r>")
            if (block.isBold || block.isItalic || block.isRightToLeft) {
                sb.append("<w:rPr>")
                if (block.isBold) sb.append("<w:b/>")
                if (block.isItalic) sb.append("<w:i/>")
                if (block.isRightToLeft) sb.append("<w:rtl/>")
                sb.append("</w:rPr>")
            }
            if (idx > 0) {
                sb.append("<w:br/>")
            }
            sb.append("""<w:t xml:space="preserve">""")
            sb.append(escapeXml(line))
            sb.append("</w:t>")
            sb.append("</w:r>")
        }
        sb.append("</w:p>")
    }

    internal fun escapeXml(raw: String): String {
        val out = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                '\t', '\n', '\r' -> out.append(ch)
                else -> {
                    // Strip invalid XML 1.0 control characters so Word/Excel never reject the package
                    val code = ch.code
                    if (code >= 0x20 || code == 0x9 || code == 0xA || code == 0xD) {
                        out.append(ch)
                    }
                }
            }
        }
        return out.toString()
    }
}
