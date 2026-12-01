package com.example.pdf.data

import android.content.Context
import com.example.pdf.extraction.PdfBoxExtractor
import com.example.pdf.model.PageTextSource
import com.example.pdf.model.PdfOutlineEntry
import com.example.pdf.model.PdfPageClassification
import com.example.pdf.model.ReflowBlock
import com.example.pdf.model.ReflowBlockType
import com.example.pdf.model.ReflowBoundingBox
import com.example.pdf.model.ReflowDocument
import com.example.pdf.model.ReflowListItem
import com.example.pdf.model.ReflowMetadata
import com.example.pdf.model.ReflowPage
import com.example.pdf.model.ReflowTableData
import com.example.pdf.model.ReflowTextStyle
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

object ReflowDiskCache {
  private const val CACHE_DIR_NAME = "reflow_text"
  private const val META_FILE = "meta.json"
  private const val MAX_CACHE_BYTES = 12L * 1024 * 1024
  private const val MAX_CACHED_DOCS = 5

  fun cacheDirForDoc(context: Context, documentId: String): File {
    return File(File(context.cacheDir, CACHE_DIR_NAME), documentId)
  }

  fun rootDir(context: Context): File = File(context.cacheDir, CACHE_DIR_NAME)

  fun invalidateDocument(context: Context, documentId: String) {
    runCatching { cacheDirForDoc(context, documentId).deleteRecursively() }
    runCatching { File(context.cacheDir, "reflow_images/$documentId").deleteRecursively() }
  }

  fun clearAll(context: Context, keepDocumentId: String? = null) {
    runCatching {
      val root = rootDir(context)
      if (root.exists()) {
        root.listFiles()?.forEach { child ->
          if (keepDocumentId == null || child.name != keepDocumentId) {
            child.deleteRecursively()
          }
        }
      }
    }
  }

  fun savePages(
    context: Context,
    document: ReflowDocument,
    cacheFingerprint: String,
  ) {
    if (document.pages.isEmpty()) return
    runCatching {
      val docDir = cacheDirForDoc(context, document.documentId)
      if (docDir.exists()) {
        val existingFp = readFingerprint(docDir)
        if (existingFp != null && existingFp != cacheFingerprint) {
          docDir.deleteRecursively()
        }
      }
      docDir.mkdirs()

      val metaObj = JSONObject().apply {
        put("documentId", document.documentId)
        put("title", document.title)
        put("fileName", document.fileName)
        put("totalPages", document.metadata.totalPages)
        put("cacheFingerprint", cacheFingerprint)
        put("savedAtMs", System.currentTimeMillis())
        put(
          "outlineEntries",
          JSONArray().apply {
            document.outlineEntries.forEach { entry ->
              put(
                JSONObject().apply {
                  put("title", entry.title)
                  put("pageNumber", entry.pageNumber)
                  put("level", entry.level)
                  if (entry.blockId != null) put("blockId", entry.blockId)
                },
              )
            }
          },
        )
      }
      File(docDir, META_FILE).writeText(metaObj.toString())

      for (page in document.pages) {
        val pageJson = encodePage(page)
        File(docDir, "page_${page.pageNumber}.json").writeText(pageJson.toString())
      }
      docDir.setLastModified(System.currentTimeMillis())
    }
  }

  fun loadDocumentForRange(
    context: Context,
    documentId: String,
    expectedFingerprint: String,
    requiredPageRange: IntRange,
  ): ReflowDocument? {
    val docDir = cacheDirForDoc(context, documentId)
    val metaFile = File(docDir, META_FILE)
    if (!metaFile.exists()) return null

    return runCatching {
      val meta = JSONObject(metaFile.readText())
      val storedFp = meta.optString("cacheFingerprint", "")
      if (storedFp != expectedFingerprint) {
        invalidateDocument(context, documentId)
        return null
      }

      val title = meta.optString("title", "Document")
      val fileName = meta.optString("fileName", "$title.pdf")
      val totalPages = meta.optInt("totalPages", 1).coerceAtLeast(1)
      val outline = decodeOutline(meta.optJSONArray("outlineEntries"))

      val loadedPages = mutableListOf<ReflowPage>()
      for (pageNum in requiredPageRange.first.coerceAtLeast(1)..requiredPageRange.last.coerceAtMost(totalPages)) {
        val pageFile = File(docDir, "page_${pageNum}.json")
        if (!pageFile.exists()) return null
        loadedPages.add(decodePage(JSONObject(pageFile.readText())))
      }
      if (loadedPages.isEmpty()) return null

      // Also load any additional cached pages on disk so TOC & search benefit without blocking
      docDir.listFiles { f -> f.isFile && f.name.startsWith("page_") && f.name.endsWith(".json") }
        ?.forEach { file ->
          val num = file.name.removePrefix("page_").removeSuffix(".json").toIntOrNull()
          if (num != null && loadedPages.none { it.pageNumber == num }) {
            runCatching { decodePage(JSONObject(file.readText())) }.getOrNull()?.let {
              loadedPages.add(it)
            }
          }
        }

      val sortedPages = loadedPages.sortedBy { it.pageNumber }
      docDir.setLastModified(System.currentTimeMillis())

      ReflowDocument(
        documentId = documentId,
        title = title,
        fileName = fileName,
        pages = sortedPages,
        outlineEntries = outline,
        metadata = ReflowMetadata(
          totalPages = totalPages,
          totalCharacters = sortedPages.sumOf { p -> p.blocks.sumOf { it.text.length } },
          totalBlocks = sortedPages.sumOf { it.blocks.size },
          scannedPages = sortedPages.filter { it.textSource == PageTextSource.SCANNED_IMAGE_ONLY }.map { it.pageNumber },
          noisyScanPages = sortedPages.filter { it.isScannedWithNoisyText }.map { it.pageNumber },
          detectedEncodings = emptyList(),
          multiColumnPages = sortedPages.filter { p -> p.blocks.any { it.columnIndex > 0 } }.map { it.pageNumber },
          tableCount = sortedPages.sumOf { p -> p.blocks.count { it.blockType == ReflowBlockType.Table } },
          layoutWarnings = sortedPages.flatMap { it.warnings },
          unsupportedElements = emptyList(),
          extractionDurationMs = 0L,
          documentComposition = PdfBoxExtractor.classifyDocumentComposition(sortedPages),
        ),
      )
    }.getOrNull()
  }

  fun prune(context: Context, keepDocumentId: String? = null) {
    runCatching {
      val root = rootDir(context)
      if (!root.exists()) return
      val dirs = root.listFiles()?.filter { it.isDirectory }
        ?.sortedByDescending { it.lastModified() }
        .orEmpty()
      var totalBytes = 0L
      var keptCount = 0
      for (dir in dirs) {
        val dirSize = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        if (dir.name == keepDocumentId) {
          totalBytes += dirSize
          keptCount++
          continue
        }
        if (keptCount >= MAX_CACHED_DOCS || totalBytes + dirSize > MAX_CACHE_BYTES) {
          dir.deleteRecursively()
        } else {
          totalBytes += dirSize
          keptCount++
        }
      }
    }
  }

  private fun readFingerprint(docDir: File): String? {
    val metaFile = File(docDir, META_FILE)
    if (!metaFile.exists()) return null
    return runCatching { JSONObject(metaFile.readText()).optString("cacheFingerprint", "") }.getOrNull()
  }

  private fun encodePage(page: ReflowPage): JSONObject = JSONObject().apply {
    put("pageNumber", page.pageNumber)
    put("widthPt", page.widthPt.toDouble())
    put("heightPt", page.heightPt.toDouble())
    put("textSource", page.textSource.name)
    put("rawText", page.rawText)
    put("hasImages", page.hasImages)
    put("imageCoverageRatio", page.imageCoverageRatio.toDouble())
    put("isScannedWithNoisyText", page.isScannedWithNoisyText)
    put("pageClassification", page.pageClassification.name)
    put("warnings", JSONArray(page.warnings))
    put(
      "blocks",
      JSONArray().apply {
        page.blocks.forEach { block ->
          put(encodeBlock(block))
        }
      },
    )
  }

  private fun encodeBlock(block: ReflowBlock): JSONObject = JSONObject().apply {
    put("id", block.id)
    put("blockType", block.blockType.name)
    put("text", block.text)
    put("left", block.boundingBox.left.toDouble())
    put("top", block.boundingBox.top.toDouble())
    put("right", block.boundingBox.right.toDouble())
    put("bottom", block.boundingBox.bottom.toDouble())
    put("readingOrder", block.readingOrder)
    put("fontSizePt", block.style.fontSizePt.toDouble())
    put("isBold", block.style.isBold)
    put("isItalic", block.style.isItalic)
    put("fontName", block.style.fontName)
    put("sourcePage", block.sourcePage)
    put("textSource", block.textSource.name)
    put("headingLevel", block.headingLevel)
    if (block.linkUrl != null) put("linkUrl", block.linkUrl)
    if (block.imagePath != null) put("imagePath", block.imagePath)
    put("imageWidthPx", block.imageWidthPx)
    put("imageHeightPx", block.imageHeightPx)
    put("columnIndex", block.columnIndex)
    put("startCharOffset", block.startCharOffset)
    put("endCharOffset", block.endCharOffset)
    if (block.listItems.isNotEmpty()) {
      put(
        "listItems",
        JSONArray().apply {
          block.listItems.forEach { item ->
            put(
              JSONObject().apply {
                put("marker", item.marker)
                put("text", item.text)
                put("level", item.level)
                put("isOrdered", item.isOrdered)
              },
            )
          }
        },
      )
    }
    if (block.tableData != null) {
      put(
        "tableData",
        JSONObject().apply {
          put("headers", JSONArray(block.tableData.headers))
          put(
            "rows",
            JSONArray().apply {
              block.tableData.rows.forEach { row -> put(JSONArray(row)) }
            },
          )
          if (block.tableData.cellImages.isNotEmpty()) {
            put("cellImages", JSONObject(block.tableData.cellImages))
          }
        },
      )
    }
  }

  private fun decodePage(obj: JSONObject): ReflowPage {
    val warningsArr = obj.optJSONArray("warnings")
    val warnings = buildList {
      if (warningsArr != null) {
        for (i in 0 until warningsArr.length()) {
          add(warningsArr.optString(i))
        }
      }
    }
    val blocksArr = obj.optJSONArray("blocks")
    val blocks = buildList {
      if (blocksArr != null) {
        for (i in 0 until blocksArr.length()) {
          blocksArr.optJSONObject(i)?.let { add(decodeBlock(it)) }
        }
      }
    }
    return ReflowPage(
      pageNumber = obj.optInt("pageNumber", 1),
      widthPt = obj.optDouble("widthPt", 595.0).toFloat(),
      heightPt = obj.optDouble("heightPt", 842.0).toFloat(),
      blocks = blocks,
      textSource = runCatching { PageTextSource.valueOf(obj.optString("textSource")) }
        .getOrDefault(PageTextSource.EMBEDDED_PDF),
      rawText = obj.optString("rawText", ""),
      hasImages = obj.optBoolean("hasImages", false),
      imageCoverageRatio = obj.optDouble("imageCoverageRatio", 0.0).toFloat(),
      isScannedWithNoisyText = obj.optBoolean("isScannedWithNoisyText", false),
      warnings = warnings,
      pageClassification = runCatching {
        PdfPageClassification.valueOf(obj.optString("pageClassification"))
      }.getOrDefault(PdfPageClassification.TRUE_TEXT),
    )
  }

  private fun decodeBlock(obj: JSONObject): ReflowBlock {
    val listArr = obj.optJSONArray("listItems")
    val listItems = buildList {
      if (listArr != null) {
        for (i in 0 until listArr.length()) {
          listArr.optJSONObject(i)?.let { item ->
            add(
              ReflowListItem(
                marker = item.optString("marker"),
                text = item.optString("text"),
                level = item.optInt("level", 0),
                isOrdered = item.optBoolean("isOrdered", false),
              ),
            )
          }
        }
      }
    }
    val tableObj = obj.optJSONObject("tableData")
    val tableData = if (tableObj != null) {
      val headersArr = tableObj.optJSONArray("headers")
      val headers = buildList {
        if (headersArr != null) {
          for (i in 0 until headersArr.length()) add(headersArr.optString(i))
        }
      }
      val rowsArr = tableObj.optJSONArray("rows")
      val rows = buildList {
        if (rowsArr != null) {
          for (r in 0 until rowsArr.length()) {
            val rowArr = rowsArr.optJSONArray(r) ?: continue
            add(
              buildList {
                for (c in 0 until rowArr.length()) add(rowArr.optString(c))
              },
            )
          }
        }
      }
      val cellImgsObj = tableObj.optJSONObject("cellImages")
      val cellImages = linkedMapOf<String, String>()
      if (cellImgsObj != null) {
        val keys = cellImgsObj.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          cellImages[k] = cellImgsObj.optString(k)
        }
      }
      ReflowTableData(headers = headers, rows = rows, cellImages = cellImages)
    } else null

    val imgPath = obj.optString("imagePath", "").takeIf { it.isNotBlank() && File(it).exists() }
    val url = obj.optString("linkUrl", "").takeIf { it.isNotBlank() }

    return ReflowBlock(
      id = obj.optString("id"),
      blockType = runCatching { ReflowBlockType.valueOf(obj.optString("blockType")) }
        .getOrDefault(ReflowBlockType.Paragraph),
      text = obj.optString("text"),
      boundingBox = ReflowBoundingBox(
        left = obj.optDouble("left", 0.0).toFloat(),
        top = obj.optDouble("top", 0.0).toFloat(),
        right = obj.optDouble("right", 0.0).toFloat(),
        bottom = obj.optDouble("bottom", 0.0).toFloat(),
      ),
      readingOrder = obj.optInt("readingOrder", 0),
      style = ReflowTextStyle(
        fontSizePt = obj.optDouble("fontSizePt", 11.0).toFloat(),
        isBold = obj.optBoolean("isBold", false),
        isItalic = obj.optBoolean("isItalic", false),
        fontName = obj.optString("fontName", ""),
      ),
      sourcePage = obj.optInt("sourcePage", 1),
      textSource = runCatching { PageTextSource.valueOf(obj.optString("textSource")) }
        .getOrDefault(PageTextSource.EMBEDDED_PDF),
      headingLevel = obj.optInt("headingLevel", 2),
      listItems = listItems,
      tableData = tableData,
      linkUrl = url,
      imagePath = imgPath,
      imageWidthPx = obj.optInt("imageWidthPx", 0),
      imageHeightPx = obj.optInt("imageHeightPx", 0),
      columnIndex = obj.optInt("columnIndex", 0),
      startCharOffset = obj.optInt("startCharOffset", 0),
      endCharOffset = obj.optInt("endCharOffset", 0),
    )
  }

  private fun decodeOutline(arr: JSONArray?): List<PdfOutlineEntry> {
    if (arr == null) return emptyList()
    return buildList {
      for (i in 0 until arr.length()) {
        val item = arr.optJSONObject(i) ?: continue
        add(
          PdfOutlineEntry(
            title = item.optString("title"),
            pageNumber = item.optInt("pageNumber", 1),
            level = item.optInt("level", 0),
            blockId = item.optString("blockId", "").takeIf { it.isNotBlank() },
          ),
        )
      }
    }
  }
}
