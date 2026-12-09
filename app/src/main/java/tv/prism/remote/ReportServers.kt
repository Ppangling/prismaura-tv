package tv.prism.remote

import android.content.Context
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Lightweight read-only LAN server for the startup crash diagnostic dialog so scanning the QR
 * in WeChat or any mobile browser opens the full stack trace with one-tap copy & support email.
 */
internal class CrashReportServer(private val report: String) : java.io.Closeable {
    private val address = resolveLanIpv4Address()
        ?: throw IllegalStateException("未找到局域网地址")
    private val socket = ServerSocket().apply {
        try {
            reuseAddress = true
            bind(InetSocketAddress(0))
            soTimeout = 1000
        } catch (e: Exception) { close(); throw e }
    }
    private val acceptor = Executors.newSingleThreadExecutor()
    private val workers = Executors.newFixedThreadPool(4)
    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
    val url = "http://$address:${socket.localPort}/$token"

    init {
        acceptor.execute {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    try {
                        workers.execute { runCatching { serve(client) } }
                    } catch (_: RejectedExecutionException) {
                        runCatching { client.close() }
                    }
                } catch (_: java.net.SocketTimeoutException) {
                } catch (_: Exception) { if (socket.isClosed) break }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 4000
            val input = client.getInputStream().buffered()
            fun line(): String {
                val bytes = java.io.ByteArrayOutputStream()
                while (bytes.size() < 4096) {
                    val b = input.read(); if (b < 0 || b == 10) break
                    if (b != 13) bytes.write(b)
                }
                return bytes.toString("UTF-8")
            }
            val req = line().split(' ')
            val path = req.getOrNull(1)?.substringBefore('?') ?: ""
            while (line().isNotEmpty()) { /* drain headers */ }
            if (req.getOrNull(0) != "GET" || path != "/$token") {
                val msg = "Not Found".toByteArray(Charsets.UTF_8)
                client.getOutputStream().apply {
                    write("HTTP/1.1 404 Not Found\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(msg); flush()
                }
                return
            }
            val safeReport = report.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val html = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>PrismAura 崩溃诊断</title>
<style>
  :root{color-scheme:dark}
  *{box-sizing:border-box}
  body{margin:0;padding:18px 16px 36px;background:#0b0c0f;color:#f3efe6;font:14px/1.6 -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif}
  .wrap{max-width:680px;margin:0 auto}
  .badge{display:inline-block;padding:3px 10px;border-radius:999px;border:1px solid rgba(232,199,141,.38);background:rgba(232,199,141,.12);color:#e8c78d;font-size:12px}
  h1{margin:10px 0 6px;font-size:20px;font-weight:600}
  .hint{margin:0 0 14px;color:#aba59a;font-size:13px}
  .actions{display:flex;flex-wrap:wrap;gap:10px;margin-bottom:14px}
  .btn{border:none;border-radius:12px;padding:11px 16px;font-size:14px;font-weight:600;cursor:pointer;text-decoration:none;display:inline-flex;align-items:center;justify-content:center}
  .btn-primary{background:#e8c78d;color:#17120b;flex:1 1 200px}
  .btn-ghost{background:#181a20;color:#f3efe6;border:1px solid #2c2f38}
  .msg{min-height:20px;margin:0 0 10px;font-size:12px;color:#8ee5a4}
  pre{margin:0;padding:14px;border-radius:12px;background:#13151a;border:1px solid #262932;color:#dcd6ca;font:12px/1.5 ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre-wrap;word-break:break-all;overflow:auto;max-height:62vh}
</style></head>
<body><div class="wrap">
  <span class="badge">PrismAura TV · 崩溃诊断</span>
  <h1>查看并复制异常堆栈</h1>
  <p class="hint">微信内置浏览器会拦截直接跳转邮箱，请点击下方按钮一键复制堆栈后粘贴发送给开发者，或直接前往 GitHub 提交 Issue。</p>
  <div class="actions">
    <button class="btn btn-primary" id="copy-trace" type="button">一键复制完整崩溃日志</button>
    <button class="btn btn-ghost" id="copy-mail" type="button">复制邮箱：tv-music-support@240524.xyz</button>
    <a class="btn btn-ghost" href="https://github.com/shellvon/prismaura-tv/issues" target="_blank" rel="noopener">GitHub Issues ↗</a>
  </div>
  <p class="msg" id="feedback"></p>
  <pre id="trace">$safeReport</pre>
</div>
<script nonce="$token">
  function copyText(text, label){
    var fb = document.getElementById("feedback");
    function fallback(){
      var ta = document.createElement("textarea");
      ta.value = text; ta.setAttribute("readonly", ""); ta.style.position = "fixed"; ta.style.opacity = "0";
      document.body.appendChild(ta); ta.select(); try { ta.setSelectionRange(0, text.length); } catch (e) {}
      var ok = false; try { ok = document.execCommand("copy"); } catch (e) {}
      ta.remove();
      fb.textContent = ok ? label : "自动复制受限，请长按下方日志全选复制";
    }
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(function(){ fb.textContent = label; }, fallback);
    } else fallback();
  }
  document.getElementById("copy-trace").addEventListener("click", function(){
    copyText(document.getElementById("trace").textContent, "✓ 已复制完整崩溃堆栈，可粘贴发邮件或提 Issue");
  });
  document.getElementById("copy-mail").addEventListener("click", function(){
    copyText("tv-music-support@240524.xyz", "✓ 已复制支持邮箱：tv-music-support@240524.xyz");
  });
</script></body></html>"""
            val bytes = html.toByteArray(Charsets.UTF_8)
            val csp = "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$token'; base-uri 'none'"
            client.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: $csp\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes); flush()
            }
        }
    }

    override fun close() {
        runCatching { socket.close() }
        acceptor.shutdownNow()
        workers.shutdownNow()
    }
}

/**
 * Lightweight read-only LAN server for exporting the sanitized diagnostic Markdown report from TV
 * Settings (About / Developer Diagnostics) via QR scan on a phone browser.
 */
internal class DiagnosticsReportServer(
    context: Context? = null,
    private val report: String,
) : java.io.Closeable {
    private val address = resolveLanIpv4Address(context)
        ?: throw IllegalStateException("当前设备未接入局域网，请与手机连接同一 Wi-Fi 后重试")
    private val socket = ServerSocket().apply {
        try {
            reuseAddress = true
            bind(InetSocketAddress(0))
            soTimeout = 1000
        } catch (e: Exception) { close(); throw e }
    }
    private val acceptor = Executors.newSingleThreadExecutor()
    private val workers = Executors.newFixedThreadPool(4)
    private val token = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it.toInt() and 255) }
    val url = "http://$address:${socket.localPort}/$token"

    init {
        acceptor.execute {
            while (!socket.isClosed) {
                try {
                    val client = socket.accept()
                    try {
                        workers.execute { runCatching { serve(client) } }
                    } catch (_: RejectedExecutionException) {
                        runCatching { client.close() }
                    }
                } catch (_: java.net.SocketTimeoutException) {
                } catch (_: Exception) { if (socket.isClosed) break }
            }
        }
    }

    private fun serve(socket: Socket) {
        socket.use { client ->
            client.soTimeout = 4000
            val input = client.getInputStream().buffered()
            fun line(): String {
                val bytes = java.io.ByteArrayOutputStream()
                while (bytes.size() < 4096) {
                    val b = input.read(); if (b < 0 || b == 10) break
                    if (b != 13) bytes.write(b)
                }
                return bytes.toString("UTF-8")
            }
            val req = line().split(' ')
            val path = req.getOrNull(1)?.substringBefore('?') ?: ""
            while (line().isNotEmpty()) { /* drain headers */ }
            if (req.getOrNull(0) != "GET" || (path != "/$token" && path != "/$token/diagnostics.md")) {
                val msg = "Forbidden".toByteArray(Charsets.UTF_8)
                client.getOutputStream().apply {
                    write("HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(msg); flush()
                }
                return
            }
            if (path == "/$token/diagnostics.md") {
                val bytes = report.toByteArray(Charsets.UTF_8)
                client.getOutputStream().apply {
                    write("HTTP/1.1 200 OK\r\nContent-Type: text/markdown; charset=utf-8\r\nContent-Disposition: attachment; filename=\"prismaura-diagnostics.md\"\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    write(bytes); flush()
                }
                return
            }
            val safeReport = report.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val html = """<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>PrismAura 诊断报告</title>
<style>
  :root{color-scheme:dark}
  *{box-sizing:border-box}
  body{margin:0;padding:18px 16px 36px;background:#0b0c0f;color:#f3efe6;font:14px/1.6 -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif}
  .wrap{max-width:720px;margin:0 auto}
  .badge{display:inline-block;padding:3px 10px;border-radius:999px;border:1px solid rgba(232,199,141,.38);background:rgba(232,199,141,.12);color:#e8c78d;font-size:12px}
  h1{margin:10px 0 6px;font-size:20px;font-weight:600}
  .warn{margin:0 0 14px;padding:10px 12px;border-radius:10px;background:rgba(230,181,102,.10);border:1px solid rgba(230,181,102,.32);color:#e6c78c;font-size:12px;line-height:1.5}
  .actions{display:flex;flex-wrap:wrap;gap:10px;margin-bottom:14px}
  .btn{border:none;border-radius:12px;padding:11px 16px;font-size:14px;font-weight:600;cursor:pointer;text-decoration:none;display:inline-flex;align-items:center;justify-content:center}
  .btn-primary{background:#e8c78d;color:#17120b;flex:1 1 180px}
  .btn-ghost{background:#181a20;color:#f3efe6;border:1px solid #2c2f38}
  .msg{min-height:20px;margin:0 0 10px;font-size:12px;color:#8ee5a4}
  pre{margin:0;padding:14px;border-radius:12px;background:#13151a;border:1px solid #262932;color:#dcd6ca;font:12px/1.5 ui-monospace,SFMono-Regular,Menlo,monospace;white-space:pre-wrap;word-break:break-all;overflow:auto;max-height:64vh}
</style></head>
<body><div class="wrap">
  <span class="badge">PrismAura TV · 脱敏诊断报告</span>
  <h1>查看并导出诊断报告</h1>
  <p class="warn">${tv.prism.diagnostics.DIAGNOSTIC_PRIVACY_DISCLAIMER}</p>
  <div class="actions">
    <button class="btn btn-primary" id="copy-report" type="button">一键复制诊断报告</button>
    <a class="btn btn-ghost" href="/$token/diagnostics.md" download="prismaura-diagnostics.md">下载 .md 文件</a>
    <a class="btn btn-ghost" href="https://github.com/shellvon/prismaura-tv/issues" target="_blank" rel="noopener">GitHub Issues ↗</a>
  </div>
  <p class="msg" id="feedback"></p>
  <pre id="report">$safeReport</pre>
</div>
<script nonce="$token">
  function copyText(text, label){
    var fb = document.getElementById("feedback");
    function fallback(){
      var ta = document.createElement("textarea");
      ta.value = text; ta.setAttribute("readonly", ""); ta.style.position = "fixed"; ta.style.opacity = "0";
      document.body.appendChild(ta); ta.select(); try { ta.setSelectionRange(0, text.length); } catch (e) {}
      var ok = false; try { ok = document.execCommand("copy"); } catch (e) {}
      ta.remove();
      fb.textContent = ok ? label : "自动复制受限，请长按下方报告全选复制";
    }
    if (navigator.clipboard && window.isSecureContext) {
      navigator.clipboard.writeText(text).then(function(){ fb.textContent = label; }, fallback);
    } else fallback();
  }
  document.getElementById("copy-report").addEventListener("click", function(){
    copyText(document.getElementById("report").textContent, "✓ 已复制诊断报告，公开提交 Issue 前请快速核对");
  });
</script></body></html>"""
            val bytes = html.toByteArray(Charsets.UTF_8)
            val csp = "default-src 'none'; style-src 'unsafe-inline'; script-src 'nonce-$token'; base-uri 'none'; frame-ancestors 'none'"
            client.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nContent-Security-Policy: $csp\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                write(bytes); flush()
            }
        }
    }

    override fun close() {
        runCatching { socket.close() }
        acceptor.shutdownNow()
        workers.shutdownNow()
    }
}
