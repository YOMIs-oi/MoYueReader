package com.moyue.reader.format

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.moyue.reader.data.BookFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class FolderImportResult(
    val folderName: String,
    val found: Int,
    val imported: Int,
    val skipped: Int,
    val failures: List<String>
)

object FolderImporter {
    private const val MAX_FILES = 3000
    private const val MAX_DEPTH = 6

    suspend fun importFolder(
        context: Context,
        treeUri: Uri,
        targetFolderId: String?,
        onProgress: (String) -> Unit
    ): FolderImportResult = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw BookParseException("无法读取所选文件夹")
        val folderName = root.name ?: "所选文件夹"
        val files = mutableListOf<Uri>()
        var scanned = 0
        var truncated = false

        fun walk(dir: DocumentFile, depth: Int) {
            if (depth > MAX_DEPTH || files.size >= MAX_FILES) return
            val children = runCatching { dir.listFiles() }.getOrDefault(emptyArray())
            for (child in children) {
                if (files.size >= MAX_FILES) {
                    truncated = true
                    return
                }
                val name = child.name.orEmpty()
                if (name.startsWith(".")) continue
                if (child.isDirectory) {
                    walk(child, depth + 1)
                } else if (child.isFile && isSupported(name)) {
                    files.add(child.uri)
                    scanned++
                    if (scanned % 20 == 0) onProgress("正在扫描文件夹… 已找到 $scanned 本")
                }
            }
        }
        onProgress("正在扫描文件夹…")
        walk(root, 0)

        var imported = 0
        var skipped = 0
        val failures = mutableListOf<String>()
        for ((index, uri) in files.withIndex()) {
            onProgress("正在导入 ${index + 1}/${files.size}…")
            try {
                BookImporter.import(context, uri, targetFolderId) { step ->
                    onProgress("${index + 1}/${files.size} · $step")
                }
                imported++
            } catch (e: DuplicateBookException) {
                skipped++
            } catch (e: Exception) {
                failures.add(e.message ?: "导入失败")
            }
        }
        if (truncated) failures.add("文件超过 $MAX_FILES 本，已只处理前 $MAX_FILES 本")
        FolderImportResult(folderName, files.size, imported, skipped, failures)
    }

    private fun isSupported(name: String): Boolean {
        return BookFormat.fromFileName(name) != null
    }
}
