package com.srapps.pageone.tools.ooxml

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/**
 * Pure-Kotlin, zero-AGPL OOXML `.docx` package writer producing genuine
 * Microsoft Word, Google Docs, and LibreOffice compatible archives:
 * - `[Content_Types].xml`
 * - `_rels/.rels`
 * - `word/document.xml`
 * - `word/_rels/document.xml.rels`
 * - `word/styles.xml`
 * - `word/numbering.xml`
 * - `word/header1.xml` & `word/footer1.xml`
 * - `word/media/`
 * - Preserved unknown XML/binary parts from [DocModel.preservedZipParts]
 */
object DocxPackageWriter {

    private val CORE_OWNED_ENTRIES = setOf(
        "[Content_Types].xml",
        "_rels/.rels",
        "word/document.xml",
        "word/_rels/document.xml.rels",
        "word/styles.xml",
        "word/numbering.xml",
        "word/header1.xml",
        "word/footer1.xml"
    )

    private data class EmbeddedMediaRef(
        val relId: String,
        val drawingId: Int,
        val zipPath: String,
        val targetInWordRels: String,
        val block: DocBlock.ImageBlock
    )

    suspend fun writeDocModel(
        model: DocModel,
        outputFile: File
    ): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()

        val imageRefs = mutableListOf<EmbeddedMediaRef>()
        var mediaCounter = 1
        model.blocks.filterIsInstance<DocBlock.ImageBlock>().forEach { img ->
            val ext = if (img.contentType.contains("png", ignoreCase = true) ||
                img.mediaFileName.endsWith(".png", ignoreCase = true)
            ) "png" else "jpeg"
            val targetName = "image$mediaCounter.$ext"
            imageRefs += EmbeddedMediaRef(
                relId = "rIdImg$mediaCounter",
                drawingId = mediaCounter,
                zipPath = "word/media/$targetName",
                targetInWordRels = "media/$targetName",
                block = img
            )
            mediaCounter++
        }
        val imageRefById = imageRefs.associateBy { it.block.id }

        val hasHeader = model.pageSetup.headerText.isNotBlank()
        val hasFooter = model.pageSetup.footerText.isNotBlank()

        val preservedFiltered = model.preservedZipParts.filterKeys { key ->
            key !in CORE_OWNED_ENTRIES && !key.startsWith("word/media/")
        }

        ZipOutputStream(BufferedOutputStream(FileOutputStream(outputFile))).use { zip ->
            writeStringEntry(
                zip,
                "[Content_Types].xml",
                buildContentTypesXml(hasHeader, hasFooter, preservedFiltered.keys)
            )
            writeStringEntry(zip, "_rels/.rels", buildRootRelsXml())
            writeStringEntry(
                zip,
                "word/_rels/document.xml.rels",
                buildDocumentRelsXml(hasHeader, hasFooter, imageRefs)
            )
            writeStringEntry(zip, "word/styles.xml", buildStylesXml())
            writeStringEntry(zip, "word/numbering.xml", buildNumberingXml())

            if (hasHeader) {
                writeStringEntry(zip, "word/header1.xml", buildHeaderFooterXml("hdr", model.pageSetup.headerText))
            }
            if (hasFooter) {
                writeStringEntry(zip, "word/footer1.xml", buildHeaderFooterXml("ftr", model.pageSetup.footerText))
            }

            writeStringEntry(
                zip,
                "word/document.xml",
                buildDocumentXml(model, hasHeader, hasFooter, imageRefById)
            )

            // Write embedded media binaries
            imageRefs.forEach { ref ->
                writeBytesEntry(zip, ref.zipPath, ref.block.imageBytes)
            }

            // Re-emit preserved unknown ZIP parts so round-trip saves retain theme/settings/charts/docProps
            preservedFiltered.forEach { (entryPath, bytes) ->
                writeBytesEntry(zip, entryPath, bytes)
            }
        }

        if (!outputFile.exists() || outputFile.length() == 0L) {
            throw IOException("Failed to write DOCX package.")
        }
        outputFile
    }

    private fun writeStringEntry(zip: ZipOutputStream, entryName: String, content: String) {
        writeBytesEntry(zip, entryName, content.toByteArray(Charsets.UTF_8))
    }

    private fun writeBytesEntry(zip: ZipOutputStream, entryName: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(entryName))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun buildContentTypesXml(
        hasHeader: Boolean,
        hasFooter: Boolean,
        preservedParts: Set<String>
    ): String {
        val sb = StringBuilder(1024)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append('\n')
        sb.append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
        sb.append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        sb.append("""<Default Extension="xml" ContentType="application/xml"/>""")
        sb.append("""<Default Extension="png" ContentType="image/png"/>""")
        sb.append("""<Default Extension="jpg" ContentType="image/jpeg"/>""")
        sb.append("""<Default Extension="jpeg" ContentType="image/jpeg"/>""")
        sb.append("""<Default Extension="bin" ContentType="application/octet-stream"/>""")
        sb.append("""<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>""")
        sb.append("""<Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>""")
        sb.append("""<Override PartName="/word/numbering.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml"/>""")
        if (hasHeader) {
            sb.append("""<Override PartName="/word/header1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml"/>""")
        }
        if (hasFooter) {
            sb.append("""<Override PartName="/word/footer1.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml"/>""")
        }
        if ("word/settings.xml" in preservedParts) {
            sb.append("""<Override PartName="/word/settings.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.settings+xml"/>""")
        }
        if ("word/fontTable.xml" in preservedParts) {
            sb.append("""<Override PartName="/word/fontTable.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.fontTable+xml"/>""")
        }
        sb.append("</Types>")
        return sb.toString()
    }

    private fun buildRootRelsXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
        </Relationships>
    """.trimIndent()

    private fun buildDocumentRelsXml(
        hasHeader: Boolean,
        hasFooter: Boolean,
        imageRefs: List<EmbeddedMediaRef>
    ): String {
        val sb = StringBuilder(512)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append('\n')
        sb.append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
        sb.append("""<Relationship Id="rIdStyles" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>""")
        sb.append("""<Relationship Id="rIdNumbering" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering" Target="numbering.xml"/>""")
        if (hasHeader) {
            sb.append("""<Relationship Id="rIdHeader1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/header" Target="header1.xml"/>""")
        }
        if (hasFooter) {
            sb.append("""<Relationship Id="rIdFooter1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer" Target="footer1.xml"/>""")
        }
        imageRefs.forEach { ref ->
            sb.append(
                """<Relationship Id="${ref.relId}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="${ref.targetInWordRels}"/>"""
            )
        }
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun buildStylesXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:docDefaults>
            <w:rPrDefault>
              <w:rPr>
                <w:rFonts w:ascii="Noto Sans" w:hAnsi="Noto Sans" w:cs="Noto Sans"/>
                <w:sz w:val="22"/>
                <w:szCs w:val="22"/>
                <w:color w:val="141824"/>
              </w:rPr>
            </w:rPrDefault>
            <w:pPrDefault>
              <w:pPr>
                <w:spacing w:after="120" w:line="276" w:lineRule="auto"/>
              </w:pPr>
            </w:pPrDefault>
          </w:docDefaults>
          <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
            <w:name w:val="Normal"/>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Heading1">
            <w:name w:val="heading 1"/>
            <w:basedOn w:val="Normal"/>
            <w:pPr><w:spacing w:before="200" w:after="100"/></w:pPr>
            <w:rPr><w:b/><w:color w:val="2B3A67"/><w:sz w:val="36"/><w:szCs w:val="36"/></w:rPr>
          </w:style>
          <w:style w:type="paragraph" w:styleId="Heading2">
            <w:name w:val="heading 2"/>
            <w:basedOn w:val="Normal"/>
            <w:pPr><w:spacing w:before="160" w:after="80"/></w:pPr>
            <w:rPr><w:b/><w:color w:val="2B3A67"/><w:sz w:val="28"/><w:szCs w:val="28"/></w:rPr>
          </w:style>
          <w:style w:type="paragraph" w:styleId="ListParagraph">
            <w:name w:val="List Paragraph"/>
            <w:basedOn w:val="Normal"/>
            <w:pPr><w:ind w:left="720"/></w:pPr>
          </w:style>
          <w:style w:type="table" w:styleId="TableGrid">
            <w:name w:val="Table Grid"/>
            <w:tblPr>
              <w:tblBorders>
                <w:top w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:left w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:bottom w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:right w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:insideH w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
                <w:insideV w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>
              </w:tblBorders>
            </w:tblPr>
          </w:style>
        </w:styles>
    """.trimIndent()

    private fun buildNumberingXml(): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:numbering xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:abstractNum w:abstractNumId="0">
            <w:lvl w:ilvl="0">
              <w:start w:val="1"/>
              <w:numFmt w:val="bullet"/>
              <w:lvlText w:val="•"/>
              <w:lvlJc w:val="left"/>
              <w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr>
            </w:lvl>
          </w:abstractNum>
          <w:abstractNum w:abstractNumId="1">
            <w:lvl w:ilvl="0">
              <w:start w:val="1"/>
              <w:numFmt w:val="decimal"/>
              <w:lvlText w:val="%1."/>
              <w:lvlJc w:val="left"/>
              <w:pPr><w:ind w:left="720" w:hanging="360"/></w:pPr>
            </w:lvl>
          </w:abstractNum>
          <w:num w:numId="1"><w:abstractNumId w:val="0"/></w:num>
          <w:num w:numId="2"><w:abstractNumId w:val="1"/></w:num>
        </w:numbering>
    """.trimIndent()

    private fun buildHeaderFooterXml(rootTag: String, text: String): String = """
        <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        <w:$rootTag xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
          <w:p>
            <w:pPr><w:jc w:val="right"/></w:pPr>
            <w:r>
              <w:rPr><w:color w:val="64748B"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>
              <w:t xml:space="preserve">${OoxmlDocxWriter.escapeXml(text.trim())}</w:t>
            </w:r>
          </w:p>
        </w:$rootTag>
    """.trimIndent()

    private fun buildDocumentXml(
        model: DocModel,
        hasHeader: Boolean,
        hasFooter: Boolean,
        imageRefById: Map<String, EmbeddedMediaRef>
    ): String {
        val sb = StringBuilder(8192)
        sb.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sb.append('\n')
        sb.append(
            """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" """ +
                """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships" """ +
                """xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" """ +
                """xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" """ +
                """xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">"""
        )
        sb.append("<w:body>")

        val blocks = model.blocks.ifEmpty { listOf(DocBlock.ParagraphBlock()) }
        blocks.forEach { block ->
            when (block) {
                is DocBlock.ParagraphBlock -> appendParagraph(sb, block)
                is DocBlock.TableBlock -> appendTable(sb, block, model.pageSetup)
                is DocBlock.ImageBlock -> {
                    imageRefById[block.id]?.let { ref ->
                        appendImageParagraph(sb, ref)
                    }
                }
            }
        }

        // Section properties (exact page size, orientation, margins, headers & footers)
        val ps = model.pageSetup
        sb.append("<w:sectPr>")
        if (hasHeader) {
            sb.append("""<w:headerReference w:type="default" r:id="rIdHeader1"/>""")
        }
        if (hasFooter) {
            sb.append("""<w:footerReference w:type="default" r:id="rIdFooter1"/>""")
        }
        val orientAttr = if (ps.orientation == DocOrientation.LANDSCAPE) """ w:orient="landscape"""" else ""
        sb.append("""<w:pgSz w:w="${ps.effectiveWidthTwips}" w:h="${ps.effectiveHeightTwips}"$orientAttr/>""")
        sb.append(
            """<w:pgMar w:top="${ps.margins.topTwips}" w:right="${ps.margins.rightTwips}" """ +
                """w:bottom="${ps.margins.bottomTwips}" w:left="${ps.margins.leftTwips}" """ +
                """w:header="708" w:footer="708" w:gutter="0"/>"""
        )
        sb.append("</w:sectPr>")
        sb.append("</w:body></w:document>")
        return sb.toString()
    }

    private fun appendParagraph(sb: StringBuilder, block: DocBlock.ParagraphBlock) {
        sb.append("<w:p>")
        sb.append("<w:pPr>")
        val styleId = when {
            block.listStyle != DocListStyle.NONE -> "ListParagraph"
            block.headingLevel == 1 -> "Heading1"
            block.headingLevel == 2 -> "Heading2"
            else -> "Normal"
        }
        sb.append("""<w:pStyle w:val="$styleId"/>""")
        if (block.listStyle == DocListStyle.BULLET) {
            sb.append("""<w:numPr><w:ilvl w:val="0"/><w:numId w:val="1"/></w:numPr>""")
        } else if (block.listStyle == DocListStyle.NUMBERED) {
            sb.append("""<w:numPr><w:ilvl w:val="0"/><w:numId w:val="2"/></w:numPr>""")
        }
        val beforeTwips = (block.spaceBeforePt * 20f).roundToInt().coerceAtLeast(0)
        val afterTwips = (block.spaceAfterPt * 20f).roundToInt().coerceAtLeast(0)
        sb.append("""<w:spacing w:before="$beforeTwips" w:after="$afterTwips" w:line="276" w:lineRule="auto"/>""")
        sb.append("""<w:jc w:val="${block.alignment.ooxmlVal}"/>""")
        if (block.isRightToLeft) {
            sb.append("<w:bidi/>")
        }
        sb.append("</w:pPr>")

        block.runs.forEach { run ->
            val lines = run.text.replace("\r\n", "\n").replace("\r", "\n").split('\n')
            lines.forEachIndexed { idx, line ->
                sb.append("<w:r>")
                sb.append("<w:rPr>")
                val font = OoxmlDocxWriter.escapeXml(run.fontFamily.ooxmlName)
                sb.append("""<w:rFonts w:ascii="$font" w:hAnsi="$font" w:cs="$font"/>""")
                if (run.isBold) sb.append("<w:b/>")
                if (run.isItalic) sb.append("<w:i/>")
                if (run.isUnderline) sb.append("""<w:u w:val="single"/>""")
                val colorClean = run.textColorHex.removePrefix("#").take(6).ifBlank { "141824" }
                sb.append("""<w:color w:val="$colorClean"/>""")
                val halfPts = (run.clampedSizePt() * 2f).roundToInt()
                sb.append("""<w:sz w:val="$halfPts"/><w:szCs w:val="$halfPts"/>""")
                DocTextRun.toOoxmlHighlightName(run.highlightColorHex)?.let { hl ->
                    sb.append("""<w:highlight w:val="$hl"/>""")
                }
                if (block.isRightToLeft) sb.append("<w:rtl/>")
                sb.append("</w:rPr>")
                if (idx > 0) sb.append("<w:br/>")
                sb.append("""<w:t xml:space="preserve">""")
                sb.append(OoxmlDocxWriter.escapeXml(line))
                sb.append("</w:t>")
                sb.append("</w:r>")
            }
        }
        sb.append("</w:p>")
    }

    private fun appendTable(sb: StringBuilder, table: DocBlock.TableBlock, pageSetup: DocPageSetup) {
        if (table.rows.isEmpty()) return
        val contentTwips = (pageSetup.effectiveWidthTwips - pageSetup.margins.leftTwips - pageSetup.margins.rightTwips)
            .coerceAtLeast(3600)
        val colCount = table.columnCount
        val colTwips = contentTwips / colCount

        sb.append("<w:tbl>")
        sb.append("<w:tblPr>")
        sb.append("""<w:tblStyle w:val="TableGrid"/>""")
        sb.append("""<w:tblW w:w="$contentTwips" w:type="dxa"/>""")
        sb.append(
            """<w:tblBorders>""" +
                """<w:top w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""" +
                """<w:left w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""" +
                """<w:bottom w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""" +
                """<w:right w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""" +
                """<w:insideH w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""" +
                """<w:insideV w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""" +
                """</w:tblBorders>"""
        )
        sb.append(
            """<w:tblCellMar><w:top w:w="90" w:type="dxa"/><w:left w:w="120" w:type="dxa"/>""" +
                """<w:bottom w:w="90" w:type="dxa"/><w:right w:w="120" w:type="dxa"/></w:tblCellMar>"""
        )
        sb.append("</w:tblPr>")

        sb.append("<w:tblGrid>")
        repeat(colCount) { sb.append("""<w:gridCol w:w="$colTwips"/>""") }
        sb.append("</w:tblGrid>")

        table.rows.forEachIndexed { rowIdx, row ->
            val isHeader = table.hasHeaderRow && rowIdx == 0
            sb.append("<w:tr>")
            if (isHeader) {
                sb.append("<w:trPr><w:tblHeader/></w:trPr>")
            }
            for (c in 0 until colCount) {
                val cellText = row.getOrElse(c) { "" }
                sb.append("<w:tc>")
                sb.append("<w:tcPr>")
                sb.append("""<w:tcW w:w="$colTwips" w:type="dxa"/>""")
                if (isHeader) {
                    sb.append("""<w:shd w:val="clear" w:color="auto" w:fill="E8EDF7"/>""")
                }
                sb.append("</w:tcPr>")
                sb.append("<w:p><w:pPr><w:spacing w:before=\"40\" w:after=\"40\"/></w:pPr><w:r>")
                sb.append("<w:rPr>")
                if (isHeader) {
                    sb.append("""<w:b/><w:color w:val="1B2542"/>""")
                }
                sb.append("""<w:sz w:val="20"/><w:szCs w:val="20"/>""")
                sb.append("</w:rPr>")
                sb.append("""<w:t xml:space="preserve">${OoxmlDocxWriter.escapeXml(cellText)}</w:t>""")
                sb.append("</w:r></w:p>")
                sb.append("</w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl>")
        // Empty spacer paragraph after table so Word doesn't glue consecutive tables
        sb.append("<w:p><w:pPr><w:spacing w:after=\"80\"/></w:pPr></w:p>")
    }

    private fun appendImageParagraph(sb: StringBuilder, ref: EmbeddedMediaRef) {
        val cxEmu = (ref.block.widthPt.coerceIn(60f, 500f) * 12700f).toLong()
        val cyEmu = (ref.block.heightPt.coerceIn(40f, 640f) * 12700f).toLong()
        val picName = OoxmlDocxWriter.escapeXml(ref.block.mediaFileName)
        sb.append("<w:p><w:pPr><w:jc w:val=\"center\"/><w:spacing w:before=\"120\" w:after=\"80\"/></w:pPr><w:r><w:drawing>")
        sb.append("""<wp:inline distT="0" distB="0" distL="0" distR="0">""")
        sb.append("""<wp:extent cx="$cxEmu" cy="$cyEmu"/>""")
        sb.append("""<wp:docPr id="${ref.drawingId}" name="Picture ${ref.drawingId}"/>""")
        sb.append("""<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture">""")
        sb.append("""<pic:pic><pic:nvPicPr><pic:cNvPr id="${ref.drawingId}" name="$picName"/><pic:cNvPicPr/></pic:nvPicPr>""")
        sb.append("""<pic:blipFill><a:blip r:embed="${ref.relId}"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>""")
        sb.append("""<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="$cxEmu" cy="$cyEmu"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr>""")
        sb.append("</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>")

        if (ref.block.caption.isNotBlank()) {
            sb.append(
                """<w:p><w:pPr><w:jc w:val="center"/><w:spacing w:after="140"/></w:pPr>""" +
                    """<w:r><w:rPr><w:i/><w:color w:val="475569"/><w:sz w:val="18"/><w:szCs w:val="18"/></w:rPr>""" +
                    """<w:t xml:space="preserve">${OoxmlDocxWriter.escapeXml(ref.block.caption)}</w:t></w:r></w:p>"""
            )
        }
    }
}
