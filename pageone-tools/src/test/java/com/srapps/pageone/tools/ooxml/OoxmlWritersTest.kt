package com.srapps.pageone.tools.ooxml

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class OoxmlWritersTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun ooxmlDocxWriter_producesValidZipAndWellFormedXmlWithIndianAndRtlScripts() = runTest {
        val outputFile = File(tempFolder.root, "sample_ocr_output.docx")
        val spec = DocxDocumentSpec(
            title = "UPSC & SSC Application <Verified>",
            subtitle = "Offline OCR Export",
            paragraphs = listOf(
                DocxParagraphBlock("नमस्ते भारत — हिंदी दस्तावेज़", style = DocxParagraphStyle.HEADING_1, isBold = true),
                DocxParagraphBlock("தமிழ் ஆவணம் & Escaped <Tag>", style = DocxParagraphStyle.NORMAL),
                DocxParagraphBlock("اردو دستاویز", style = DocxParagraphStyle.NORMAL, isRightToLeft = true)
            )
        )

        OoxmlDocxWriter.writeDocument(spec, outputFile)

        assertTrue(outputFile.exists() && outputFile.length() > 0L)

        ZipFile(outputFile).use { zip ->
            val requiredParts = listOf(
                "[Content_Types].xml",
                "_rels/.rels",
                "word/_rels/document.xml.rels",
                "word/styles.xml",
                "word/document.xml"
            )
            val parserFactory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
            for (part in requiredParts) {
                val entry = zip.getEntry(part)
                assertNotNull("Missing OOXML part: $part", entry)
                zip.getInputStream(entry).use { stream ->
                    val parsed = parserFactory.newDocumentBuilder().parse(stream)
                    assertNotNull("Part $part failed XML parsing", parsed.documentElement)
                }
            }

            val docXml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader(Charsets.UTF_8).readText()
            assertTrue("Expected escaped ampersand", docXml.contains("UPSC &amp; SSC"))
            assertTrue("Expected Devanagari UTF-8 text", docXml.contains("नमस्ते भारत"))
            assertTrue("Expected Tamil UTF-8 text", docXml.contains("தமிழ்"))
            assertTrue("Expected RTL bidi tag for Urdu", docXml.contains("<w:bidi/>"))
        }
    }

    @Test
    fun xlsxWorkbookWriter_producesValidXlsxArchiveAndUtf8BomCsv() = runTest {
        val xlsxFile = File(tempFolder.root, "invoice_table.xlsx")
        val csvFile = File(tempFolder.root, "invoice_table.csv")

        val rows = listOf(
            listOf("Item", "Qty", "Amount (INR)"),
            listOf("Exam Fee, Tier-1", "1", "100.00"),
            listOf("किताबें & नोट्स", "2", "450.50")
        )

        XlsxWorkbookWriter.writeXlsx(
            sheetName = "Fee:Report/2026?",
            rows = rows,
            outputFile = xlsxFile,
            treatFirstRowAsHeader = true
        )
        XlsxWorkbookWriter.writeCsv(rows = rows, outputFile = csvFile)

        ZipFile(xlsxFile).use { zip ->
            val requiredParts = listOf(
                "[Content_Types].xml",
                "_rels/.rels",
                "xl/workbook.xml",
                "xl/_rels/workbook.xml.rels",
                "xl/styles.xml",
                "xl/sharedStrings.xml",
                "xl/worksheets/sheet1.xml"
            )
            val parserFactory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
            }
            for (part in requiredParts) {
                val entry = zip.getEntry(part)
                assertNotNull("Missing XLSX part: $part", entry)
                zip.getInputStream(entry).use { stream ->
                    assertNotNull(parserFactory.newDocumentBuilder().parse(stream).documentElement)
                }
            }

            val sharedXml = zip.getInputStream(zip.getEntry("xl/sharedStrings.xml")).bufferedReader(Charsets.UTF_8).readText()
            assertTrue(sharedXml.contains("Exam Fee, Tier-1"))
            assertTrue(sharedXml.contains("किताबें &amp; नोट्स"))
        }

        val csvBytes = csvFile.readBytes()
        assertEquals(0xEF.toByte(), csvBytes[0])
        assertEquals(0xBB.toByte(), csvBytes[1])
        assertEquals(0xBF.toByte(), csvBytes[2])
        val csvText = csvFile.readText(Charsets.UTF_8)
        assertTrue("Comma-containing cell must be RFC-4180 quoted", csvText.contains("\"Exam Fee, Tier-1\""))
    }
}
