package com.example.bridge

import android.content.Context
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Component 2: Magic Connect Captive Portal Web Server (100% Local, Zero External Internet).
 *
 * Serves:
 * - `/` : Interactive Arabic Captive Portal ("صفحة التوصيل السحرية") with 1-tap connect,
 *         WPAD/PAC trigger, proxy copy button, and 3-step illustrated manual guide.
 * - `/wpad.dat` & `/proxy.pac` : Standard WPAD Proxy Auto-Config script.
 * - `/api/bridge-info` : Auto-discovery metadata for the Friend Karti App.
 * - `/api/unlock` : Password verification + peer device registration.
 */
class MagicPortalWebServer(
    private val context: Context,
    private val portalPort: Int = DEFAULT_PORTAL_PORT,
    private val proxyPort: Int = DEFAULT_PROXY_PORT,
    private val socksPort: Int = DEFAULT_SOCKS_PORT,
    private val dnsPort: Int = DEFAULT_DNS_PORT
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workers: ExecutorService? = null

    fun start(): Boolean {
        if (running.get()) return true
        val socket = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(portalPort))
            }
        }.getOrNull() ?: return false

        serverSocket = socket
        workers = Executors.newCachedThreadPool()
        running.set(true)

        acceptThread = Thread({
            while (running.get() && !socket.isClosed) {
                try {
                    val client = socket.accept()
                    workers?.execute { handleClient(client) }
                } catch (_: Throwable) {
                    if (!running.get()) break
                }
            }
        }, "KartiMagicPortalAccept").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { acceptThread?.interrupt() }
        acceptThread = null
        runCatching { workers?.shutdownNow() }
        workers = null
    }

    private fun handleClient(client: Socket) {
        val clientIp = client.inetAddress?.hostAddress.orEmpty().removePrefix("/")
        try {
            client.soTimeout = 10_000
            val input = BufferedInputStream(client.getInputStream(), 8192)
            val out = client.getOutputStream()

            val rawHead = readHttpHeaders(input) ?: return
            val headStr = rawHead.toString(Charsets.UTF_8)
            val lines = headStr.split("\r\n").filter { it.isNotEmpty() }
            if (lines.isEmpty()) return

            val reqParts = lines.first().split(" ")
            val method = reqParts.getOrElse(0) { "GET" }.uppercase()
            val fullTarget = reqParts.getOrElse(1) { "/" }
            val path = fullTarget.substringBefore('?')
            val queryStr = fullTarget.substringAfter('?', "")

            var contentLength = 0
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0 && lines[i].substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                    contentLength = lines[i].substring(idx + 1).trim().toIntOrNull() ?: 0
                }
            }
            val bodyStr = if (contentLength in 1..8192) {
                val buf = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val r = input.read(buf, read, contentLength - read)
                    if (r < 0) break
                    read += r
                }
                String(buf, 0, read, Charsets.UTF_8)
            } else {
                ""
            }

            if (clientIp.isNotBlank() && clientIp != "127.0.0.1") {
                BridgeTrafficRegistry.ensurePeerRegistered(clientIp)
            }

            val hostIp = HotspotNetworkDetector.resolveHotspotIp(context)
            val ownerState = BridgeTrafficRegistry.ownerState.value

            when (path) {
                "/wpad.dat", "/proxy.pac" -> {
                    val pac = buildWpadPacScript(hostIp, proxyPort, socksPort)
                    sendResponse(out, "200 OK", "application/x-ns-proxy-autoconfig", pac)
                }
                "/api/bridge-info" -> {
                    val json = JSONObject().apply {
                        put("service", "karti_super_bridge")
                        put("ownerName", ownerState.ownerDisplayName)
                        put("hostIp", hostIp)
                        put("proxyPort", proxyPort)
                        put("socksPort", socksPort)
                        put("portalPort", portalPort)
                        put("dnsPort", dnsPort)
                        put("passwordRequired", BridgeTrafficRegistry.isPasswordRequired())
                        put("pacUrl", "http://$hostIp:$portalPort/wpad.dat")
                    }.toString()
                    sendResponse(out, "200 OK", "application/json; charset=utf-8", json)
                }
                "/api/unlock" -> {
                    val params = parseFormOrQuery(if (method == "POST" && bodyStr.isNotBlank()) bodyStr else queryStr)
                    val pwd = params["pwd"] ?: params["password"]
                    val deviceName = params["device"] ?: params["name"]
                    if (!deviceName.isNullOrBlank() && clientIp.isNotBlank()) {
                        BridgeTrafficRegistry.updatePeerDeviceName(clientIp, deviceName)
                    }
                    val ok = BridgeTrafficRegistry.verifyPassword(pwd, clientIp)
                    val json = JSONObject().apply {
                        put("ok", ok)
                        put("hostIp", hostIp)
                        put("proxyPort", proxyPort)
                        put("socksPort", socksPort)
                        put("pacUrl", "http://$hostIp:$portalPort/wpad.dat")
                    }.toString()
                    sendResponse(out, if (ok) "200 OK" else "401 Unauthorized", "application/json; charset=utf-8", json)
                }
                "/api/dns" -> {
                    val params = parseFormOrQuery(queryStr)
                    val name = params["name"].orEmpty().trim()
                    val upstreamNet = HotspotNetworkDetector.findUpstreamInternetNetwork(context)
                    val ip = if (name.isNotBlank()) {
                        LocalDnsRelay.resolveHostAddress(name, upstreamNet)?.hostAddress.orEmpty()
                    } else {
                        ""
                    }
                    val json = JSONObject().apply {
                        put("name", name)
                        put("ip", ip)
                    }.toString()
                    sendResponse(out, "200 OK", "application/json; charset=utf-8", json)
                }
                else -> {
                    // Magic Connect Captive Portal Landing Page (handles /, /generate_204, etc.)
                    val html = buildMagicPortalHtml(
                        ownerName = ownerState.ownerDisplayName,
                        hostIp = hostIp,
                        proxyPort = proxyPort,
                        socksPort = socksPort,
                        portalPort = portalPort,
                        passwordRequired = BridgeTrafficRegistry.isPasswordRequired(),
                        isAlreadyAuthorized = BridgeTrafficRegistry.isIpAuthorized(clientIp)
                    )
                    sendResponse(out, "200 OK", "text/html; charset=utf-8", html)
                }
            }
        } catch (_: Throwable) {
            // Ignored
        } finally {
            runCatching { client.close() }
        }
    }

    private fun sendResponse(
        out: java.io.OutputStream,
        status: String,
        contentType: String,
        body: String
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 $status\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${bytes.size}\r\n")
            append("Cache-Control: no-store\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }.toByteArray(Charsets.UTF_8)
        out.write(headers)
        out.write(bytes)
        out.flush()
    }

    private fun readHttpHeaders(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream(1024)
        var state = 0
        while (out.size() < 16 * 1024) {
            val b = input.read()
            if (b == -1) return if (out.size() > 0) out.toByteArray() else null
            out.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) return out.toByteArray() else 0
                else -> 0
            }
        }
        return out.toByteArray()
    }

    private fun parseFormOrQuery(raw: String): Map<String, String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyMap()
        if (trimmed.startsWith("{")) {
            val map = mutableMapOf<String, String>()
            runCatching {
                val obj = JSONObject(trimmed)
                for (k in obj.keys()) {
                    map[k] = obj.optString(k, "")
                }
            }
            return map
        }
        val result = mutableMapOf<String, String>()
        for (pair in trimmed.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, eq), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(eq + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) result[k] = v
            }
        }
        return result
    }

    companion object {
        fun buildWpadPacScript(
            hostIp: String,
            proxyPort: Int,
            socksPort: Int = DEFAULT_SOCKS_PORT
        ): String {
            return """
                function FindProxyForURL(url, host) {
                    if (isPlainHostName(host) ||
                        shExpMatch(host, "*.local") ||
                        isInNet(dnsResolve(host), "10.0.0.0", "255.0.0.0") ||
                        isInNet(dnsResolve(host), "172.16.0.0", "255.240.0.0") ||
                        isInNet(dnsResolve(host), "192.168.0.0", "255.255.0.0") ||
                        isInNet(dnsResolve(host), "127.0.0.0", "255.0.0.0")) {
                        return "DIRECT";
                    }
                    return "PROXY $hostIp:$proxyPort; SOCKS5 $hostIp:$socksPort; DIRECT";
                }
            """.trimIndent()
        }

        fun buildMagicPortalHtml(
            ownerName: String,
            hostIp: String,
            proxyPort: Int,
            socksPort: Int,
            portalPort: Int,
            passwordRequired: Boolean,
            isAlreadyAuthorized: Boolean
        ): String {
            val safeOwner = ownerName
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
            val pacUrl = "http://$hostIp:$portalPort/wpad.dat"
            val showLockBox = passwordRequired && !isAlreadyAuthorized

            return """
                <!DOCTYPE html>
                <html lang="ar" dir="rtl">
                <head>
                  <meta charset="UTF-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0" />
                  <title>صفحة التوصيل السحرية — كرتي</title>
                  <style>
                    * { box-sizing: border-box; font-family: system-ui, -apple-system, sans-serif; }
                    body {
                      margin: 0; padding: 18px; min-height: 100vh;
                      background: radial-gradient(circle at top right, #0d2b3e, #07111e 65%);
                      color: #f4f7fb; display: flex; justify-content: center; align-items: center;
                    }
                    .card {
                      width: 100%; max-width: 440px; background: #0d1d30;
                      border: 1.5px solid rgba(0,230,118,0.38); border-radius: 24px;
                      padding: 22px; box-shadow: 0 20px 50px rgba(0,0,0,0.45);
                    }
                    .badge {
                      display: inline-block; padding: 6px 12px; border-radius: 999px;
                      background: rgba(0,230,118,0.16); color: #00e676; font-size: 13px; font-weight: 700;
                    }
                    h1 { font-size: 21px; line-height: 1.5; margin: 14px 0 8px; color: #fff; }
                    p.sub { color: #b6c6d9; font-size: 14px; line-height: 1.65; margin: 0 0 18px; }
                    .input-box {
                      width: 100%; padding: 13px 14px; border-radius: 14px; border: 1px solid #2b4564;
                      background: #07111e; color: #fff; font-size: 15px; margin-bottom: 12px;
                    }
                    .btn-main {
                      width: 100%; padding: 15px; border: 0; border-radius: 16px;
                      background: linear-gradient(90deg, #00e676, #00b0ff);
                      color: #06131f; font-size: 17px; font-weight: 800; cursor: pointer;
                    }
                    .btn-sub {
                      width: 100%; padding: 12px; border-radius: 14px; border: 1px solid #2a4a6a;
                      background: #132840; color: #8be9ff; font-size: 14px; font-weight: 700;
                      cursor: pointer; margin-top: 10px;
                    }
                    .status {
                      margin-top: 12px; padding: 10px 12px; border-radius: 12px; font-size: 13px;
                      background: rgba(0,176,255,0.14); border: 1px solid rgba(0,176,255,0.35);
                      color: #bceeff; display: none; line-height: 1.6;
                    }
                    .steps {
                      margin-top: 16px; background: #091524; border: 1px solid rgba(255,255,255,0.08);
                      border-radius: 16px; padding: 14px;
                    }
                    .step {
                      display: flex; gap: 10px; align-items: flex-start; margin-bottom: 11px;
                    }
                    .step:last-child { margin-bottom: 0; }
                    .num {
                      min-width: 26px; height: 26px; border-radius: 50%; background: #00e676;
                      color: #07111e; font-weight: 800; font-size: 13px; display: flex;
                      align-items: center; justify-content: center;
                    }
                    .step-txt { font-size: 13.5px; color: #d8e5f2; line-height: 1.55; }
                    .mono {
                      direction: ltr; unicode-bidi: embed; font-family: monospace;
                      background: #142a44; padding: 2px 7px; border-radius: 6px; color: #00e676;
                      font-weight: 700;
                    }
                    .grid-info {
                      display: grid; grid-template-columns: 1fr 1fr; gap: 8px; margin-top: 12px;
                    }
                    .mini {
                      background: #10243a; border-radius: 12px; padding: 10px; text-align: center;
                    }
                    .mini small { display: block; color: #8da6c2; font-size: 11px; margin-bottom: 3px; }
                    .mini strong { color: #00e676; font-family: monospace; font-size: 14px; direction: ltr; display: inline-block; }
                  </style>
                </head>
                <body>
                  <div class="card">
                    <span class="badge">جسر مشاركة الإنترنت الخارق • بدون روت</span>
                    <h1>🚀 مرحباً! صديقك $safeOwner يشارك معك الإنترنت</h1>
                    <p class="sub">اضغط الزر لتفعيل الإنترنت فوراً — لا حاجة لأي إعدادات معقدة</p>

                    ${if (showLockBox) """
                    <div id="lockBox">
                      <input id="pwdInput" class="input-box" type="password" placeholder="أدخل كلمة مرور المشاركة..." />
                    </div>
                    """ else ""}

                    <button class="btn-main" onclick="activateMagicBridge()">تشغيل الإنترنت الآن 🚀</button>

                    <div id="statusMsg" class="status"></div>

                    <div class="grid-info">
                      <div class="mini"><small>عنوان البروكسي (IP)</small><strong>$hostIp</strong></div>
                      <div class="mini"><small>المنفذ (HTTP / SOCKS5)</small><strong>$proxyPort / $socksPort</strong></div>
                    </div>

                    <button class="btn-sub" onclick="copyProxySettings()">نسخ إعدادات البروكسي 📋</button>
                    <button class="btn-sub" onclick="copyPacUrl()">نسخ رابط التفعيل التلقائي (PAC) 🔗</button>

                    <div class="steps" id="manualSteps">
                      <div style="font-weight:800; color:#00e676; margin-bottom:10px; font-size:14px;">
                        إعداد يدوي سريع في 3 خطوات فقط:
                      </div>
                      <div class="step">
                        <div class="num">1</div>
                        <div class="step-txt">افتح <b>إعدادات الواي فاي</b> في هاتفك واضغط مطولاً على الشبكة المتصلة ← <b>تعديل الشبكة</b>.</div>
                      </div>
                      <div class="step">
                        <div class="num">2</div>
                        <div class="step-txt">اختر <b>خيارات متقدمة</b> ← <b>الوكيل (Proxy)</b> ← اختر <b>تكوين تلقائي</b> وضع الرابط:<br><span class="mono">$pacUrl</span><br>أو اختر <b>يدوي</b>.</div>
                      </div>
                      <div class="step">
                        <div class="num">3</div>
                        <div class="step-txt">أدخل اسم المضيف <span class="mono">$hostIp</span> والمنفذ <span class="mono">$proxyPort</span> ثم اضغط <b>حفظ</b> واستمتع بالإنترنت!</div>
                      </div>
                    </div>
                  </div>

                  <script>
                    var hostIp = "$hostIp";
                    var proxyPort = "$proxyPort";
                    var pacUrl = "$pacUrl";
                    var needsPwd = ${if (showLockBox) "true" else "false"};

                    function showStatus(msg, isErr) {
                      var box = document.getElementById('statusMsg');
                      box.style.display = 'block';
                      box.style.borderColor = isErr ? 'rgba(255,82,82,0.55)' : 'rgba(0,230,118,0.45)';
                      box.style.color = isErr ? '#ffb3b3' : '#b9ffe0';
                      box.innerHTML = msg;
                    }

                    async function activateMagicBridge() {
                      var devName = (navigator.userAgent || '').slice(0, 60);
                      if (needsPwd) {
                        var pwdEl = document.getElementById('pwdInput');
                        var pwdVal = pwdEl ? pwdEl.value.trim() : '';
                        if (!pwdVal) {
                          showStatus('⚠️ يرجى إدخال كلمة مرور المشاركة أولاً.', true);
                          return;
                        }
                        try {
                          var res = await fetch('/api/unlock', {
                            method: 'POST',
                            headers: { 'Content-Type': 'application/json' },
                            body: JSON.stringify({ pwd: pwdVal, device: devName })
                          });
                          var data = await res.json();
                          if (!data.ok) {
                            showStatus('❌ كلمة المرور غير صحيحة، تأكد منها من صديقك.', true);
                            return;
                          }
                          needsPwd = false;
                          var lb = document.getElementById('lockBox');
                          if (lb) lb.style.display = 'none';
                        } catch (e) {
                          showStatus('⚠️ تعذر التحقق من كلمة المرور حالياً.', true);
                          return;
                        }
                      }

                      // Copy proxy details & trigger WPAD PAC configuration helper
                      copyTextSilent(hostIp + ':' + proxyPort);
                      showStatus('✅ تم فتح التصريح لجهازك وتجهيز التفعيل التلقائي!<br>إذا لم يتفعل الإنترنت تلقائياً، انسخ الإعدادات بالأسفل وضعها في خيار <b>الوكيل (Proxy)</b> بالواي فاي — أو افتح تطبيق <b>كرتي</b> واضغط «اتصال سريع بكل التطبيقات 🚀».', false);

                      // Attempt opening Android Wi-Fi settings intent smoothly as helper
                      try {
                        var iframe = document.createElement('iframe');
                        iframe.style.display = 'none';
                        iframe.src = pacUrl;
                        document.body.appendChild(iframe);
                      } catch (e) {}
                    }

                    function copyProxySettings() {
                      var txt = hostIp + ':' + proxyPort;
                      copyTextSilent(txt);
                      showStatus('✅ تم نسخ إعدادات البروكسي: <span class="mono">' + txt + '</span>', false);
                    }

                    function copyPacUrl() {
                      copyTextSilent(pacUrl);
                      showStatus('✅ تم نسخ رابط التفعيل التلقائي: <span class="mono">' + pacUrl + '</span>', false);
                    }

                    function copyTextSilent(text) {
                      if (navigator.clipboard && navigator.clipboard.writeText) {
                        navigator.clipboard.writeText(text).catch(function(){ fallbackCopy(text); });
                      } else {
                        fallbackCopy(text);
                      }
                    }

                    function fallbackCopy(text) {
                      var ta = document.createElement('textarea');
                      ta.value = text;
                      ta.style.position = 'fixed';
                      ta.style.opacity = '0';
                      document.body.appendChild(ta);
                      ta.focus();
                      ta.select();
                      try { document.execCommand('copy'); } catch (e) {}
                      document.body.removeChild(ta);
                    }
                  </script>
                </body>
                </html>
            """.trimIndent()
        }
    }
}
