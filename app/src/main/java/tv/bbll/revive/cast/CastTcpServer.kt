package tv.bbll.revive.cast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import tv.bbll.revive.util.AppLog
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

class CastTcpServer(
    private val scope: CoroutineScope,
    private val preferredPort: Int = 38589,
    private val hostIpProvider: () -> String,
    private val friendlyNameProvider: () -> String,
    private val uuidProvider: () -> String,
    private val onNvaCommand: (action: String, jsonPayload: String, clientIp: String) -> String,
    private val onSoapAction: (path: String, soapAction: String, body: String, clientIp: String) -> String
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    val boundPort: Int
        get() = serverSocket?.localPort ?: 0

    fun start(): Int {
        stop()
        val ss = try {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(preferredPort))
            }
        } catch (_: Exception) {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
        serverSocket = ss
        val port = ss.localPort
        CastDebugLog.listenPort = port
        CastDebugLog.log("HTTP", "TCP/NVA 服务已监听端口 $port")

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !ss.isClosed) {
                val client = try {
                    ss.accept()
                } catch (_: Exception) {
                    break
                }
                launch(Dispatchers.IO) {
                    handleClient(client)
                }
            }
        }
        return port
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(socket: Socket) {
        val clientIp = socket.inetAddress?.hostAddress.orEmpty()
        try {
            socket.soTimeout = 15_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val headerBytes = readUntilHeaderEnd(input) ?: return
            val headerText = String(headerBytes, Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull().orEmpty().trim()
            if (requestLine.isEmpty()) return

            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty()
            val protocol = parts.getOrNull(2).orEmpty()

            val headers = LinkedHashMap<String, String>()
            for (i in 1 until lines.size) {
                val line = lines[i]
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase(Locale.US)] =
                        line.substring(colon + 1).trim()
                }
            }

            CastDebugLog.lastClientIp = clientIp

            // 1. NVA/1.0 SETUP handshake -> upgrade socket to persistent binary session
            if (method.equals("SETUP", ignoreCase = true) || protocol.startsWith("NVA/", ignoreCase = true)) {
                handleNvaSession(socket, input, output, requestLine, headers, clientIp)
                return
            }

            if (headers["expect"]?.contains("100-continue", ignoreCase = true) == true) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }

            // 2. Standard HTTP / UPnP XML / SOAP / Debug web page
            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, 2 * 1024 * 1024) ?: 0
            val bodyBytes = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
            val bodyStr = String(bodyBytes, Charsets.UTF_8)

            val pathOnly = path.substringBefore('?')
            val queryParams = parseQueryParams(path.substringAfter('?', ""))

            CastDebugLog.httpRequestCount.incrementAndGet()
            if (!pathOnly.startsWith("/debug") && !pathOnly.startsWith("/logs")) {
                CastDebugLog.log(
                    "HTTP",
                    "$clientIp $method $path (len=$contentLength, soap=${headers["soapaction"].orEmpty()})"
                )
            }

            when {
                pathOnly == "/description.xml" -> {
                    val xml = CastXmlTemplates.buildDescriptionXml(
                        friendlyName = friendlyNameProvider(),
                        uuid = uuidProvider(),
                        hostIp = hostIpProvider(),
                        port = boundPort
                    )
                    writeHttpResponse(output, 200, "OK", "text/xml; charset=utf-8", xml)
                }

                pathOnly == "/dlna/NirvanaControl.xml" -> {
                    writeHttpResponse(output, 200, "OK", "text/xml; charset=utf-8", CastXmlTemplates.nirvanaScpdXml())
                }

                pathOnly == "/dlna/AVTransport.xml" -> {
                    writeHttpResponse(output, 200, "OK", "text/xml; charset=utf-8", CastXmlTemplates.avTransportScpdXml())
                }

                pathOnly == "/dlna/RenderingControl.xml" -> {
                    writeHttpResponse(output, 200, "OK", "text/xml; charset=utf-8", CastXmlTemplates.renderingControlScpdXml())
                }

                pathOnly == "/dlna/ConnectionManager.xml" -> {
                    writeHttpResponse(output, 200, "OK", "text/xml; charset=utf-8", CastXmlTemplates.connectionManagerScpdXml())
                }

                pathOnly.startsWith("/dlna/") && pathOnly.endsWith(".xml") -> {
                    writeHttpResponse(output, 200, "OK", "text/xml; charset=utf-8", CastXmlTemplates.minimalScpdXml())
                }

                pathOnly == "/debug" || pathOnly == "/logs" || pathOnly == "/" -> {
                    writeHttpResponse(output, 200, "OK", "text/html; charset=utf-8", buildDebugHtml())
                }

                pathOnly == "/debug.json" -> {
                    writeHttpResponse(output, 200, "OK", "application/json; charset=utf-8", buildDebugJson())
                }

                pathOnly == "/debug/clear" -> {
                    CastDebugLog.clear()
                    writeHttpResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""")
                }

                pathOnly == "/logs.json" -> {
                    writeHttpResponse(output, 200, "OK", "application/json; charset=utf-8", buildAppLogsJson(queryParams))
                }

                pathOnly == "/logs.txt" -> {
                    val level = AppLog.Level.fromString(queryParams["level"])
                    val q = queryParams["q"].orEmpty()
                    val text = AppLog.snapshot(minLevel = level, query = q)
                        .joinToString("\n") { it.formatted() }
                    writeHttpResponse(output, 200, "OK", "text/plain; charset=utf-8", text)
                }

                pathOnly == "/logs/clear" -> {
                    AppLog.clear()
                    writeHttpResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""")
                }

                pathOnly == "/logs/logcat" -> {
                    val lines = queryParams["lines"]?.toIntOrNull() ?: 800
                    val text = AppLog.captureProcessLogcat(lines)
                    writeHttpResponse(output, 200, "OK", "text/plain; charset=utf-8", text)
                }

                pathOnly == "/logs/crash" -> {
                    val crash = AppLog.readLastCrash().ifBlank { "(暂无未捕获崩溃日志)" }
                    writeHttpResponse(output, 200, "OK", "text/plain; charset=utf-8", crash)
                }

                pathOnly == "/logs/crash/clear" -> {
                    AppLog.clearLastCrash()
                    writeHttpResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""")
                }

                method.equals("POST", ignoreCase = true) -> {
                    val soapAction = headers["soapaction"].orEmpty().trim('"')
                    CastDebugLog.log("SOAP", "$path action=$soapAction body=${bodyStr.take(4096)}")
                    val respXml = onSoapAction(path, soapAction, bodyStr, clientIp)
                    writeHttpResponse(output, 200, "OK", "text/xml; charset=utf-8", respXml)
                }

                method.equals("SUBSCRIBE", ignoreCase = true) -> {
                    val sid = "uuid:${UUID.randomUUID()}"
                    val resp = "HTTP/1.1 200 OK\r\n" +
                        "SID: $sid\r\n" +
                        "TIMEOUT: Second-1800\r\n" +
                        "Content-Length: 0\r\n" +
                        "Connection: close\r\n\r\n"
                    output.write(resp.toByteArray(Charsets.UTF_8))
                    output.flush()
                }

                else -> {
                    CastDebugLog.log("HTTP", "未匹配请求: $method $path headers=$headers")
                    writeHttpResponse(output, 200, "OK", "text/plain; charset=utf-8", "OK")
                }
            }
        } catch (e: Exception) {
            CastDebugLog.log("ERR", "TCP($clientIp) 异常: ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun handleNvaSession(
        socket: Socket,
        input: BufferedInputStream,
        output: OutputStream,
        requestLine: String,
        headers: Map<String, String>,
        clientIp: String
    ) {
        val sessionId = headers["session"]?.takeIf { it.isNotEmpty() } ?: UUID.randomUUID().toString()
        val cseq = headers["cseq"] ?: "1"
        CastDebugLog.nvaSessionCount.incrementAndGet()
        CastDebugLog.activeSessionId = sessionId
        CastDebugLog.log("NVA-IN", "握手 $clientIp: $requestLine | headers=$headers")

        val handshakeResp = buildString {
            append("NVA/1.0 200 OK\r\n")
            append("CSeq: $cseq\r\n")
            append("Session: $sessionId\r\n")
            append("NvaVersion: 1\r\n")
            append("Content-Length: 0\r\n")
            append("\r\n")
        }
        output.write(handshakeResp.toByteArray(Charsets.UTF_8))
        output.flush()
        CastDebugLog.log("NVA-OUT", "握手成功回复 Session=$sessionId")

        // Switch to long-lived timeout for persistent control channel
        socket.soTimeout = 60_000
        val dataIn = DataInputStream(input)
        while (!socket.isClosed) {
            val frame = try {
                NvaCodec.readFrame(dataIn)
            } catch (_: java.net.SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                CastDebugLog.log("NVA-IN", "会话断开($clientIp): ${e.javaClass.simpleName}: ${e.message}")
                break
            } ?: break

            CastDebugLog.nvaFrameCount.incrementAndGet()
            when (frame.opcode) {
                NvaCodec.OP_HEARTBEAT_REQ -> {
                    val pong = NvaCodec.encodeHeartbeatPong(frame.seqId)
                    output.write(pong)
                    output.flush()
                }

                NvaCodec.OP_CLIENT_CMD -> {
                    val action = frame.action
                    val payload = frame.jsonPayload
                    CastDebugLog.lastCommand = action
                    CastDebugLog.log(
                        "NVA-IN",
                        "CMD seq=${frame.seqId} action=$action args=${frame.args} hex=${frame.rawHex}"
                    )
                    val respJson = onNvaCommand(action, payload, clientIp)
                    val respBytes = NvaCodec.encodeResponse(frame.seqId, respJson)
                    output.write(respBytes)
                    output.flush()
                    CastDebugLog.log("NVA-OUT", "RESP seq=${frame.seqId} action=$action body=$respJson")
                }

                else -> {
                    CastDebugLog.log(
                        "NVA-IN",
                        "未知帧 op=0x${frame.opcode.toString(16)} seq=${frame.seqId} hex=${frame.rawHex}"
                    )
                }
            }
        }
        if (CastDebugLog.activeSessionId == sessionId) {
            CastDebugLog.activeSessionId = ""
        }
    }

    private fun readUntilHeaderEnd(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < 64 * 1024) {
            val b = input.read()
            if (b < 0) {
                return if (out.size() == 0) null else out.toByteArray()
            }
            out.write(b)
            matched = when (matched) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (matched == 4) break
        }
        return out.toByteArray()
    }

    private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val n = input.read(buf, offset, length - offset)
            if (n < 0) break
            offset += n
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun writeHttpResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: String
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Access-Control-Allow-Origin: *\r\n" +
            "Connection: close\r\n\r\n"
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(bytes)
        output.flush()
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        query.split('&').forEach { pair ->
            if (pair.isEmpty()) return@forEach
            val idx = pair.indexOf('=')
            val k = runCatching { URLDecoder.decode(if (idx >= 0) pair.substring(0, idx) else pair, "UTF-8") }.getOrDefault("")
            val v = if (idx >= 0) runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("") else ""
            if (k.isNotEmpty()) map[k] = v
        }
        return map
    }

    private fun buildAppLogsJson(params: Map<String, String>): String {
        val since = params["since"]?.toLongOrNull() ?: 0L
        val level = AppLog.Level.fromString(params["level"])
        val q = params["q"].orEmpty()
        val items = AppLog.snapshot(sinceSeq = since, minLevel = level, query = q)
        val root = JSONObject()
        root.put("lastSeq", AppLog.lastSeq())
        root.put("count", items.size)
        root.put("hasCrash", AppLog.hasLastCrash())
        val arr = JSONArray()
        items.forEach { arr.put(it.formatted()) }
        root.put("logs", arr)
        return root.toString()
    }

    private fun buildDebugJson(): String {
        val root = JSONObject()
        root.put("running", CastDebugLog.isRunning)
        root.put("deviceName", CastDebugLog.deviceName)
        root.put("uuid", CastDebugLog.deviceUuid)
        root.put("ip", CastDebugLog.listenIp)
        root.put("port", CastDebugLog.listenPort)
        root.put("ssdpCount", CastDebugLog.ssdpSearchCount.get())
        root.put("httpCount", CastDebugLog.httpRequestCount.get())
        root.put("nvaSessions", CastDebugLog.nvaSessionCount.get())
        root.put("nvaFrames", CastDebugLog.nvaFrameCount.get())
        root.put("lastClientIp", CastDebugLog.lastClientIp)
        root.put("lastCommand", CastDebugLog.lastCommand)
        root.put("lastError", CastDebugLog.lastError)
        val arr = JSONArray()
        CastDebugLog.snapshot().forEach { arr.put(it.formatted()) }
        root.put("logs", arr)
        return root.toString()
    }

    private fun buildDebugHtml(): String = """<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>BBLL Revive 调试与日志台</title>
<style>
  body{background:#16181f;color:#e8eaf0;font-family:monospace;margin:16px;}
  h2{color:#fb7299;margin:0 0 10px 0;}
  .tabs{display:flex;gap:8px;margin-bottom:12px;flex-wrap:wrap;}
  .tab{background:#2a2e3d;color:#cfd4e0;border:none;border-radius:8px;padding:8px 16px;cursor:pointer;font-size:14px;font-weight:bold;}
  .tab.active{background:#fb7299;color:#fff;}
  .card{background:#222530;border-radius:8px;padding:12px;margin-bottom:12px;line-height:1.6;font-size:13px;}
  .toolbar{display:flex;gap:8px;margin-bottom:10px;flex-wrap:wrap;align-items:center;}
  button{background:#fb7299;color:#fff;border:none;border-radius:6px;padding:7px 12px;cursor:pointer;font-size:13px;}
  button.sec{background:#3a3f52;}
  select,input{background:#222530;color:#e8eaf0;border:1px solid #3a3f52;border-radius:6px;padding:6px 10px;font-size:13px;}
  pre{background:#0f1117;padding:12px;border-radius:8px;overflow:auto;max-height:70vh;white-space:pre-wrap;word-break:break-all;font-size:12px;line-height:1.5;}
</style>
</head>
<body>
  <h2>BBLL Revive 调试与完整日志台</h2>
  <div class="tabs">
    <button class="tab active" id="tab-app" onclick="switchTab('app')">完整应用日志</button>
    <button class="tab" id="tab-logcat" onclick="switchTab('logcat')">进程 Logcat</button>
    <button class="tab" id="tab-crash" onclick="switchTab('crash')">崩溃日志</button>
    <button class="tab" id="tab-cast" onclick="switchTab('cast')">哔哩必连投屏</button>
  </div>
  <div class="card" id="status">加载中...</div>
  <div class="toolbar">
    <button onclick="refresh()">立即刷新</button>
    <select id="level" onchange="refresh()">
      <option value="">全部级别</option>
      <option value="I">INFO+</option>
      <option value="W">WARN+</option>
      <option value="E">ERROR</option>
    </select>
    <input id="query" placeholder="过滤关键词 / Tag..." oninput="refresh()"/>
    <button class="sec" id="autoBtn" onclick="toggleAuto()">自动刷新: 开</button>
    <button class="sec" onclick="copyLogs()">复制日志</button>
    <button class="sec" onclick="downloadLogs()">下载 .txt</button>
    <button class="sec" onclick="clearLogs()">清空</button>
  </div>
  <pre id="logs"></pre>
<script>
let activeTab = 'app';
let autoRefresh = true;
let lastText = '';
function switchTab(t){
  activeTab = t;
  ['app','logcat','crash','cast'].forEach(id=>{
    document.getElementById('tab-'+id).classList.toggle('active', id===t);
  });
  document.getElementById('level').style.display = t==='app' ? '' : 'none';
  document.getElementById('query').style.display = t==='app' ? '' : 'none';
  refresh();
}
function toggleAuto(){
  autoRefresh = !autoRefresh;
  document.getElementById('autoBtn').innerText = '自动刷新: ' + (autoRefresh ? '开' : '关');
}
async function refresh(){
  try{
    const pre = document.getElementById('logs');
    const atBottom = pre.scrollTop + pre.clientHeight >= pre.scrollHeight - 40;
    if(activeTab === 'app'){
      const lv = document.getElementById('level').value;
      const q = document.getElementById('query').value;
      const r = await fetch('/logs.json?level=' + encodeURIComponent(lv) + '&q=' + encodeURIComponent(q));
      const d = await r.json();
      document.getElementById('status').innerText =
        '完整应用日志 | 条数: ' + d.count + ' | 最新序号: ' + d.lastSeq +
        (d.hasCrash ? ' | [检测到未捕获崩溃日志，请切到「崩溃日志」查看]' : '') +
        '\n终端直取: curl http://' + location.host + '/logs.txt';
      lastText = (d.logs || []).join('\n');
      pre.innerText = lastText || '(暂无匹配日志)';
    } else if(activeTab === 'logcat'){
      const r = await fetch('/logs/logcat?lines=800');
      lastText = await r.text();
      document.getElementById('status').innerText = '当前 App 进程 Logcat (最近 800 行) | 终端直取: curl http://' + location.host + '/logs/logcat';
      pre.innerText = lastText;
    } else if(activeTab === 'crash'){
      const r = await fetch('/logs/crash');
      lastText = await r.text();
      document.getElementById('status').innerText = '最近一次未捕获崩溃堆栈 | 终端直取: curl http://' + location.host + '/logs/crash';
      pre.innerText = lastText;
    } else {
      const r = await fetch('/debug.json');
      const d = await r.json();
      document.getElementById('status').innerText =
        '状态: ' + (d.running ? '运行中' : '已停止') +
        ' | 设备名: ' + d.deviceName +
        ' | 监听: http://' + d.ip + ':' + d.port + '\n' +
        '统计: SSDP=' + d.ssdpCount + ' HTTP=' + d.httpCount + ' NVA会话=' + d.nvaSessions + ' 帧=' + d.nvaFrames + '\n' +
        '最近客户端: ' + (d.lastClientIp || '-') + ' | 最近指令: ' + (d.lastCommand || '-') +
        (d.lastError ? ('\n最近错误: ' + d.lastError) : '');
      lastText = (d.logs || []).join('\n');
      pre.innerText = lastText || '(暂无投屏日志)';
    }
    if(atBottom) pre.scrollTop = pre.scrollHeight;
  }catch(e){
    document.getElementById('status').innerText = '刷新失败: ' + e;
  }
}
async function copyLogs(){
  try{ await navigator.clipboard.writeText(lastText); alert('已复制日志'); }
  catch(e){ prompt('请手动复制:', lastText); }
}
function downloadLogs(){
  const blob = new Blob([lastText], {type:'text/plain;charset=utf-8'});
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = 'bbll-' + activeTab + '-' + Date.now() + '.txt';
  a.click();
}
async function clearLogs(){
  if(activeTab === 'app') await fetch('/logs/clear');
  else if(activeTab === 'crash') await fetch('/logs/crash/clear');
  else if(activeTab === 'cast') await fetch('/debug/clear');
  refresh();
}
refresh();
setInterval(()=>{ if(autoRefresh && activeTab !== 'logcat') refresh(); }, 2000);
</script>
</body>
</html>"""
}
