package com.srapps.pageone.tools.ooxml

import android.graphics.BitmapFactory
import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile
import kotlin.math.abs

/**
 * Pure-Kotlin native Android OOXML `.docx` reader built on `java.util.zip.ZipFile` and
 * Android's `XmlPullParser` (zero Apache POI, zero `java.awt`/`javax.xml` crashes).
 *
 * Parses:
 * - Page setup (`w:pgSz`, `w:orient`, `w:pgMar`), headers & footers (`header1.xml`, `footer1.xml`)
 * - Paragraphs (alignment, styles, bullet/numbered list resolution via `numbering.xml`, spacing, RTL)
 * - Inline runs (font family, font size, bold, italic, underline, text color, highlight color, line breaks)
 * - Tables (`w:tbl`, `w:tr`, `w:tc`, header row detection)
 * - Embedded images (`w:drawing` -> `a:blip r:embed` -> `word/_rels/document.xml.rels` -> `word/media/`)
 *
 * Also preserves unknown/unsupported ZIP parts inside [DocModel.preservedZipParts] to minimize
 * formatting loss on round-trip saves, and emits honest [DocUnsupportedWarning] items when macros,
 * charts, SmartArt, comments, or equations are detected.
 */
object DocxPackageParser {

    private val CORE_REGENERATED_PARTS = setOf(
        "[Content_Types].xml",
        "_rels/.rels",
        "word/document.xml",
        "word/_rels/document.xml.rels",
        "word/styles.xml",
        "word/numbering.xml",
        "word/header1.xml",
        "word/footer1.xml"
    )

    suspend fun parseFile(
        docxFile: File,
        fallbackTitle: String = docxFile.nameWithoutExtension
    ): DocModel = withContext(Dispatchers.IO) {
        if (!docxFile.exists() || docxFile.length() == 0L) {
            throw IOException("DOCX file could not be read.")
        }

        val allEntries = LinkedHashMap<String, ByteArray>()
        ZipFile(docxFile).use { zip ->
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!entry.isDirectory) {
                    // Guard against malformed zip bombs (max 32 MB per part)
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    if (bytes.size <= 32 * 1024 * 1024) {
                        allEntries[entry.name] = bytes
                    }
                }
            }
        }

        val documentXmlBytes = allEntries["word/document.xml"]
            ?: throw IOException("Invalid DOCX archive: missing word/document.xml.")

        val warnings = mutableListOf<DocUnsupportedWarning>()
        detectUnsupportedParts(allEntries.keys, warnings)

        val rels = allEntries["word/_rels/document.xml.rels"]
            ?.let(::parseRelationships)
            .orEmpty()

        val numberingMap = allEntries["word/numbering.xml"]
            ?.let(::parseNumberingStyles)
            .orEmpty()

        val docXmlString = documentXmlBytes.toString(Charsets.UTF_8)
        detectUnsupportedDocumentXmlFeatures(docXmlString, warnings)

        val parsed = parseDocumentXml(
            xmlBytes = documentXmlBytes,
            rels = rels,
            allEntries = allEntries,
            numberingMap = numberingMap
        )

        val headerTarget = parsed.headerRelId?.let { rels[it] } ?: "header1.xml"
        val footerTarget = parsed.footerRelId?.let { rels[it] } ?: "footer1.xml"
        val headerText = resolveWordPart(allEntries, headerTarget)?.let(::extractSimpleXmlText).orEmpty()
        val footerText = resolveWordPart(allEntries, footerTarget)?.let(::extractSimpleXmlText).orEmpty()

        val finalPageSetup = parsed.pageSetup.copy(
            headerText = headerText,
            footerText = footerText
        )

        // Preserve non-regenerated unknown parts (themes, charts, diagrams, settings, docProps, macros, customXml)
        val preserved = LinkedHashMap<String, ByteArray>()
        allEntries.forEach { (name, bytes) ->
            if (name !in CORE_REGENERATED_PARTS && !name.startsWith("word/media/")) {
                preserved[name] = bytes
            }
        }

        DocModel(
            title = fallbackTitle.ifBlank { "Untitled Document" },
            pageSetup = finalPageSetup,
            blocks = parsed.blocks.ifEmpty { listOf(DocBlock.ParagraphBlock()) },
            preservedZipParts = preserved,
            warnings = warnings.distinctBy { it.code }
        )
    }

    private fun resolveWordPart(allEntries: Map<String, ByteArray>, target: String): ByteArray? {
        val clean = target.removePrefix("/")
        return allEntries[clean] ?: allEntries["word/$clean"]
    }

    private fun detectUnsupportedParts(
        entryNames: Set<String>,
        warnings: MutableList<DocUnsupportedWarning>
    ) {
        if (entryNames.any { it.contains("vbaProject", ignoreCase = true) }) {
            warnings += DocUnsupportedWarning(
                code = "MACROS",
                label = "VBA Macros Detected",
                detail = "Macros are not executed on Android for safety. Macro binaries are preserved in the package."
            )
        }
        if (entryNames.any { it.startsWith("word/charts/", ignoreCase = true) }) {
            warnings += DocUnsupportedWarning(
                code = "CHARTS",
                label = "Embedded Charts Present",
                detail = "Charts cannot be edited visually here; raw chart XML parts are preserved where possible."
            )
        }
        if (entryNames.any { it.startsWith("word/diagrams/", ignoreCase = true) }) {
            warnings += DocUnsupportedWarning(
                code = "SMARTART",
                label = "SmartArt Diagrams Present",
                detail = "SmartArt graphics are outside block text editing; raw diagram XML parts are preserved."
            )
        }
        if (entryNames.any { it.equals("word/comments.xml", ignoreCase = true) }) {
            warnings += DocUnsupportedWarning(
                code = "COMMENTS",
                label = "Review Comments Preserved",
                detail = "Document review comments are preserved in the archive but not shown inline."
            )
        }
    }

    private fun detectUnsupportedDocumentXmlFeatures(
        xml: String,
        warnings: MutableList<DocUnsupportedWarning>
    ) {
        if (xml.contains("<m:oMath", ignoreCase = true) || xml.contains("oMathPara", ignoreCase = true)) {
            warnings += DocUnsupportedWarning(
                code = "EQUATIONS",
                label = "Math Equations Detected",
                detail = "Complex Office Math equations may simplify to plain text on save."
            )
        }
        if (xml.contains("<w:txbxContent", ignoreCase = true) || xml.contains("<wp:anchor", ignoreCase = true)) {
            warnings += DocUnsupportedWarning(
                code = "FLOATING_SHAPES",
                label = "Floating Shapes / Text Boxes",
                detail = "Floating shapes and anchored text boxes may reflow into linear paragraphs when edited."
            )
        }
    }

    private fun parseRelationships(bytes: ByteArray): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name.endsWith("Relationship")) {
                    val id = parser.getAttributeValue(null, "Id")
                    val target = parser.getAttributeValue(null, "Target")
                    if (!id.isNullOrBlank() && !target.isNullOrBlank()) {
                        map[id] = target
                    }
                }
                event = parser.next()
            }
        }
        return map
    }

    /**
     * Resolves `numId` -> [DocListStyle] using `word/numbering.xml`.
     */
    private fun parseNumberingStyles(bytes: ByteArray): Map<String, DocListStyle> {
        val abstractToStyle = HashMap<String, DocListStyle>()
        val numIdToAbstract = HashMap<String, String>()

        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(ByteArrayInputStream(bytes), "UTF-8")

            var currentAbstractId: String? = null
            var currentNumId: String? = null
            var event = parser.eventType

            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        val tag = localName(parser.name)
                        when (tag) {
                            "abstractNum" -> currentAbstractId = attrVal(parser, "abstractNumId")
                            "numFmt" -> {
                                val fmt = attrVal(parser, "val")?.lowercase().orEmpty()
                                val aid = currentAbstractId
                                if (aid != null && aid !in abstractToStyle) {
                                    abstractToStyle[aid] = if (fmt == "bullet") {
                                        DocListStyle.BULLET
                                    } else {
                                        DocListStyle.NUMBERED
                                    }
                                }
                            }
                            "num" -> currentNumId = attrVal(parser, "numId")
                            "abstractNumId" -> {
                                val aid = attrVal(parser, "val")
                                val nid = currentNumId
                                if (nid != null && aid != null) {
                                    numIdToAbstract[nid] = aid
                                }
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        when (localName(parser.name)) {
                            "abstractNum" -> currentAbstractId = null
                            "num" -> currentNumId = null
                        }
                    }
                }
                event = parser.next()
            }
        }

        val resolved = HashMap<String, DocListStyle>()
        numIdToAbstract.forEach { (numId, aid) ->
            resolved[numId] = abstractToStyle[aid] ?: DocListStyle.BULLET
        }
        return resolved
    }

    private fun extractSimpleXmlText(bytes: ByteArray): String {
        val sb = StringBuilder()
        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    val tag = localName(parser.name)
                    if (tag == "t") {
                        sb.append(parser.nextText())
                    } else if (tag == "br" || tag == "p") {
                        if (sb.isNotEmpty() && sb.last() != '\n') sb.append(' ')
                    }
                }
                event = parser.next()
            }
        }
        return sb.toString().trim()
    }

    private data class ParsedBodyResult(
        val blocks: List<DocBlock>,
        val pageSetup: DocPageSetup,
        val headerRelId: String?,
        val footerRelId: String?
    )

    private fun parseDocumentXml(
        xmlBytes: ByteArray,
        rels: Map<String, String>,
        allEntries: Map<String, ByteArray>,
        numberingMap: Map<String, DocListStyle>
    ): ParsedBodyResult {
        val blocks = mutableListOf<DocBlock>()
        var pageSetup = DocPageSetup()
        var headerRelId: String? = null
        var footerRelId: String? = null

        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && localName(parser.name) == "body") {
                var bodyDepth = parser.depth
                event = parser.next()
                while (!(event == XmlPullParser.END_TAG && parser.depth == bodyDepth && localName(parser.name) == "body") &&
                    event != XmlPullParser.END_DOCUMENT
                ) {
                    if (event == XmlPullParser.START_TAG && parser.depth == bodyDepth + 1) {
                        when (localName(parser.name)) {
                            "p" -> {
                                val parsedPara = readParagraph(parser, rels, allEntries, numberingMap)
                                blocks.addAll(parsedPara)
                            }
                            "tbl" -> {
                                readTable(parser)?.let { blocks += it }
                            }
                            "sectPr" -> {
                                val sect = readSectPr(parser)
                                pageSetup = sect.first
                                headerRelId = sect.second ?: headerRelId
                                footerRelId = sect.third ?: footerRelId
                            }
                        }
                    }
                    event = parser.next()
                }
            }
            event = parser.next()
        }

        return ParsedBodyResult(
            blocks = blocks,
            pageSetup = pageSetup,
            headerRelId = headerRelId,
            footerRelId = footerRelId
        )
    }

    private fun readParagraph(
        parser: XmlPullParser,
        rels: Map<String, String>,
        allEntries: Map<String, ByteArray>,
        numberingMap: Map<String, DocListStyle>
    ): List<DocBlock> {
        val pDepth = parser.depth
        var alignment = DocAlignment.LEFT
        var listStyle = DocListStyle.NONE
        var headingLevel = 0
        var spaceBeforePt = 0f
        var spaceAfterPt = 6f
        var isRtl = false

        val runs = mutableListOf<DocTextRun>()
        val extractedImages = mutableListOf<DocBlock.ImageBlock>()

        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.depth == pDepth && localName(parser.name) == "p") &&
            event != XmlPullParser.END_DOCUMENT
        ) {
            if (event == XmlPullParser.START_TAG) {
                when (localName(parser.name)) {
                    "pPr" -> {
                        val prDepth = parser.depth
                        var e2 = parser.next()
                        while (!(e2 == XmlPullParser.END_TAG && parser.depth == prDepth && localName(parser.name) == "pPr") &&
                            e2 != XmlPullParser.END_DOCUMENT
                        ) {
                            if (e2 == XmlPullParser.START_TAG) {
                                when (localName(parser.name)) {
                                    "jc" -> alignment = DocAlignment.fromOoxml(attrVal(parser, "val"))
                                    "pStyle" -> {
                                        val styleVal = attrVal(parser, "val").orEmpty().lowercase()
                                        headingLevel = when {
                                            styleVal == "title" || styleVal == "heading1" || styleVal == "heading 1" -> 1
                                            styleVal == "heading2" || styleVal == "heading 2" -> 2
                                            else -> 0
                                        }
                                    }
                                    "numId" -> {
                                        val nid = attrVal(parser, "val")
                                        if (!nid.isNullOrBlank() && nid != "0") {
                                            listStyle = numberingMap[nid] ?: DocListStyle.BULLET
                                        }
                                    }
                                    "spacing" -> {
                                        attrVal(parser, "before")?.toFloatOrNull()?.let { spaceBeforePt = it / 20f }
                                        attrVal(parser, "after")?.toFloatOrNull()?.let { spaceAfterPt = it / 20f }
                                    }
                                    "bidi" -> isRtl = true
                                }
                            }
                            e2 = parser.next()
                        }
                    }

                    "r" -> {
                        val (run, imgs) = readRun(parser, headingLevel, rels, allEntries)
                        if (run != null) runs += run
                        extractedImages.addAll(imgs)
                    }
                }
            }
            event = parser.next()
        }

        val result = mutableListOf<DocBlock>()
        if (runs.isNotEmpty() || extractedImages.isEmpty()) {
            val normalizedRuns = mergeAdjacentIdenticalRuns(runs).ifEmpty {
                listOf(
                    DocTextRun(
                        text = "",
                        fontSizePt = when (headingLevel) {
                            1 -> 18f
                            2 -> 14f
                            else -> 11f
                        },
                        isBold = headingLevel > 0
                    )
                )
            }
            result += DocBlock.ParagraphBlock(
                runs = normalizedRuns,
                alignment = alignment,
                listStyle = listStyle,
                spaceBeforePt = spaceBeforePt,
                spaceAfterPt = spaceAfterPt,
                headingLevel = headingLevel,
                isRightToLeft = isRtl
            )
        }
        result.addAll(extractedImages)
        return result
    }

    private fun readRun(
        parser: XmlPullParser,
        headingLevel: Int,
        rels: Map<String, String>,
        allEntries: Map<String, ByteArray>
    ): Pair<DocTextRun?, List<DocBlock.ImageBlock>> {
        val rDepth = parser.depth
        var fontFamily = DocFontFamily.SANS_SERIF
        var fontSizePt = when (headingLevel) {
            1 -> 18f
            2 -> 14f
            else -> 11f
        }
        var isBold = headingLevel > 0
        var isItalic = false
        var isUnderline = false
        var textColorHex = if (headingLevel > 0) "#2B3A67" else "#141824"
        var highlightColorHex: String? = null

        val textBuf = StringBuilder()
        val images = mutableListOf<DocBlock.ImageBlock>()
        var pendingExtentW = 360f
        var pendingExtentH = 240f

        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.depth == rDepth && localName(parser.name) == "r") &&
            event != XmlPullParser.END_DOCUMENT
        ) {
            if (event == XmlPullParser.START_TAG) {
                when (localName(parser.name)) {
                    "rFonts" -> {
                        val f = attrVal(parser, "ascii")
                            ?: attrVal(parser, "hAnsi")
                            ?: attrVal(parser, "cs")
                        if (!f.isNullOrBlank()) {
                            fontFamily = DocFontFamily.fromOoxmlFontName(f)
                        }
                    }
                    "sz" -> {
                        attrVal(parser, "val")?.toFloatOrNull()?.let { halfPts ->
                            fontSizePt = (halfPts / 2f).coerceIn(8f, 48f)
                        }
                    }
                    "b" -> {
                        val v = attrVal(parser, "val")
                        isBold = v == null || (v != "0" && !v.equals("false", ignoreCase = true))
                    }
                    "i" -> {
                        val v = attrVal(parser, "val")
                        isItalic = v == null || (v != "0" && !v.equals("false", ignoreCase = true))
                    }
                    "u" -> {
                        val v = attrVal(parser, "val")
                        isUnderline = v == null || !v.equals("none", ignoreCase = true)
                    }
                    "color" -> {
                        val v = attrVal(parser, "val")
                        if (!v.isNullOrBlank() && !v.equals("auto", ignoreCase = true) && v.length == 6) {
                            textColorHex = "#${v.uppercase()}"
                        }
                    }
                    "highlight" -> {
                        highlightColorHex = DocTextRun.fromOoxmlHighlightName(attrVal(parser, "val"))
                    }
                    "t" -> {
                        textBuf.append(parser.nextText())
                    }
                    "br" -> textBuf.append('\n')
                    "tab" -> textBuf.append("    ")
                    "extent" -> {
                        // OOXML EMUs: 12700 EMU = 1 pt
                        val cx = attrVal(parser, "cx")?.toLongOrNull()
                        val cy = attrVal(parser, "cy")?.toLongOrNull()
                        if (cx != null && cx > 0 && cy != null && cy > 0) {
                            pendingExtentW = (cx / 12700f).coerceIn(48f, 520f)
                            pendingExtentH = (cy / 12700f).coerceIn(36f, 680f)
                        }
                    }
                    "blip" -> {
                        val relId = attrVal(parser, "embed")
                        val target = relId?.let { rels[it] }
                        val mediaBytes = target?.let { resolveWordPart(allEntries, it) }
                        if (target != null && mediaBytes != null && mediaBytes.isNotEmpty()) {
                            val fileName = target.substringAfterLast('/')
                            val contentType = if (fileName.endsWith(".png", ignoreCase = true)) {
                                "image/png"
                            } else {
                                "image/jpeg"
                            }
                            val (wPt, hPt) = computeSafeImagePts(mediaBytes, pendingExtentW, pendingExtentH)
                            images += DocBlock.ImageBlock(
                                mediaFileName = fileName,
                                contentType = contentType,
                                imageBytes = mediaBytes,
                                widthPt = wPt,
                                heightPt = hPt
                            )
                        }
                    }
                }
            }
            event = parser.next()
        }

        val run = if (textBuf.isNotEmpty()) {
            DocTextRun(
                text = textBuf.toString(),
                fontFamily = fontFamily,
                fontSizePt = fontSizePt,
                isBold = isBold,
                isItalic = isItalic,
                isUnderline = isUnderline,
                textColorHex = textColorHex,
                highlightColorHex = highlightColorHex
            )
        } else {
            null
        }
        return run to images
    }

    private fun readTable(parser: XmlPullParser): DocBlock.TableBlock? {
        val tblDepth = parser.depth
        val rows = mutableListOf<List<String>>()
        var hasHeaderRow = false

        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.depth == tblDepth && localName(parser.name) == "tbl") &&
            event != XmlPullParser.END_DOCUMENT
        ) {
            if (event == XmlPullParser.START_TAG && localName(parser.name) == "tr") {
                val trDepth = parser.depth
                val rowCells = mutableListOf<String>()
                var eRow = parser.next()
                while (!(eRow == XmlPullParser.END_TAG && parser.depth == trDepth && localName(parser.name) == "tr") &&
                    eRow != XmlPullParser.END_DOCUMENT
                ) {
                    if (eRow == XmlPullParser.START_TAG) {
                        val tag = localName(parser.name)
                        if (tag == "tblHeader" && rows.isEmpty()) {
                            hasHeaderRow = true
                        } else if (tag == "tc") {
                            val tcDepth = parser.depth
                            val cellText = StringBuilder()
                            var eCell = parser.next()
                            while (!(eCell == XmlPullParser.END_TAG && parser.depth == tcDepth && localName(parser.name) == "tc") &&
                                eCell != XmlPullParser.END_DOCUMENT
                            ) {
                                if (eCell == XmlPullParser.START_TAG) {
                                    when (localName(parser.name)) {
                                        "t" -> cellText.append(parser.nextText())
                                        "br" -> cellText.append('\n')
                                        "shd" -> {
                                            val fill = attrVal(parser, "fill")
                                            if (rows.isEmpty() && !fill.isNullOrBlank() &&
                                                !fill.equals("auto", true) && !fill.equals("FFFFFF", true)
                                            ) {
                                                hasHeaderRow = true
                                            }
                                        }
                                    }
                                } else if (eCell == XmlPullParser.END_TAG && localName(parser.name) == "p") {
                                    if (cellText.isNotEmpty() && cellText.last() != '\n') {
                                        cellText.append('\n')
                                    }
                                }
                                eCell = parser.next()
                            }
                            rowCells += cellText.toString().trim()
                        }
                    }
                    eRow = parser.next()
                }
                if (rowCells.isNotEmpty()) {
                    rows += rowCells
                }
            }
            event = parser.next()
        }

        if (rows.isEmpty()) return null
        val maxCols = rows.maxOf { it.size }.coerceAtLeast(1)
        val normalized = rows.map { row ->
            if (row.size == maxCols) row else row + List(maxCols - row.size) { "" }
        }
        return DocBlock.TableBlock(rows = normalized, hasHeaderRow = hasHeaderRow)
    }

    private fun readSectPr(parser: XmlPullParser): Triple<DocPageSetup, String?, String?> {
        val sectDepth = parser.depth
        var pageSize = DocPageSize.A4
        var orientation = DocOrientation.PORTRAIT
        var margins = DocMarginPreset.NORMAL.toMargins()
        var headerRelId: String? = null
        var footerRelId: String? = null

        var event = parser.next()
        while (!(event == XmlPullParser.END_TAG && parser.depth == sectDepth && localName(parser.name) == "sectPr") &&
            event != XmlPullParser.END_DOCUMENT
        ) {
            if (event == XmlPullParser.START_TAG) {
                when (localName(parser.name)) {
                    "pgSz" -> {
                        val w = attrVal(parser, "w")?.toIntOrNull() ?: DocPageSize.A4.widthTwips
                        val h = attrVal(parser, "h")?.toIntOrNull() ?: DocPageSize.A4.heightTwips
                        val orientAttr = attrVal(parser, "orient")
                        orientation = if (orientAttr.equals("landscape", ignoreCase = true) || w > h) {
                            DocOrientation.LANDSCAPE
                        } else {
                            DocOrientation.PORTRAIT
                        }
                        val shortEdge = minOf(w, h)
                        pageSize = if (abs(shortEdge - DocPageSize.LETTER.widthTwips) < abs(shortEdge - DocPageSize.A4.widthTwips)) {
                            DocPageSize.LETTER
                        } else {
                            DocPageSize.A4
                        }
                    }
                    "pgMar" -> {
                        margins = DocMargins(
                            topTwips = attrVal(parser, "top")?.toIntOrNull() ?: 1440,
                            bottomTwips = attrVal(parser, "bottom")?.toIntOrNull() ?: 1440,
                            leftTwips = attrVal(parser, "left")?.toIntOrNull() ?: 1440,
                            rightTwips = attrVal(parser, "right")?.toIntOrNull() ?: 1440
                        )
                    }
                    "headerReference" -> {
                        val type = attrVal(parser, "type")
                        if (type == null || type.equals("default", ignoreCase = true)) {
                            headerRelId = attrVal(parser, "id")
                        }
                    }
                    "footerReference" -> {
                        val type = attrVal(parser, "type")
                        if (type == null || type.equals("default", ignoreCase = true)) {
                            footerRelId = attrVal(parser, "id")
                        }
                    }
                }
            }
            event = parser.next()
        }

        val matchedPreset = DocMarginPreset.entries.firstOrNull { preset ->
            preset != DocMarginPreset.CUSTOM &&
                abs(preset.toMargins().topTwips - margins.topTwips) <= 40 &&
                abs(preset.toMargins().bottomTwips - margins.bottomTwips) <= 40 &&
                abs(preset.toMargins().leftTwips - margins.leftTwips) <= 40 &&
                abs(preset.toMargins().rightTwips - margins.rightTwips) <= 40
        } ?: DocMarginPreset.CUSTOM

        return Triple(
            DocPageSetup(
                pageSize = pageSize,
                orientation = orientation,
                marginPreset = matchedPreset,
                margins = margins
            ),
            headerRelId,
            footerRelId
        )
    }

    private fun mergeAdjacentIdenticalRuns(runs: List<DocTextRun>): List<DocTextRun> {
        if (runs.size <= 1) return runs
        val merged = mutableListOf<DocTextRun>()
        for (run in runs) {
            val prev = merged.lastOrNull()
            if (prev != null &&
                prev.fontFamily == run.fontFamily &&
                prev.fontSizePt == run.fontSizePt &&
                prev.isBold == run.isBold &&
                prev.isItalic == run.isItalic &&
                prev.isUnderline == run.isUnderline &&
                prev.textColorHex == run.textColorHex &&
                prev.highlightColorHex == run.highlightColorHex
            ) {
                merged[merged.lastIndex] = prev.copy(text = prev.text + run.text)
            } else {
                merged += run
            }
        }
        return merged
    }

    private fun computeSafeImagePts(
        bytes: ByteArray,
        hintW: Float,
        hintH: Float
    ): Pair<Float, Float> {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        return if (opts.outWidth > 0 && opts.outHeight > 0) {
            val aspect = opts.outHeight.toFloat() / opts.outWidth.toFloat()
            val w = hintW.coerceIn(80f, 460f)
            val h = (w * aspect).coerceIn(50f, 600f)
            w to h
        } else {
            hintW to hintH
        }
    }

    private fun localName(raw: String?): String =
        raw?.substringAfter(':') ?: ""

    private fun attrVal(parser: XmlPullParser, localAttr: String): String? {
        for (i in 0 until parser.attributeCount) {
            val name = parser.getAttributeName(i)
            if (name == localAttr || name.substringAfter(':') == localAttr) {
                return parser.getAttributeValue(i)
            }
        }
        return null
    }
}
