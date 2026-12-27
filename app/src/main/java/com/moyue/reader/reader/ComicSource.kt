package com.moyue.reader.reader

import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import com.moyue.reader.format.BookParseException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.zip.ZipFile

class ComicSource(file: File) : Closeable {
    private val file = file
    private var zip: ZipFile? = null
    private var rar: Archive? = null
    private var rarHeaders: List<FileHeader> = emptyList()
    private val entries = mutableListOf<String>()
    private val directoryFiles = mutableListOf<File>()

    val pageCount: Int get() = if (zip != null || rar != null) entries.size else directoryFiles.size

    init {
        if (file.isDirectory) {
            directoryFiles.addAll(
                file.listFiles()
                    .orEmpty()
                    .filter { it.isFile && isImage(it.name) && !isHiddenMetadata(it.name) }
                    .sortedWith(compareBy { naturalKey(it.name) })
            )
            if (directoryFiles.isEmpty()) throw BookParseException("漫画文件夹里没有图片")
        } else {
            val isRarMagic = isRarFile(file)
            val isZipMagic = isZipFile(file)
            val useRar = when {
                isRarMagic -> true
                isZipMagic -> false
                else -> file.extension.lowercase() in setOf("cbr", "rar")
            }
            if (useRar) {
                val archive = runCatching { Archive(file) }.getOrElse {
                    throw BookParseException("CBR/RAR 漫画无法解析", it)
                }
                rar = archive
                try {
                    rarHeaders = archive.fileHeaders
                        .filter { !it.isDirectory && isImage(it.fileName) && !isHiddenMetadata(it.fileName) }
                        .sortedWith(compareBy { naturalKey(it.fileName) })
                    entries.addAll(rarHeaders.map { it.fileName })
                } catch (e: Exception) {
                    close()
                    throw BookParseException("CBR/RAR 漫画无法解析", e)
                }
            } else {
                val z = runCatching { ZipFile(file) }.getOrElse {
                    throw BookParseException("CBZ/ZIP 漫画无法解析", it)
                }
                zip = z
                try {
                    entries.addAll(
                        z.entries().asSequence()
                            .filter { !it.isDirectory && isImage(it.name) && !isHiddenMetadata(it.name) }
                            .map { it.name }
                            .sortedWith(compareBy { naturalKey(it) })
                            .toList()
                    )
                } catch (e: Exception) {
                    close()
                    throw BookParseException("CBZ/ZIP 漫画无法解析", e)
                }
            }
            if (entries.isEmpty()) {
                close()
                throw BookParseException("漫画压缩包里没有图片")
            }
        }
    }

    private fun isHiddenMetadata(path: String): Boolean {
        val norm = path.replace('\\', '/')
        if (norm.contains("__MACOSX/")) return true
        val name = norm.substringAfterLast('/')
        return name.startsWith("._") || name.startsWith(".")
    }

    private fun isRarFile(file: File): Boolean = runCatching {
        FileInputStream(file).use { input ->
            val buf = ByteArray(4)
            input.read(buf) == 4 &&
                buf[0] == 'R'.code.toByte() && buf[1] == 'a'.code.toByte() &&
                buf[2] == 'r'.code.toByte() && buf[3] == '!'.code.toByte()
        }
    }.getOrDefault(false)

    private fun isZipFile(file: File): Boolean = runCatching {
        FileInputStream(file).use { input ->
            val buf = ByteArray(2)
            input.read(buf) == 2 && buf[0] == 'P'.code.toByte() && buf[1] == 'K'.code.toByte()
        }
    }.getOrDefault(false)

    fun open(index: Int): InputStream? {
        if (file.isDirectory) {
            return directoryFiles.getOrNull(index)?.let { FileInputStream(it) }
        }
        val name = entries.getOrNull(index) ?: return null
        zip?.let { z ->
            val entry = z.getEntry(name) ?: return null
            return z.getInputStream(entry)
        }
        rar?.let { archive ->
            val header = rarHeaders.getOrNull(index) ?: return null
            return runCatching {
                ByteArrayOutputStream().use { out ->
                    archive.extractFile(header, out)
                    ByteArrayInputStream(out.toByteArray())
                }
            }.getOrNull()
        }
        return null
    }

    fun pageName(index: Int): String {
        return if (file.isDirectory) directoryFiles.getOrNull(index)?.name.orEmpty()
        else entries.getOrNull(index).orEmpty().substringAfterLast('/')
    }

    override fun close() {
        runCatching { zip?.close() }
        zip = null
        runCatching { rar?.close() }
        rar = null
        rarHeaders = emptyList()
        entries.clear()
        directoryFiles.clear()
    }

    private fun isImage(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase()
        return ext in IMAGE_EXTENSIONS
    }

    private fun naturalKey(name: String): String {
        return name.lowercase().replace(Regex("\\d+")) { it.value.padStart(10, '0') }
    }

    companion object {
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp")
    }
}
