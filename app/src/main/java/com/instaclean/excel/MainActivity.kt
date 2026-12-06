package com.instaclean.excel

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private lateinit var webView: WebView
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var localServer: EmbeddedLocalServer? = null
    private val FILE_PICK_REQ = 1042

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val appHtmlBytes = assets.open("app.html").use { it.readBytes() }
        val srv = EmbeddedLocalServer(appHtmlBytes)
        val port = srv.start()
        localServer = srv

        webView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        setContentView(webView)

        val ws = webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.allowFileAccess = true
        ws.allowContentAccess = true
        ws.cacheMode = WebSettings.LOAD_DEFAULT
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        ws.setSupportMultipleWindows(false)

        webView.addJavascriptInterface(AndroidDownloadBridge(), "AndroidDownloader")

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val host = (uri.host ?: "").lowercase(Locale.US)
                if (host == "127.0.0.1" || host == "localhost") {
                    return false
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                return try {
                    val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                    }
                    startActivityForResult(intent, FILE_PICK_REQ)
                    true
                } catch (_: Exception) {
                    fileChooserCallback = null
                    Toast.makeText(this@MainActivity, "خطا در باز کردن انتخاب‌گر فایل", Toast.LENGTH_SHORT).show()
                    false
                }
            }
        }

        webView.loadUrl("http://127.0.0.1:" + port + "/")
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == FILE_PICK_REQ) {
            val cb = fileChooserCallback
            fileChooserCallback = null
            if (cb != null) {
                val uri = if (resultCode == RESULT_OK) data?.data else null
                cb.onReceiveValue(if (uri != null) arrayOf(uri) else null)
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (this::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
        } else {
            moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        localServer?.stop()
        localServer = null
        if (this::webView.isInitialized) {
            webView.destroy()
        }
    }

    inner class AndroidDownloadBridge {
        @JavascriptInterface
        fun saveBase64File(rawFileName: String, base64Data: String, mimeType: String) {
            try {
                val safeName = rawFileName
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    .trim()
                    .ifEmpty { "instagram_cleaned.xlsx" }
                val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                val mime = mimeType.ifBlank {
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    }
                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw IllegalStateException("MediaStore insert failed")
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                        out.flush()
                    } ?: throw IllegalStateException("Cannot open output stream")
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            "ذخیره شد در پوشه Downloads: " + safeName,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val pubDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    val targetDir = if (pubDir != null && (pubDir.exists() || pubDir.mkdirs()) && pubDir.canWrite()) {
                        pubDir
                    } else {
                        getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir
                    }
                    val outFile = File(targetDir, safeName)
                    FileOutputStream(outFile).use { it.write(bytes) }
                    runOnUiThread {
                        Toast.makeText(
                            this@MainActivity,
                            "فایل ذخیره شد: " + outFile.absolutePath,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "خطا در ذخیره فایل اکسل: " + (e.message ?: "نامشخص"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
}

private data class SessionInfo(val header: String, val csrf: String, val viewerId: String)
private data class OgInfo(val fullName: String, val pic: String)
private data class EmbeddedUser(
    val fullName: String,
    val pic: String,
    val anon: Boolean?,
    val id: String,
    val username: String,
    val score: Int
)

private class EmbeddedLocalServer(private val appHtml: ByteArray) {
    private val pool: ExecutorService = Executors.newCachedThreadPool()
    private var serverSocket: ServerSocket? = null

    @Volatile private var running = false
    @Volatile private var lastWorkingSource = ""
    @Volatile private var webProfileDead = false
    @Volatile private var authEverSucceeded = false

    private val browserUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private val usernameRe = Regex("^[a-zA-Z0-9._]{1,30}$")
    private val numIdRe = Regex("^\\d{4,20}$")
    private val reservedPaths = setOf("p", "reel", "reels", "stories", "explore", "accounts", "direct", "tv")
    private val allowedCookies = setOf(
        "sessionid", "csrftoken", "ds_user_id", "mid", "ig_did", "ig_nrcb", "rur", "datr", "ps_l", "ps_n", "wd"
    )
    private val defaultPicMarkers = listOf(
        "44884218_345707102882519_2446069589734326272_n",
        "284268029_1755485118125163",
        "default_profile",
        "anonymous",
        "/static/images/profile/"
    )

    fun start(): Int {
        val ss = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        running = true
        pool.execute {
            while (running && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    pool.execute { handleClient(client) }
                } catch (_: Exception) {
                    if (!running) break
                }
            }
        }
        return ss.localPort
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 15000
            val input = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()

            val reqLine = readLineAscii(input) ?: return
            val parts = reqLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val rawTarget = parts[1]

            var contentLength = 0
            while (true) {
                val h = readLineAscii(input) ?: break
                if (h.isEmpty()) break
                val colon = h.indexOf(':')
                if (colon > 0) {
                    val key = h.substring(0, colon).trim().lowercase(Locale.US)
                    val value = h.substring(colon + 1).trim()
                    if (key == "content-length") {
                        contentLength = value.toIntOrNull() ?: 0
                    }
                }
            }

            val qIdx = rawTarget.indexOf('?')
            val path = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
            val query = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""

            when {
                method == "GET" && path == "/" -> {
                    sendResponse(out, 200, "OK", "text/html; charset=utf-8", appHtml, null)
                }
                method == "POST" && path == "/api/preview-profile" -> {
                    if (contentLength < 0 || contentLength > 120000) {
                        sendJson(out, JSONObject().put("status", "error").put("fullName", "").put("detail", "درخواست نامعتبر"))
                        return
                    }
                    val bodyBytes = readExact(input, contentLength)
                    val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)
                    val result = try {
                        val parsed = JSONObject(bodyStr.ifBlank { "{}" })
                        val username = extractUsername(parsed.optString("username", ""), parsed.optString("url", ""))
                        val sess = parseSession(parsed.optString("sessionId", ""))
                        if (username == null) {
                            JSONObject().put("status", "invalid").put("fullName", "").put("detail", "نام کاربری نامعتبر است")
                        } else {
                            lookupProfile(username, parsed.optString("accountId", ""), sess)
                        }
                    } catch (_: Exception) {
                        JSONObject().put("status", "error").put("fullName", "").put("detail", "خطای داخلی سرور محلی")
                    }
                    sendJson(out, result)
                }
                method == "GET" && path == "/api/proxy-avatar" -> {
                    handleAvatarProxy(out, query)
                }
                else -> {
                    sendResponse(out, 404, "Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray(), null)
                }
            }
        }
    }

    private fun handleAvatarProxy(out: OutputStream, query: String) {
        val rawU = getQueryParam(query, "u") ?: ""
        if (rawU.isEmpty() || rawU.length > 2048) {
            sendResponse(out, 400, "Bad Request", "text/plain", "Invalid URL".toByteArray(), null)
            return
        }
        try {
            val target = URL(rawU)
            val host = target.host.lowercase(Locale.US)
            val allowedHost = host.endsWith(".cdninstagram.com") || host.endsWith(".fbcdn.net") || host.endsWith(".instagram.com")
            if (target.protocol.lowercase(Locale.US) != "https" || !allowedHost) {
                sendResponse(out, 403, "Forbidden", "text/plain", "Forbidden".toByteArray(), null)
                return
            }
            val conn = (target.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 9000
                readTimeout = 10000
                setRequestProperty("User-Agent", browserUa)
                setRequestProperty("Referer", "https://www.instagram.com/")
                setRequestProperty("Accept-Encoding", "identity")
            }
            val code = conn.responseCode
            val ct = conn.contentType ?: ""
            if (code !in 200..299 || !ct.lowercase(Locale.US).startsWith("image/")) {
                conn.disconnect()
                sendResponse(out, 502, "Bad Gateway", "text/plain", "Image fetch failed".toByteArray(), null)
                return
            }
            val data = readLimited(conn.inputStream, 5 * 1024 * 1024)
            conn.disconnect()
            if (data == null) {
                sendResponse(out, 413, "Payload Too Large", "text/plain", "Image too large".toByteArray(), null)
                return
            }
            sendResponse(out, 200, "OK", ct, data, "private, max-age=3600")
        } catch (_: Exception) {
            sendResponse(out, 502, "Bad Gateway", "text/plain", "Error".toByteArray(), null)
        }
    }

    private fun extractUsername(rawUser: String, rawUrl: String): String? {
        try {
            val tUrl = rawUrl.trim()
            if (tUrl.isNotEmpty()) {
                val full = if (tUrl.startsWith("http://", true) || tUrl.startsWith("https://", true)) tUrl else "https://" + tUrl
                val u = URL(full)
                if (u.host.lowercase(Locale.US).contains("instagram.com")) {
                    val segs = u.path.split('/').filter { it.isNotEmpty() }
                    val first = (segs.firstOrNull() ?: "").trimStart('@')
                    if (usernameRe.matches(first) && !reservedPaths.contains(first.lowercase(Locale.US))) {
                        return first.lowercase(Locale.US)
                    }
                }
            }
        } catch (_: Exception) {}
        val u = rawUser.trim().trimStart('@')
        return if (usernameRe.matches(u)) u.lowercase(Locale.US) else null
    }

    private fun cleanCookieVal(v: String): String =
        v.trim().replace("\r", "").replace("\n", "").replace(";", "")

    private fun parseSession(raw: String): SessionInfo? {
        val t = raw.trim()
        if (t.isEmpty() || t.length > 32000) return null
        val map = LinkedHashMap<String, String>()

        if (t.startsWith("[") || t.startsWith("{")) {
            try {
                if (t.startsWith("[")) {
                    val arr = JSONArray(t)
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val n = obj.optString("name", "").lowercase(Locale.US).trim()
                        val v = cleanCookieVal(obj.optString("value", ""))
                        if (allowedCookies.contains(n) && v.isNotEmpty()) map[n] = v
                    }
                } else {
                    val obj = JSONObject(t)
                    val n = obj.optString("name", "").lowercase(Locale.US).trim()
                    val v = cleanCookieVal(obj.optString("value", ""))
                    if (allowedCookies.contains(n) && v.isNotEmpty()) map[n] = v
                }
            } catch (_: Exception) {}
        }

        if (!map.containsKey("sessionid")) {
            val one = t.replace(Regex("[\\r\\n]+"), " ").trim()
            if (one.contains("=")) {
                for (part in one.split(";")) {
                    val eq = part.indexOf('=')
                    if (eq <= 0) continue
                    val n = part.substring(0, eq).trim().lowercase(Locale.US)
                    val v = cleanCookieVal(part.substring(eq + 1).trim().trim('"', '\''))
                    if (allowedCookies.contains(n) && v.isNotEmpty()) map[n] = v
                }
            } else {
                val sid = cleanCookieVal(one.trim('"', '\'', ' ', ';'))
                if (sid.length >= 15) map["sessionid"] = sid
            }
        }

        var sid = map["sessionid"] ?: return null
        if (sid.any { it.isWhitespace() }) return null
        if (sid.contains(":") && !sid.contains("%3A", true)) {
            sid = sid.replace(":", "%3A")
            map["sessionid"] = sid
        }
        if (!map.containsKey("ds_user_id")) {
            val p = sid.split(Regex("%3A|%3a|:")).firstOrNull() ?: ""
            if (numIdRe.matches(p)) map["ds_user_id"] = p
        }
        val header = map.entries.joinToString("; ") { it.key + "=" + it.value }
        return SessionInfo(header, map["csrftoken"] ?: "", map["ds_user_id"] ?: "")
    }

    private fun httpGet(urlStr: String, headers: Map<String, String>, timeoutMs: Int): Triple<Int, String, String> {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Accept-Encoding", "identity")
            for ((k, v) in headers) setRequestProperty(k, v)
        }
        return try {
            val code = conn.responseCode
            val ct = conn.contentType ?: ""
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = if (stream != null) {
                val bytes = readLimited(stream, 4 * 1024 * 1024) ?: ByteArray(0)
                String(bytes, StandardCharsets.UTF_8)
            } else ""
            Triple(code, ct, body)
        } finally {
            conn.disconnect()
        }
    }

    private fun decodeHtml(s: String): String {
        var out = s
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(16) ?: return@replace m.value
            String(Character.toChars(cp))
        }
        out = Regex("&#(\\d+);").replace(out) { m ->
            val cp = m.groupValues[1].toIntOrNull(10) ?: return@replace m.value
            String(Character.toChars(cp))
        }
        return out
    }

    private fun getMeta(html: String, prop: String): String {
        val p = Regex.escape(prop)
        val r1 = Regex("<meta[^>]+(?:property|name)=[\"']" + p + "[\"'][^>]+content=[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE)
        val r2 = Regex("<meta[^>]+content=[\"']([^\"']*)[\"'][^>]+(?:property|name)=[\"']" + p + "[\"']", RegexOption.IGNORE_CASE)
        val m = r1.find(html) ?: r2.find(html)
        return if (m != null) decodeHtml(m.groupValues[1].trim()) else ""
    }

    private fun getHtmlTitle(html: String): String {
        val m = Regex("<title[^>]*>([^<]{0,120})</title>", RegexOption.IGNORE_CASE).find(html)
        return if (m != null) decodeHtml(m.groupValues[1]).replace(Regex("\\s+"), " ").trim() else ""
    }

    private fun isDefaultPic(pic: String): Boolean {
        if (pic.isEmpty()) return true
        val low = pic.lowercase(Locale.US)
        return defaultPicMarkers.any { low.contains(it) }
    }

    private fun isGenericAppImage(url: String): Boolean {
        if (url.isEmpty()) return true
        val low = url.lowercase(Locale.US)
        return low.contains("static.cdninstagram.com/rsrc.php") || low.contains("static.xx.fbcdn.net/rsrc.php")
    }

    private fun isHtmlNotFound(html: String): Boolean {
        val low = html.lowercase(Locale.US)
        return low.contains("sorry, this page isn't available") ||
            low.contains("the link you followed may be broken") ||
            low.contains("\"polaris_page_not_found\"") ||
            low.contains("\"httperrorpage\"") ||
            low.contains("\"xdt_api__v1__users__web_profile_info\":null") ||
            low.contains("\"http_status\":404")
    }

    private fun extractOgProfile(html: String, targetUsername: String): OgInfo? {
        val ogTitle = getMeta(html, "og:title")
        val htmlTitle = getHtmlTitle(html)
        val rawImg = getMeta(html, "og:image").ifEmpty { getMeta(html, "twitter:image") }
        val pic = if (isGenericAppImage(rawImg)) "" else rawImg

        val candidates = listOf(ogTitle, htmlTitle).filter { it.isNotEmpty() }
        val r1 = Regex("^(.*?)\\s*\\(@([a-zA-Z0-9._]+)\\)")
        val r2 = Regex("^@?([a-zA-Z0-9._]+)\\s*[•·|\\-—]")

        for (title in candidates) {
            val m1 = r1.find(title)
            if (m1 != null && m1.groupValues[2].lowercase(Locale.US) == targetUsername) {
                return OgInfo(m1.groupValues[1].trim(), pic)
            }
            val m2 = r2.find(title)
            if (m2 != null && m2.groupValues[1].lowercase(Locale.US) == targetUsername) {
                return OgInfo("", pic)
            }
            val cleanT = title.trim().trimStart('@').lowercase(Locale.US)
            if (cleanT == targetUsername && pic.isNotEmpty()) {
                return OgInfo("", pic)
            }
        }
        return null
    }

    private fun decodeJsonInnerString(raw: String): String {
        return try {
            JSONObject("{\"v\":\"" + raw + "\"}").getString("v")
        } catch (_: Exception) {
            raw.replace("\\/", "/")
        }
    }

    private fun extractProfileFromHtmlFlat(html: String, targetUsername: String, viewerId: String): EmbeddedUser? {
        val needle = "\"username\":\"" + targetUsername.lowercase(Locale.US) + "\""
        val lowHtml = html.lowercase(Locale.US)
        var idx = 0
        var tries = 0
        val picR1 = Regex("\"profile_pic_url_hd\":\"((?:[^\"\\\\]|\\\\.)*)\"")
        val picR2 = Regex("\"hd_profile_pic_url_info\":\\{[^}]{0,120}\"url\":\"((?:[^\"\\\\]|\\\\.)*)\"")
        val picR3 = Regex("\"profile_pic_url\":\"((?:[^\"\\\\]|\\\\.)*)\"")
        val nameR = Regex("\"full_name\":\"((?:[^\"\\\\]|\\\\.)*)\"")
        val idR = Regex("\"(?:pk|id|pk_id)\"\\s*:\\s*\"?(\\d{5,20})\"?")

        while (tries < 25) {
            val hit = lowHtml.indexOf(needle, idx)
            if (hit == -1) break
            tries++
            idx = hit + needle.length
            val ws = maxOf(0, hit - 1600)
            val we = minOf(html.length, hit + 2200)
            val chunk = html.substring(ws, we)
            val rel = hit - ws
            val prevU = chunk.lastIndexOf("\"username\":\"", rel - 1)
            val nextU = chunk.indexOf("\"username\":\"", rel + needle.length)
            val scoped = chunk.substring(if (prevU != -1) prevU + 12 else 0, if (nextU != -1) nextU else chunk.length)

            val picM = picR1.find(scoped) ?: picR2.find(scoped) ?: picR3.find(scoped)
            val nameM = nameR.find(scoped)
            val idM = idR.find(scoped)
            val foundId = idM?.groupValues?.get(1)?.takeIf { viewerId.isEmpty() || it != viewerId } ?: ""
            if (picM != null) {
                val pic = decodeJsonInnerString(picM.groupValues[1])
                val fullName = if (nameM != null) decodeJsonInnerString(nameM.groupValues[1]) else ""
                if (pic.startsWith("https://")) {
                    return EmbeddedUser(fullName, pic, null, foundId, targetUsername, 3)
                }
            }
        }
        return null
    }

    private fun extractProfileIdFromHtml(html: String, targetUsername: String, viewerId: String): String {
        if (targetUsername.isNotEmpty()) {
            val needle = "\"username\":\"" + targetUsername.lowercase(Locale.US) + "\""
            val lowHtml = html.lowercase(Locale.US)
            var pos = 0
            var tries = 0
            val idR = Regex("\"(?:pk|id|pk_id)\"\\s*:\\s*\"?(\\d{5,20})\"?")
            while (tries < 25) {
                val hit = lowHtml.indexOf(needle, pos)
                if (hit == -1) break
                tries++
                pos = hit + needle.length
                val ws = maxOf(0, hit - 450)
                val we = minOf(html.length, hit + 450)
                val chunk = html.substring(ws, we)
                val rel = hit - ws
                val prevU = chunk.lastIndexOf("\"username\":\"", rel - 1)
                val nextU = chunk.indexOf("\"username\":\"", rel + needle.length)
                val scoped = chunk.substring(if (prevU != -1) prevU + 12 else 0, if (nextU != -1) nextU else chunk.length)
                val m = idR.find(scoped)
                if (m != null) {
                    val v = m.groupValues[1]
                    if (viewerId.isEmpty() || v != viewerId) return v
                }
            }
        }

        val patterns = listOf(
            Regex("\"pageID\"\\s*:\\s*\"profilePage_(\\d{5,20})\"", RegexOption.IGNORE_CASE),
            Regex("\"page_id\"\\s*:\\s*\"profilePage_(\\d{5,20})\"", RegexOption.IGNORE_CASE),
            Regex("profilePage_(\\d{5,20})"),
            Regex("\"profile_id\"\\s*:\\s*\"(\\d{5,20})\"", RegexOption.IGNORE_CASE)
        )
        for (re in patterns) {
            val m = re.find(html)
            if (m != null) {
                val v = m.groupValues[1]
                if (viewerId.isEmpty() || v != viewerId) return v
            }
        }
        return ""
    }

    private fun formatUserResult(
        fullName: String,
        pic: String,
        source: String,
        explicitAnon: Boolean?,
        resolvedId: String?,
        resolvedUsername: String?
    ): JSONObject {
        val cleanName = fullName.trim()
        val hasPic = if (explicitAnon == true) false else !isDefaultPic(pic)
        val cleanResId = resolvedId?.trim()?.takeIf { numIdRe.matches(it) }
        val detail = when {
            !hasPic && cleanName.isEmpty() -> "تصویر پیش‌فرض (بدون عکس) و بدون نام"
            !hasPic -> "تصویر پیش‌فرض (بدون عکس پروفایل)"
            cleanName.isEmpty() -> "دارای عکس، اما بدون نام ثبت‌شده"
            else -> "دارای عکس پروفایل و نام"
        }
        val obj = JSONObject()
        obj.put("status", "loaded")
        obj.put("source", source)
        obj.put("fullName", cleanName)
        obj.put("hasProfilePic", hasPic)
        obj.put("resolvedId", cleanResId ?: JSONObject.NULL)
        obj.put("resolvedUsername", resolvedUsername?.trim()?.ifEmpty { null } ?: JSONObject.NULL)
        obj.put(
            "avatarProxyUrl",
            if (pic.isNotEmpty()) "/api/proxy-avatar?u=" + URLEncoder.encode(pic, "UTF-8") else JSONObject.NULL
        )
        obj.put("detail", detail)
        return obj
    }

    private fun lookupProfile(username: String, accountId: String, sess: SessionInfo?): JSONObject {
        val encUser = URLEncoder.encode(username, "UTF-8")
        val referer = "https://www.instagram.com/" + encUser + "/"
        val cleanId = accountId.trim().takeIf { numIdRe.matches(it) } ?: ""
        val viewerId = sess?.viewerId ?: ""

        val webHeaders = LinkedHashMap<String, String>()
        webHeaders["User-Agent"] = browserUa
        webHeaders["Accept"] = "*/*"
        webHeaders["Accept-Language"] = "en-US,en;q=0.9"
        webHeaders["x-ig-app-id"] = "936619743392459"
        webHeaders["x-asbd-id"] = "129477"
        webHeaders["x-requested-with"] = "XMLHttpRequest"
        webHeaders["Referer"] = referer
        if (sess != null) {
            webHeaders["Cookie"] = sess.header
            if (sess.csrf.isNotEmpty()) webHeaders["x-csrftoken"] = sess.csrf
        }

        var confirmedNotFound = false
        var lastHtmlTitle = ""
        val diag = ArrayList<String>()

        fun tryTopsearch(): JSONObject? {
            if (sess == null) return null
            return try {
                val h = HashMap(webHeaders)
                h["Referer"] = "https://www.instagram.com/"
                val (code, ct, body) = httpGet(
                    "https://www.instagram.com/api/v1/web/search/topsearch/?context=user&query=" + encUser,
                    h, 9000
                )
                diag.add("ts:" + code)
                if (code in 200..299 && ct.contains("application/json", true)) {
                    val users = JSONObject(body).optJSONArray("users") ?: JSONArray()
                    for (i in 0 until users.length()) {
                        val item = users.optJSONObject(i) ?: continue
                        val u = item.optJSONObject("user") ?: item
                        val un = u.optString("username", "").lowercase(Locale.US)
                        val uid = u.optString("pk", u.optString("id", ""))
                        if (un == username || (cleanId.isNotEmpty() && uid == cleanId)) {
                            lastWorkingSource = "topsearch"
                            val pic = u.optJSONObject("hd_profile_pic_url_info")?.optString("url", "")
                                ?.ifEmpty { null }
                                ?: u.optString("profile_pic_url_hd", "").ifEmpty { null }
                                ?: u.optString("profile_pic_url", "")
                            val anon = if (u.has("has_anonymous_profile_picture")) u.optBoolean("has_anonymous_profile_picture") else null
                            return formatUserResult(u.optString("full_name", ""), pic, "topsearch", anon, uid, u.optString("username", username))
                        }
                    }
                }
                null
            } catch (_: Exception) {
                diag.add("ts:err")
                null
            }
        }

        fun tryPublicHtml(): JSONObject? {
            return try {
                val h = mapOf(
                    "User-Agent" to browserUa,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                    "Accept-Language" to "en-US,en;q=0.9"
                )
                val (code, _, html) = httpGet(referer, h, 9000)
                diag.add("pub:" + code)
                if (code in 200..299) {
                    if (isHtmlNotFound(html)) {
                        confirmedNotFound = true
                    } else {
                        val og = extractOgProfile(html, username)
                        if (og != null) {
                            lastWorkingSource = "public"
                            val rid = extractProfileIdFromHtml(html, username, viewerId)
                            return formatUserResult(og.fullName, og.pic, "public_og", null, rid, username)
                        }
                        val emb = extractProfileFromHtmlFlat(html, username, viewerId)
                        if (emb != null && (emb.pic.isNotEmpty() || emb.fullName.isNotEmpty())) {
                            lastWorkingSource = "public"
                            val rid = emb.id.ifEmpty { extractProfileIdFromHtml(html, username, viewerId) }
                            return formatUserResult(emb.fullName, emb.pic, "public_json", emb.anon, rid, emb.username)
                        }
                        val t = getHtmlTitle(html)
                        if (t.isNotEmpty() && lastHtmlTitle.isEmpty()) lastHtmlTitle = t
                    }
                }
                null
            } catch (_: Exception) {
                diag.add("pub:err")
                null
            }
        }

        fun tryAuthHtml(label: String): JSONObject? {
            if (sess == null) return null
            return try {
                val h = mapOf(
                    "User-Agent" to browserUa,
                    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/webp,*/*;q=0.8",
                    "Accept-Language" to "en-US,en;q=0.9",
                    "Upgrade-Insecure-Requests" to "1",
                    "Cookie" to sess.header
                )
                val (code, _, html) = httpGet(referer, h, 10000)
                diag.add(label + ":" + code)
                if (code in 200..299) {
                    if (isHtmlNotFound(html)) {
                        confirmedNotFound = true
                    } else {
                        val og = extractOgProfile(html, username)
                        if (og != null) {
                            lastWorkingSource = "auth"
                            authEverSucceeded = true
                            val rid = extractProfileIdFromHtml(html, username, viewerId)
                            return formatUserResult(og.fullName, og.pic, "auth_og", null, rid, username)
                        }
                        val emb = extractProfileFromHtmlFlat(html, username, viewerId)
                        if (emb != null && (emb.pic.isNotEmpty() || emb.fullName.isNotEmpty())) {
                            lastWorkingSource = "auth"
                            authEverSucceeded = true
                            val rid = emb.id.ifEmpty { extractProfileIdFromHtml(html, username, viewerId) }
                            return formatUserResult(emb.fullName, emb.pic, "auth_json", emb.anon, rid, emb.username)
                        }
                        val t = getHtmlTitle(html)
                        if (t.isNotEmpty()) lastHtmlTitle = t
                    }
                }
                null
            } catch (_: Exception) {
                diag.add(label + ":err")
                null
            }
        }

        fun tryUserSearch(): JSONObject? {
            if (sess == null) return null
            val urls = listOf(
                "https://www.instagram.com/web/search/topsearch/?query=" + encUser,
                "https://www.instagram.com/api/v1/users/search/?q=" + encUser
            )
            val h = HashMap(webHeaders)
            h["Referer"] = "https://www.instagram.com/"
            for (sUrl in urls) {
                try {
                    val (code, ct, body) = httpGet(sUrl, h, 7000)
                    if (code in 200..299 && ct.contains("application/json", true)) {
                        val list = JSONObject(body).optJSONArray("users") ?: JSONArray()
                        for (i in 0 until list.length()) {
                            val it = list.optJSONObject(i) ?: continue
                            val u = it.optJSONObject("user") ?: it
                            val un = u.optString("username", "").lowercase(Locale.US)
                            val uid = u.optString("pk", u.optString("id", ""))
                            if (un == username || (cleanId.isNotEmpty() && uid == cleanId)) {
                                val pic = u.optJSONObject("hd_profile_pic_url_info")?.optString("url", "")
                                    ?.ifEmpty { null }
                                    ?: u.optString("profile_pic_url_hd", "").ifEmpty { null }
                                    ?: u.optString("profile_pic_url", "")
                                val anon = if (u.has("has_anonymous_profile_picture")) u.optBoolean("has_anonymous_profile_picture") else null
                                return formatUserResult(u.optString("full_name", ""), pic, "search", anon, uid, u.optString("username", username))
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
            return null
        }

        val order = mutableListOf("topsearch", "public", "auth")
        val preferred = lastWorkingSource
        if (preferred.isNotEmpty() && order.remove(preferred)) {
            order.add(0, preferred)
        }
        for (key in order) {
            val res = when (key) {
                "topsearch" -> tryTopsearch()
                "public" -> tryPublicHtml()
                else -> tryAuthHtml("html")
            }
            if (res != null) return res
            if (confirmedNotFound) break
        }

        if (!confirmedNotFound && sess != null && lastHtmlTitle.equals("instagram", true)) {
            tryUserSearch()?.let { return it }
            try { Thread.sleep(850) } catch (_: Exception) {}
            tryAuthHtml("html2")?.let { return it }
        }

        if (!confirmedNotFound && !webProfileDead) {
            val eps = listOf(
                "www" to "https://www.instagram.com/api/v1/users/web_profile_info/?username=" + encUser,
                "i" to "https://i.instagram.com/api/v1/users/web_profile_info/?username=" + encUser
            )
            var both404 = 0
            for ((name, epUrl) in eps) {
                try {
                    val (code, ct, body) = httpGet(epUrl, webHeaders, 8000)
                    diag.add(name + ":" + code)
                    if (code in 200..299 && ct.contains("application/json", true)) {
                        val data = JSONObject(body).optJSONObject("data")
                        if (data != null && data.isNull("user")) {
                            confirmedNotFound = true
                        } else {
                            val u = data?.optJSONObject("user")
                            if (u != null) {
                                val pic = u.optString("profile_pic_url_hd", "").ifEmpty { u.optString("profile_pic_url", "") }
                                val uid = u.optString("id", u.optString("pk", ""))
                                return formatUserResult(u.optString("full_name", ""), pic, name + "_api", null, uid, u.optString("username", username))
                            }
                        }
                    } else if (code == 404) {
                        if (ct.contains("application/json", true)) {
                            val j = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
                            val msg = j.optString("message", "").lowercase(Locale.US)
                            if (j.optJSONObject("data")?.isNull("user") == true || msg.contains("not found")) {
                                confirmedNotFound = true
                            }
                        } else {
                            both404++
                        }
                    }
                } catch (_: Exception) {
                    diag.add(name + ":err")
                }
            }
            if (both404 == 2 && authEverSucceeded) webProfileDead = true
        }

        val titleNote = if (lastHtmlTitle.isNotEmpty()) " | title: \"" + lastHtmlTitle.take(60) + "\"" else ""
        val debugStr = diag.joinToString(" / ") + titleNote

        if (confirmedNotFound) {
            return JSONObject().put("status", "not_found").put("fullName", "").put("detail", "حساب حذف یا تغییر آیدی داده").put("debug", debugStr)
        }
        if (diag.isNotEmpty() && diag.all { it.endsWith(":err") }) {
            return JSONObject().put("status", "error").put("fullName", "").put("detail", "خطای اتصال اینترنت / VPN گوشی").put("debug", debugStr)
        }
        if (authEverSucceeded && lastHtmlTitle.equals("instagram", true)) {
            return JSONObject().put("status", "not_found").put("fullName", "").put("detail", "احتمالاً حذف/تغییر آیدی (روی لینک چک کنید)").put("debug", debugStr)
        }
        return JSONObject().put("status", "blocked").put("fullName", "").put("detail", "دریافت نشد (" + debugStr + ")").put("debug", debugStr)
    }

    private fun readLineAscii(input: InputStream): String? {
        val baos = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (baos.size() == 0) null else baos.toString("UTF-8")
            if (b == '\n'.code) {
                val arr = baos.toByteArray()
                val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                return String(arr, 0, len, StandardCharsets.UTF_8)
            }
            baos.write(b)
            prev = b
            if (baos.size() > 16384) return baos.toString("UTF-8")
        }
    }

    private fun readExact(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val r = input.read(buf, offset, length - offset)
            if (r == -1) break
            offset += r
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    private fun readLimited(input: InputStream, maxBytes: Int): ByteArray? {
        val baos = ByteArrayOutputStream()
        val tmp = ByteArray(8192)
        var total = 0
        while (true) {
            val r = input.read(tmp)
            if (r == -1) break
            total += r
            if (total > maxBytes) return null
            baos.write(tmp, 0, r)
        }
        return baos.toByteArray()
    }

    private fun getQueryParam(query: String, key: String): String? {
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val k = pair.substring(0, eq)
            if (k == key) {
                return URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
            }
        }
        return null
    }

    private fun sendJson(out: OutputStream, obj: JSONObject) {
        val bytes = obj.toString().toByteArray(StandardCharsets.UTF_8)
        sendResponse(out, 200, "OK", "application/json; charset=utf-8", bytes, "no-store")
    }

    private fun sendResponse(
        out: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray,
        cacheControl: String?
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        sb.append("Content-Type: ").append(contentType).append("\r\n")
        sb.append("Content-Length: ").append(body.size).append("\r\n")
        if (cacheControl != null) sb.append("Cache-Control: ").append(cacheControl).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(StandardCharsets.US_ASCII))
        out.write(body)
        out.flush()
    }
}
