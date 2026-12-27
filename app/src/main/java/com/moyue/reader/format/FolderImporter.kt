package com.moyue.reader.format

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.moyue.reader.data.BookFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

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
    private const val PARALLELISM = 3

    suspend fun importFolder(
        context: Context,
        treeUri: Uri,
        targetFolderId: String?,
        onProgress: (String) -> Unit
    ): FolderImportResult = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, treeUri)
            ?: throw BookParseException("无法读取所选文件夹")
        if (!root.canRead()) {
            throw BookParseException("文件夹读取权限已失效，请重新授权")
        }
        val folderName = root.name ?: "所选文件夹"
        val files = mutableListOf<Uri>()
        var scanned = 0
        var truncated = false

        fun walk(dir: DocumentFile, depth: Int) {
            if (depth > MAX_DEPTH || files.size >= MAX_FILES) return
            val children = try {
                dir.listFiles()
            } catch (e: SecurityException) {
                if (depth == 0) throw BookParseException("文件夹读取权限已失效，请重新授权", e)
                emptyArray()
            } catch (_: Exception) {
                emptyArray()
            }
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

        val imported = AtomicInteger(0)
        val skipped = AtomicInteger(0)
        val completed = AtomicInteger(0)
        val failures = Collections.synchronizedList(mutableListOf<String>())
        val semaphore = Semaphore(PARALLELISM)
        val total = files.size

        coroutineScope {
            files.map { uri ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        try {
                            BookImporter.import(context, uri, targetFolderId) { step ->
                                val done = completed.get() + 1
                                onProgress("正在并行导入 $done/$total · $step")
                            }
                            imported.incrementAndGet()
                        } catch (e: DuplicateBookException) {
                            skipped.incrementAndGet()
                        } catch (e: Exception) {
                            failures.add(e.message ?: "导入失败")
                        } finally {
                            val done = completed.incrementAndGet()
                            onProgress("已完成 $done/$total 本…")
                        }
                    }
                }
            }.awaitAll()
        }

        if (truncated) failures.add("文件超过 $MAX_FILES 本，已只处理前 $MAX_FILES 本")
        FolderImportResult(folderName, files.size, imported.get(), skipped.get(), failures.toList())
    }

    private fun isSupported(name: String): Boolean {
        return BookFormat.fromFileName(name) != null
    }
}
