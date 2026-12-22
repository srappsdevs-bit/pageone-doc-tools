package com.srapps.pageone.tools.ooxml

import android.graphics.Typeface
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Structured native Kotlin OOXML document model powering DocForge Studio's
 * offline DOCX editor, parser, writer, and DOCX ↔ PDF conversion engine.
 *
 * Uses zero desktop Apache POI / java.awt / javax.xml dependencies.
 */
enum class DocPageSize(
    val displayName: String,
    val widthTwips: Int,
    val heightTwips: Int,
    val widthPt: Float,
    val heightPt: Float
) {
    A4(
        displayName = "A4 (210 × 297 mm)",
        widthTwips = 11906,
        heightTwips = 16838,
        widthPt = 595.3f,
        heightPt = 841.9f
    ),
    LETTER(
        displayName = "US Letter (8.5 × 11 in)",
        widthTwips = 12240,
        heightTwips = 15840,
        widthPt = 612f,
        heightPt = 792f
    )
}

enum class DocOrientation(val displayName: String) {
    PORTRAIT("Portrait"),
    LANDSCAPE("Landscape")
}

enum class DocMarginPreset(
    val displayName: String,
    val topInches: Float,
    val bottomInches: Float,
    val leftInches: Float,
    val rightInches: Float
) {
    NORMAL("Normal (1.0 in)", 1.0f, 1.0f, 1.0f, 1.0f),
    NARROW("Narrow (0.5 in)", 0.5f, 0.5f, 0.5f, 0.5f),
    MODERATE("Moderate (0.75 in L/R)", 1.0f, 1.0f, 0.75f, 0.75f),
    WIDE("Wide (1.5 in L/R)", 1.0f, 1.0f, 1.5f, 1.5f),
    CUSTOM("Custom", 1.0f, 1.0f, 1.0f, 1.0f);

    fun toMargins(): DocMargins = DocMargins.fromInches(
        top = topInches,
        bottom = bottomInches,
        left = leftInches,
        right = rightInches
    )
}

/**
 * Page margins stored in OOXML twips (1440 twips = 1 inch, 20 twips = 1 pt).
 */
data class DocMargins(
    val topTwips: Int = 1440,
    val bottomTwips: Int = 1440,
    val leftTwips: Int = 1440,
    val rightTwips: Int = 1440
) {
    val topPt: Float get() = topTwips / 20f
    val bottomPt: Float get() = bottomTwips / 20f
    val leftPt: Float get() = leftTwips / 20f
    val rightPt: Float get() = rightTwips / 20f

    val topInches: Float get() = topTwips / 1440f
    val bottomInches: Float get() = bottomTwips / 1440f
    val leftInches: Float get() = leftTwips / 1440f
    val rightInches: Float get() = rightTwips / 1440f

    val topMm: Float get() = topInches * 25.4f
    val bottomMm: Float get() = bottomInches * 25.4f
    val leftMm: Float get() = leftInches * 25.4f
    val rightMm: Float get() = rightInches * 25.4f

    companion object {
        fun fromInches(top: Float, bottom: Float, left: Float, right: Float): DocMargins =
            DocMargins(
                topTwips = (top.coerceIn(0.25f, 3.0f) * 1440f).roundToInt(),
                bottomTwips = (bottom.coerceIn(0.25f, 3.0f) * 1440f).roundToInt(),
                leftTwips = (left.coerceIn(0.25f, 3.0f) * 1440f).roundToInt(),
                rightTwips = (right.coerceIn(0.25f, 3.0f) * 1440f).roundToInt()
            )

        fun fromMm(topMm: Float, bottomMm: Float, leftMm: Float, rightMm: Float): DocMargins =
            fromInches(
                top = topMm / 25.4f,
                bottom = bottomMm / 25.4f,
                left = leftMm / 25.4f,
                right = rightMm / 25.4f
            )
    }
}

data class DocPageSetup(
    val pageSize: DocPageSize = DocPageSize.A4,
    val orientation: DocOrientation = DocOrientation.PORTRAIT,
    val marginPreset: DocMarginPreset = DocMarginPreset.NORMAL,
    val margins: DocMargins = DocMarginPreset.NORMAL.toMargins(),
    val headerText: String = "",
    val footerText: String = ""
) {
    val effectiveWidthPt: Float
        get() = if (orientation == DocOrientation.PORTRAIT) pageSize.widthPt else pageSize.heightPt

    val effectiveHeightPt: Float
        get() = if (orientation == DocOrientation.PORTRAIT) pageSize.heightPt else pageSize.widthPt

    val effectiveWidthTwips: Int
        get() = if (orientation == DocOrientation.PORTRAIT) pageSize.widthTwips else pageSize.heightTwips

    val effectiveHeightTwips: Int
        get() = if (orientation == DocOrientation.PORTRAIT) pageSize.heightTwips else pageSize.widthTwips
}

enum class DocFontFamily(
    val displayName: String,
    val ooxmlName: String,
    val androidTypefaceFamily: String
) {
    SANS_SERIF("Sans Serif", "Noto Sans", "sans-serif"),
    SERIF("Serif", "Georgia", "serif"),
    MONOSPACE("Monospace", "Courier New", "monospace"),
    CALIBRI_COMPAT("Calibri-compat", "Calibri", "sans-serif"),
    TIMES_COMPAT("Times-compat", "Times New Roman", "serif"),
    ROBOTO("Roboto", "Roboto", "sans-serif");

    fun toAndroidTypeface(isBold: Boolean, isItalic: Boolean): Typeface {
        val base = when (this) {
            SANS_SERIF, CALIBRI_COMPAT, ROBOTO -> Typeface.SANS_SERIF
            SERIF, TIMES_COMPAT -> Typeface.SERIF
            MONOSPACE -> Typeface.MONOSPACE
        }
        val style = when {
            isBold && isItalic -> Typeface.BOLD_ITALIC
            isBold -> Typeface.BOLD
            isItalic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        return Typeface.create(base, style)
    }

    companion object {
        fun fromOoxmlFontName(name: String?): DocFontFamily {
            val lower = name?.trim()?.lowercase().orEmpty()
            return when {
                lower.contains("calibri") || lower.contains("carlito") -> CALIBRI_COMPAT
                lower.contains("times") || lower.contains("cambria") -> TIMES_COMPAT
                lower.contains("roboto") -> ROBOTO
                lower.contains("courier") || lower.contains("consolas") || lower.contains("mono") -> MONOSPACE
                lower.contains("georgia") || lower.contains("garamond") || lower.contains("serif") && !lower.contains("sans") -> SERIF
                else -> SANS_SERIF
            }
        }
    }
}

enum class DocAlignment(val displayName: String, val ooxmlVal: String) {
    LEFT("Left", "left"),
    CENTER("Center", "center"),
    RIGHT("Right", "right"),
    JUSTIFY("Justify", "both");

    companion object {
        fun fromOoxml(value: String?): DocAlignment = when (value?.lowercase()) {
            "center" -> CENTER
            "right", "end" -> RIGHT
            "both", "distribute", "justify" -> JUSTIFY
            else -> LEFT
        }
    }
}

enum class DocListStyle(val displayName: String) {
    NONE("None"),
    BULLET("Bullets"),
    NUMBERED("Numbered")
}

/**
 * Inline formatted text run inside a paragraph.
 */
data class DocTextRun(
    val text: String,
    val fontFamily: DocFontFamily = DocFontFamily.SANS_SERIF,
    val fontSizePt: Float = 11f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val textColorHex: String = "#141824",
    val highlightColorHex: String? = null
) {
    fun clampedSizePt(): Float = fontSizePt.coerceIn(8f, 48f)

    companion object {
        val TEXT_COLOR_PALETTE = listOf(
            "#141824" to "Ink Black",
            "#2B3A67" to "Slate Indigo",
            "#1F7A6E" to "Studio Teal",
            "#B91C1C" to "Crimson Red",
            "#B45309" to "Warm Amber",
            "#1D4ED8" to "Royal Blue",
            "#6D28D9" to "Deep Violet",
            "#475569" to "Muted Slate"
        )

        val HIGHLIGHT_COLOR_PALETTE = listOf(
            null to "No Highlight",
            "#FEF08A" to "Yellow",
            "#BBF7D0" to "Green",
            "#BAE6FD" to "Cyan",
            "#FBCFE8" to "Pink",
            "#E2E8F0" to "Light Gray"
        )

        fun toOoxmlHighlightName(hex: String?): String? = when (hex?.uppercase()) {
            "#FEF08A", "#FFFF00", "#FFF59D" -> "yellow"
            "#BBF7D0", "#00FF00", "#A7F3D0" -> "green"
            "#BAE6FD", "#00FFFF", "#A5F3FC" -> "cyan"
            "#FBCFE8", "#FF00FF", "#F5D0FE" -> "magenta"
            "#E2E8F0", "#D3D3D3", "#CBD5E1" -> "lightGray"
            null -> null
            else -> "yellow"
        }

        fun fromOoxmlHighlightName(name: String?): String? = when (name?.lowercase()) {
            "yellow", "darkyellow" -> "#FEF08A"
            "green", "darkgreen" -> "#BBF7D0"
            "cyan", "darkcyan", "blue" -> "#BAE6FD"
            "magenta", "darkmagenta", "red" -> "#FBCFE8"
            "lightgray", "darkgray" -> "#E2E8F0"
            "none", "", null -> null
            else -> "#FEF08A"
        }
    }
}

/**
 * Top-level block elements in a structured OOXML document.
 */
sealed class DocBlock {
    abstract val id: String

    data class ParagraphBlock(
        override val id: String = UUID.randomUUID().toString(),
        val runs: List<DocTextRun> = listOf(DocTextRun("")),
        val alignment: DocAlignment = DocAlignment.LEFT,
        val listStyle: DocListStyle = DocListStyle.NONE,
        val spaceBeforePt: Float = 0f,
        val spaceAfterPt: Float = 6f,
        val headingLevel: Int = 0, // 0 = Normal, 1 = Heading1, 2 = Heading2
        val isRightToLeft: Boolean = false
    ) : DocBlock() {
        val plainText: String
            get() = runs.joinToString(separator = "") { it.text }

        val primaryRun: DocTextRun
            get() = runs.firstOrNull() ?: DocTextRun("")
    }

    data class TableBlock(
        override val id: String = UUID.randomUUID().toString(),
        val rows: List<List<String>> = listOf(
            listOf("Header 1", "Header 2", "Header 3"),
            listOf("", "", "")
        ),
        val hasHeaderRow: Boolean = true
    ) : DocBlock() {
        val columnCount: Int
            get() = rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
    }

    data class ImageBlock(
        override val id: String = UUID.randomUUID().toString(),
        val mediaFileName: String,
        val contentType: String = "image/jpeg",
        val imageBytes: ByteArray,
        val widthPt: Float = 360f,
        val heightPt: Float = 240f,
        val caption: String = ""
    ) : DocBlock() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ImageBlock) return false
            return id == other.id &&
                mediaFileName == other.mediaFileName &&
                contentType == other.contentType &&
                widthPt == other.widthPt &&
                heightPt == other.heightPt &&
                caption == other.caption &&
                imageBytes.contentEquals(other.imageBytes)
        }

        override fun hashCode(): Int {
            var result = id.hashCode()
            result = 31 * result + mediaFileName.hashCode()
            result = 31 * result + contentType.hashCode()
            result = 31 * result + imageBytes.contentHashCode()
            result = 31 * result + widthPt.hashCode()
            result = 31 * result + heightPt.hashCode()
            result = 31 * result + caption.hashCode()
            return result
        }
    }
}

/**
 * Honest warning when opening a complex `.docx` package containing elements
 * outside the block editor's direct editing model.
 */
data class DocUnsupportedWarning(
    val code: String,
    val label: String,
    val detail: String
)

/**
 * Complete in-memory OOXML document with round-trip preserved ZIP parts.
 */
data class DocModel(
    val title: String = "Untitled Document",
    val pageSetup: DocPageSetup = DocPageSetup(),
    val blocks: List<DocBlock> = listOf(DocBlock.ParagraphBlock()),
    val preservedZipParts: Map<String, ByteArray> = emptyMap(),
    val warnings: List<DocUnsupportedWarning> = emptyList()
) {
    fun countWords(): Int {
        val builder = StringBuilder()
        blocks.forEach { block ->
            when (block) {
                is DocBlock.ParagraphBlock -> builder.append(block.plainText).append(' ')
                is DocBlock.TableBlock -> block.rows.forEach { r ->
                    r.forEach { cell -> builder.append(cell).append(' ') }
                }
                is DocBlock.ImageBlock -> if (block.caption.isNotBlank()) {
                    builder.append(block.caption).append(' ')
                }
            }
        }
        return builder.toString().trim().split(Regex("\\s+")).count { it.isNotBlank() }
    }

    fun countCharacters(): Int {
        var total = 0
        blocks.forEach { block ->
            when (block) {
                is DocBlock.ParagraphBlock -> total += block.plainText.length
                is DocBlock.TableBlock -> block.rows.forEach { r -> r.forEach { total += it.length } }
                is DocBlock.ImageBlock -> total += block.caption.length
            }
        }
        return total
    }

    fun estimatePageCount(): Int {
        val weightedLines = blocks.sumOf { block ->
            when (block) {
                is DocBlock.ParagraphBlock -> ((block.plainText.length / 72) + 2)
                is DocBlock.TableBlock -> (block.rows.size * 2 + 2)
                is DocBlock.ImageBlock -> 14
            }
        }
        return ((weightedLines / 38) + 1).coerceAtLeast(1)
    }
}

enum class DocStarterTemplate(
    val routeKey: String,
    val displayName: String,
    val subtitle: String
) {
    BLANK(
        routeKey = "blank",
        displayName = "Blank Document",
        subtitle = "Clean A4 page ready for typing, tables & images"
    ),
    RESUME_OUTLINE(
        routeKey = "resume",
        displayName = "Resume Outline",
        subtitle = "Structured professional CV with header, skills & experience"
    ),
    FORMAL_APPLICATION_LETTER(
        routeKey = "letter",
        displayName = "Formal Application Letter",
        subtitle = "Ready-to-edit official request / leave / job application format"
    );

    fun createDocModel(): DocModel = when (this) {
        BLANK -> DocModel(
            title = "Untitled Document",
            pageSetup = DocPageSetup(),
            blocks = listOf(
                DocBlock.ParagraphBlock(
                    runs = listOf(DocTextRun("", DocFontFamily.SANS_SERIF, 11f))
                )
            )
        )

        RESUME_OUTLINE -> DocModel(
            title = "Resume_Outline",
            pageSetup = DocPageSetup(
                pageSize = DocPageSize.A4,
                orientation = DocOrientation.PORTRAIT,
                marginPreset = DocMarginPreset.MODERATE,
                margins = DocMarginPreset.MODERATE.toMargins(),
                footerText = "Curriculum Vitae"
            ),
            blocks = listOf(
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "YOUR FULL NAME",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 20f,
                            isBold = true,
                            textColorHex = "#2B3A67"
                        )
                    ),
                    alignment = DocAlignment.LEFT,
                    headingLevel = 1,
                    spaceAfterPt = 2f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "City, State · +91-98XXX-XXXXX · your.email@example.com · linkedin.com/in/yourprofile",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 10f,
                            textColorHex = "#475569"
                        )
                    ),
                    spaceAfterPt = 10f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "PROFESSIONAL SUMMARY",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 12f,
                            isBold = true,
                            textColorHex = "#2B3A67"
                        )
                    ),
                    headingLevel = 2,
                    spaceBeforePt = 6f,
                    spaceAfterPt = 4f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Results-oriented professional with strong analytical and delivery skills. Replace this paragraph with a concise 2–3 line overview of your core strengths and measurable achievements.",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 10.5f
                        )
                    ),
                    alignment = DocAlignment.JUSTIFY
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "EXPERIENCE",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 12f,
                            isBold = true,
                            textColorHex = "#2B3A67"
                        )
                    ),
                    headingLevel = 2,
                    spaceBeforePt = 8f,
                    spaceAfterPt = 4f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Role Title — Organization Name (Month YYYY – Present)",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 11f,
                            isBold = true
                        )
                    ),
                    spaceAfterPt = 3f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Delivered key milestone ahead of schedule and improved process turnaround by 25%.",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 10.5f
                        )
                    ),
                    listStyle = DocListStyle.BULLET,
                    spaceAfterPt = 3f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Collaborated across engineering, operations, and client stakeholders to resolve complex bottlenecks.",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 10.5f
                        )
                    ),
                    listStyle = DocListStyle.BULLET,
                    spaceAfterPt = 8f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "EDUCATION & QUALIFICATIONS",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 12f,
                            isBold = true,
                            textColorHex = "#2B3A67"
                        )
                    ),
                    headingLevel = 2,
                    spaceBeforePt = 6f,
                    spaceAfterPt = 4f
                ),
                DocBlock.TableBlock(
                    rows = listOf(
                        listOf("Degree / Examination", "Institution / Board", "Year", "Score"),
                        listOf("B.Tech / B.Sc / B.Com", "University Name", "2024", "8.6 CGPA"),
                        listOf("Class XII (Senior Secondary)", "CBSE / State Board", "2020", "92%")
                    ),
                    hasHeaderRow = true
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "CORE SKILLS",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 12f,
                            isBold = true,
                            textColorHex = "#2B3A67"
                        )
                    ),
                    headingLevel = 2,
                    spaceBeforePt = 8f,
                    spaceAfterPt = 4f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Project Coordination · Data Analysis · Communication · Technical Documentation · MS Office / Spreadsheets",
                            fontFamily = DocFontFamily.CALIBRI_COMPAT,
                            fontSizePt = 10.5f
                        )
                    )
                )
            )
        )

        FORMAL_APPLICATION_LETTER -> DocModel(
            title = "Formal_Application_Letter",
            pageSetup = DocPageSetup(
                pageSize = DocPageSize.A4,
                orientation = DocOrientation.PORTRAIT,
                marginPreset = DocMarginPreset.NORMAL,
                margins = DocMarginPreset.NORMAL.toMargins()
            ),
            blocks = listOf(
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Date: [DD Month YYYY]",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f
                        )
                    ),
                    alignment = DocAlignment.RIGHT,
                    spaceAfterPt = 10f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "To,\nThe [Recipient Designation],\n[Department / Organization Name],\n[City, Pin Code].",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f
                        )
                    ),
                    spaceAfterPt = 10f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Subject: Application for [State Clear Purpose / Position / Request]",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f,
                            isBold = true,
                            isUnderline = true
                        )
                    ),
                    spaceAfterPt = 10f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Respected Sir / Madam,",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f
                        )
                    ),
                    spaceAfterPt = 8f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "I am writing to formally submit my application regarding [briefly explain your request, background, or reference number]. I have enclosed the relevant supporting documents for your kind verification and consideration.",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f
                        )
                    ),
                    alignment = DocAlignment.JUSTIFY,
                    spaceAfterPt = 8f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "I kindly request you to consider my application favorably and oblige. Please let me know if any additional details or documents are required from my side.",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f
                        )
                    ),
                    alignment = DocAlignment.JUSTIFY,
                    spaceAfterPt = 12f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Thanking you,",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f
                        )
                    ),
                    spaceAfterPt = 16f
                ),
                DocBlock.ParagraphBlock(
                    runs = listOf(
                        DocTextRun(
                            text = "Yours sincerely,\n[Your Full Name]\n[Roll / Employee / Reference ID]\n[Phone Number]",
                            fontFamily = DocFontFamily.TIMES_COMPAT,
                            fontSizePt = 11.5f,
                            isBold = true
                        )
                    )
                )
            )
        )
    }

    companion object {
        fun fromRouteKey(key: String?): DocStarterTemplate =
            entries.firstOrNull { it.routeKey.equals(key, ignoreCase = true) } ?: BLANK
    }
}
