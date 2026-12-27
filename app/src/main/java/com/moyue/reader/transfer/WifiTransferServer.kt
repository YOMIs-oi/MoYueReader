package com.moyue.reader.transfer

import android.content.Context
import com.moyue.reader.data.Store
import com.moyue.reader.format.BookImporter
import com.moyue.reader.format.DuplicateBookException
import kotlinx.coroutines.runBlocking
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 零第三方依赖的局域网 Wi-Fi 传书 HTTP 服务：
 * 浏览器访问手机局域网地址即可拖拽上传电子书，流式落盘后自动导入书架。
 */
class WifiTransferServer(
    private val context: Context,
    private val onBookImported: (title: String) -> Unit,
    private val onStatus: (String) -> Unit
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "moyue-wifi-accept").apply { isDaemon = true }
    }
    private val workerExecutor = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "moyue-wifi-worker").apply { isDaemon = true }
    }

    var port: Int = 8686
        private set

    fun start(): String? {
        if (running.get()) return url()
        var bound: ServerSocket? = null
        for (p in 8686..8696) {
            val s = runCatching { ServerSocket(p) }.getOrNull()
            if (s != null) {
                bound = s
                port = p
                break
            }
        }
        val socket = bound ?: return null
        serverSocket = socket
        running.set(true)
        acceptExecutor.execute {
            while (running.get() && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                workerExecutor.execute { handleClient(client) }
            }
        }
        return url()
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptExecutor.shutdownNow()
        workerExecutor.shutdownNow()
    }

    fun url(): String {
        val ip = localIpv4() ?: "127.0.0.1"
        return "http://$ip:$port"
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 30_000
            val input = BufferedInputStream(sock.getInputStream(), 32 * 1024)
            val output = BufferedOutputStream(sock.getOutputStream(), 16 * 1024)

            val requestLine = readLineAscii(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val target = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLineAscii(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            when {
                method == "GET" && (target == "/" || target.startsWith("/?")) -> {
                    sendResponse(output, 200, "text/html; charset=utf-8", HTML_PAGE.toByteArray(Charsets.UTF_8))
                }
                method == "POST" && target.startsWith("/upload") -> {
                    handleUpload(target, headers, input, output)
                }
                else -> {
                    sendResponse(output, 404, "text/plain; charset=utf-8", "Not Found".toByteArray())
                }
            }
        }
    }

    private fun handleUpload(
        target: String,
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: BufferedOutputStream
    ) {
        val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
        if (contentLength <= 0L || contentLength > 300L * 1024 * 1024) {
            sendResponse(output, 400, "text/plain; charset=utf-8", "文件大小无效或超过 300 MB".toByteArray())
            return
        }
        val query = target.substringAfter('?', "")
        val rawName = query.split('&')
            .firstOrNull { it.startsWith("name=") }
            ?.removePrefix("name=")
            .orEmpty()
        val fileName = runCatching { URLDecoder.decode(rawName, "UTF-8") }
            .getOrDefault(rawName)
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .ifBlank { "book_${System.currentTimeMillis()}.txt" }

        val tmpDir = File(Store.cacheDir, "wifi_upload").apply { mkdirs() }
        val tmpFile = File(tmpDir, "up_${System.currentTimeMillis()}_${fileName.hashCode()}.bin")
        try {
            onStatus("正在接收：$fileName")
            FileOutputStream(tmpFile).use { fos ->
                val buf = ByteArray(32 * 1024)
                var remaining = contentLength
                while (remaining > 0) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = input.read(buf, 0, toRead)
                    if (n <= 0) break
                    fos.write(buf, 0, n)
                    remaining -= n
                }
                fos.flush()
            }
            if (tmpFile.length() != contentLength) {
                sendResponse(output, 400, "text/plain; charset=utf-8", "传输中断，请重试".toByteArray())
                return
            }
            val imported = runBlocking {
                BookImporter.importLocalFile(context, tmpFile, fileName, null) { step ->
                    onStatus(step)
                }
            }
            onBookImported(imported.title)
            sendResponse(output, 200, "text/plain; charset=utf-8", "已导入：《${imported.title}》".toByteArray())
        } catch (dup: DuplicateBookException) {
            sendResponse(output, 200, "text/plain; charset=utf-8", "已在书架：${dup.name}".toByteArray())
        } catch (e: Exception) {
            sendResponse(output, 400, "text/plain; charset=utf-8", (e.message ?: "导入失败").toByteArray())
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
            if (sb.length > 8192) break
        }
        return sb.toString()
    }

    private fun sendResponse(out: BufferedOutputStream, code: Int, contentType: String, body: ByteArray) {
        val status = when (code) {
            200 -> "200 OK"
            400 -> "400 Bad Request"
            else -> "404 Not Found"
        }
        val header = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(header.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    companion object {
        fun localIpv4(): String? {
            return runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                val candidates = mutableListOf<String>()
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.")) {
                                return ip
                            }
                            candidates.add(ip)
                        }
                    }
                }
                candidates.firstOrNull()
            }.getOrNull()
        }

        private const val HTML_PAGE = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>墨阅 · 局域网传书</title>
<style>
  body{font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",sans-serif;background:#F6F1E6;color:#2E2820;margin:0;padding:32px 16px;display:flex;justify-content:center}
  .card{background:#FFFDF8;border:1px solid #E5DBC8;border-radius:20px;max-width:520px;width:100%;padding:28px;box-shadow:0 8px 28px rgba(60,45,25,.06)}
  h1{margin:0 0 6px;font-size:24px;letter-spacing:.08em}
  p.sub{margin:0 0 22px;color:#7A7063;font-size:13px}
  .drop{border:2px dashed #C7B497;border-radius:16px;padding:36px 20px;text-align:center;background:#FAF5EA;cursor:pointer;transition:.2s}
  .drop.over{border-color:#8A6A45;background:#F3E9D4}
  .btn{display:inline-block;margin-top:14px;background:#8A6A45;color:#fff;padding:10px 22px;border-radius:999px;font-size:14px}
  input[type=file]{display:none}
  #log{margin-top:18px;font-size:13px;line-height:1.7}
  .item{padding:6px 10px;border-radius:8px;background:#F5EFE2;margin-bottom:6px}
  .ok{color:#2E6E40}.err{color:#B33A3A}
</style>
</head>
<body>
<div class="card">
  <h1>墨阅 · 局域网传书</h1>
  <p class="sub">支持 TXT / EPUB / PDF / MOBI / AZW3 / CBZ / CBR，拖拽或选择文件即可自动导入手机书架。</p>
  <label class="drop" id="drop">
    <div>把电子书拖到这里</div>
    <div class="btn">选择本地文件</div>
    <input type="file" id="picker" multiple/>
  </label>
  <div id="log"></div>
</div>
<script>
const drop = document.getElementById('drop');
const picker = document.getElementById('picker');
const log = document.getElementById('log');
async function uploadFiles(files){
  for(const f of files){
    const row = document.createElement('div');
    row.className='item';
    row.textContent='正在上传 '+f.name+' ...';
    log.prepend(row);
    try{
      const resp = await fetch('/upload?name='+encodeURIComponent(f.name), {method:'POST', body:f});
      const text = await resp.text();
      row.textContent = f.name + ' → ' + text;
      row.classList.add(resp.ok ? 'ok' : 'err');
    }catch(e){
      row.textContent = f.name + ' → 上传失败：' + e.message;
      row.classList.add('err');
    }
  }
}
picker.addEventListener('change', e => uploadFiles(e.target.files));
drop.addEventListener('dragover', e => {e.preventDefault(); drop.classList.add('over');});
drop.addEventListener('dragleave', () => drop.classList.remove('over'));
drop.addEventListener('drop', e => {e.preventDefault(); drop.classList.remove('over'); uploadFiles(e.dataTransfer.files);});
</script>
</body>
</html>"""
    }
}
