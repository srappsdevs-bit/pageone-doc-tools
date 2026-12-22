package com.srapps.pageone.sample

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.srapps.pageone.tools.ooxml.DocxDocumentSpec
import com.srapps.pageone.tools.ooxml.DocxParagraphBlock
import com.srapps.pageone.tools.ooxml.DocxParagraphStyle
import com.srapps.pageone.tools.ooxml.OoxmlDocxWriter
import com.srapps.pageone.tools.ooxml.XlsxWorkbookWriter
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scope = rememberCoroutineScope()
            var status by remember { mutableStateOf("Tap below to generate sample DOCX & XLSX offline.") }
            MaterialTheme {
                Scaffold { padding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .padding(24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Text(
                            text = "PageOne DocTools SDK Sample",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        Text(text = status, style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = {
                            scope.launch {
                                val docx = File(cacheDir, "sample.docx")
                                OoxmlDocxWriter.writeDocument(
                                    DocxDocumentSpec(
                                        title = "PageOne DocTools Sample",
                                        subtitle = "Pure-Kotlin OOXML Writer",
                                        paragraphs = listOf(
                                            DocxParagraphBlock("Hello from PageOne!", DocxParagraphStyle.HEADING_1, isBold = true)
                                        )
                                    ),
                                    docx
                                )
                                val xlsx = File(cacheDir, "sample.xlsx")
                                XlsxWorkbookWriter.writeXlsx(
                                    sheetName = "Summary",
                                    rows = listOf(listOf("Module", "Status"), listOf("OOXML", "Ready")),
                                    outputFile = xlsx
                                )
                                status = "Generated: ${docx.name} (${docx.length()} B) & ${xlsx.name} (${xlsx.length()} B)"
                            }
                        }) {
                            Text("Generate Sample DOCX & XLSX")
                        }
                    }
                }
            }
        }
    }
}
