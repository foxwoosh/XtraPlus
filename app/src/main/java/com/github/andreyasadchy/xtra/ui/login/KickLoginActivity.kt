package com.github.andreyasadchy.xtra.ui.login

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.XtraApp
import com.github.andreyasadchy.xtra.kick.KickAuthManager
import com.github.andreyasadchy.xtra.kick.KickHttpClient
import com.github.andreyasadchy.xtra.ui.tv.ButtonRow
import com.github.andreyasadchy.xtra.ui.tv.QrCode
import com.github.andreyasadchy.xtra.ui.tv.TvColors
import com.github.andreyasadchy.xtra.ui.view.TvUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * Isolated Kick login activity supporting both Mobile and Android TV.
 *
 * - Opens Kick's direct login page (`https://kick.com/login`) with JS fallback to open the login modal.
 * - On Android TV: offers both a local Wi-Fi QR Code companion page (phone login assistant) AND a direct
 *   on-TV login WebView equipped with a virtual D-pad mouse cursor so remote navigation is effortless.
 * - Stores credentials strictly under `kick_*` keys in `tokenPrefs()`. Never touches Twitch tokens/accounts.
 */
class KickLoginActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private var cursorOverlay: TvCursorOverlayView? = null
    private var pollJob: Job? = null
    private var qrServerJob: Job? = null
    private var qrServerSocket: ServerSocket? = null

    private var checkingSession = false
    private var statusMessage by mutableStateOf<String?>(null)
    private var currentUsername by mutableStateOf<String?>(null)
    private var showingWebView by mutableStateOf(false)
    private var qrUrl by mutableStateOf<String?>(null)
    private var qrBitmap by mutableStateOf<Bitmap?>(null)
    private var triggeredModalOnce = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(TvUi.wrapTvContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val auth = (application as XtraApp).xtraModule.kickAuthManager
        auth.refreshState(this)
        currentUsername = auth.getUsername(this)

        if (TvUi.isTv(this)) {
            startQrCompanionServer()
            showTvScreen()
        } else {
            openKickWebView()
        }
    }

    private fun showTvScreen() {
        showingWebView = false
        stopWebView()
        setContent {
            TvKickLoginScreen(
                username = currentUsername,
                statusMessage = statusMessage,
                qrUrl = qrUrl,
                qrBitmap = qrBitmap,
                onOpenWebView = { openKickWebView() },
                onLogout = {
                    val auth = (application as XtraApp).xtraModule.kickAuthManager
                    auth.logout(this@KickLoginActivity)
                    currentUsername = null
                    statusMessage = getString(R.string.kick_logged_out)
                    setResult(RESULT_OK)
                },
                onDone = { finish() },
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openKickWebView() {
        showingWebView = true
        triggeredModalOnce = false
        stopWebView()
        val isTvDevice = TvUi.isTv(this)
        val container = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B0E0F"))
        }
        val wv = WebView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.parseColor("#0B0E0F"))
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.userAgentString = KickHttpClient.USER_AGENT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    checkForKickSessionCookie()
                    // If Kick redirected /login back to /, automatically click the Log In button so the login modal opens directly.
                    if (!triggeredModalOnce && view != null && url != null && url.contains("kick.com", ignoreCase = true)) {
                        triggeredModalOnce = true
                        view.postDelayed({
                            view.evaluateJavascript(
                                """
                                (function(){
                                  var input = document.querySelector('input[type="email"], input[name="emailOrUsername"], input[type="password"]');
                                  if (input) { input.focus(); return; }
                                  var btns = Array.from(document.querySelectorAll('button, a'));
                                  var loginBtn = btns.find(function(el){
                                    var t = (el.textContent || '').trim().toLowerCase();
                                    return t === 'log in' || t === 'login' || t === 'se connecter' || t === 'connexion';
                                  });
                                  if (loginBtn) loginBtn.click();
                                })();
                                """.trimIndent(),
                                null,
                            )
                        }, 900L)
                    }
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return false
                }
            }
        }
        container.addView(wv)

        if (isTvDevice) {
            val overlay = TvCursorOverlayView(this).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
            container.addView(overlay)
            cursorOverlay = overlay
        }

        setContentView(container)
        webView = wv
        wv.loadUrl("https://kick.com/login")

        pollJob = lifecycleScope.launch {
            while (isActive && showingWebView) {
                delay(1_500L)
                checkForKickSessionCookie()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (showingWebView && TvUi.isTv(this)) {
            val wv = webView
            val overlay = cursorOverlay
            if (wv != null && overlay != null) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK -> {
                        if (event.action == KeyEvent.ACTION_UP) {
                            showTvScreen()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            val step = if (event.repeatCount > 6) 44f else 26f
                            val dx = when (event.keyCode) {
                                KeyEvent.KEYCODE_DPAD_LEFT -> -step
                                KeyEvent.KEYCODE_DPAD_RIGHT -> step
                                else -> 0f
                            }
                            val dy = when (event.keyCode) {
                                KeyEvent.KEYCODE_DPAD_UP -> -step
                                KeyEvent.KEYCODE_DPAD_DOWN -> step
                                else -> 0f
                            }
                            val edgeScroll = overlay.moveBy(dx, dy)
                            if (edgeScroll != 0) {
                                wv.scrollBy(0, edgeScroll)
                            }
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER -> {
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            dispatchWebViewTap(wv, overlay.cursorX, overlay.cursorY)
                        }
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun dispatchWebViewTap(wv: WebView, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(now, now + 50L, MotionEvent.ACTION_UP, x, y, 0)
        wv.dispatchTouchEvent(down)
        wv.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private fun checkForKickSessionCookie() {
        if (checkingSession) return
        val cm = CookieManager.getInstance()
        val cookies = listOfNotNull(
            cm.getCookie("https://kick.com"),
            cm.getCookie("https://web.kick.com"),
        ).filter { it.isNotBlank() }.joinToString("; ")
        val token = KickAuthManager.extractSessionTokenFromCookies(cookies) ?: return
        verifyAndSaveKickToken(token, cookies)
    }

    private suspend fun verifyAndSaveKickTokenSync(token: String, cookies: String?): String? {
        val module = (application as XtraApp).xtraModule
        val normalizedCookies = cookies?.takeIf { it.isNotBlank() } ?: "session_token=$token"
        module.kickAuthManager.saveSession(
            context = this@KickLoginActivity,
            accessToken = token,
            cookies = normalizedCookies,
            userId = null,
            username = "",
            avatarUrl = null,
        )
        val user = withContext(Dispatchers.IO) {
            runCatching { module.kickRepository.getAuthenticatedUser() }.getOrNull()
        }
        if (user != null && user.username.isNotBlank()) {
            module.kickAuthManager.saveSession(
                context = this@KickLoginActivity,
                accessToken = token,
                cookies = normalizedCookies,
                userId = user.userId,
                username = user.username,
                avatarUrl = user.avatarUrl,
            )
            withContext(Dispatchers.Main) {
                currentUsername = user.username
                statusMessage = getString(R.string.kick_login_success, user.username)
                setResult(RESULT_OK)
                Toast.makeText(
                    this@KickLoginActivity,
                    getString(R.string.kick_login_success, user.username),
                    Toast.LENGTH_SHORT,
                ).show()
                if (TvUi.isTv(this@KickLoginActivity)) {
                    if (showingWebView) showTvScreen()
                } else {
                    finish()
                }
            }
            return user.username
        } else {
            module.kickAuthManager.logout(this@KickLoginActivity)
            return null
        }
    }

    private fun verifyAndSaveKickToken(token: String, cookies: String?) {
        if (checkingSession) return
        checkingSession = true
        lifecycleScope.launch {
            try {
                verifyAndSaveKickTokenSync(token, cookies)
            } finally {
                checkingSession = false
            }
        }
    }

    // -------------------------------------------------------------------------
    // Local Wi-Fi QR Companion Server (Android TV)
    // -------------------------------------------------------------------------

    private fun startQrCompanionServer() {
        stopQrCompanionServer()
        qrServerJob = lifecycleScope.launch(Dispatchers.IO) {
            val ip = findLocalIpAddress() ?: return@launch
            val server = runCatching { ServerSocket(0) }.getOrNull() ?: return@launch
            qrServerSocket = server
            val url = "http://$ip:${server.localPort}/"
            val bmp = runCatching { QrCode.encode(url, 440) }.getOrNull()
            withContext(Dispatchers.Main) {
                qrUrl = url
                qrBitmap = bmp
            }
            while (isActive && !server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) {
                    handleCompanionClient(client)
                }
            }
        }
    }

    private suspend fun handleCompanionClient(socket: Socket) {
        try {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val reqLine = readAsciiLine(input) ?: return
            val parts = reqLine.split(' ')
            val method = parts.getOrNull(0).orEmpty()
            var contentLength = 0
            while (true) {
                val line = readAsciiLine(input) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }

            if (method.equals("POST", ignoreCase = true) && contentLength in 1..16_384) {
                val bodyBytes = ByteArray(contentLength)
                var readTotal = 0
                while (readTotal < contentLength) {
                    val n = input.read(bodyBytes, readTotal, contentLength - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                val body = String(bodyBytes, 0, readTotal, StandardCharsets.UTF_8)
                val rawToken = parseFormField(body, "token")?.trim().orEmpty()
                val extracted = KickAuthManager.extractSessionTokenFromCookies(rawToken)
                    ?: rawToken.takeIf { it.isNotBlank() }

                val connectedUser = if (!extracted.isNullOrBlank()) {
                    val cookieHeader = if (rawToken.contains("session_token=")) rawToken else "session_token=$extracted"
                    verifyAndSaveKickTokenSync(extracted, cookieHeader)
                } else null

                if (!connectedUser.isNullOrBlank()) {
                    writeHtml(output, 200, companionHtml(successUser = connectedUser, error = false))
                } else {
                    writeHtml(output, 200, companionHtml(successUser = null, error = true))
                }
            } else {
                writeHtml(output, 200, companionHtml(successUser = currentUsername, error = false))
            }
        } catch (_: Exception) {
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun companionHtml(successUser: String?, error: Boolean): String {
        val statusBanner = when {
            !successUser.isNullOrBlank() -> """<div class="ok">Connected on TV as <b>${escapeHtml(successUser)}</b>!</div>"""
            error -> """<div class="err">Invalid or expired Kick session token. Please check and try again.</div>"""
            else -> ""
        }
        return """
            <!doctype html>
            <html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
            <title>XtraPlus — Kick TV Login</title>
            <style>
              body{margin:0;padding:24px;font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;background:#0b0e0f;color:#fff;}
              .card{max-width:440px;margin:0 auto;background:#161b1e;border:1px solid #2b3438;border-radius:16px;padding:22px;}
              h1{font-size:20px;margin:0 0 8px;color:#53fc18;}
              p{font-size:14px;color:#b8c0c4;line-height:1.45;}
              a.btn,button{display:block;width:100%;box-sizing:border-box;text-align:center;padding:13px 16px;border-radius:10px;border:0;font-weight:700;font-size:15px;cursor:pointer;text-decoration:none;}
              a.btn{background:#232b2f;color:#fff;margin:12px 0;}
              button{background:#53fc18;color:#081004;margin-top:12px;}
              textarea{width:100%;box-sizing:border-box;min-height:84px;background:#0b0e0f;color:#fff;border:1px solid #354147;border-radius:10px;padding:10px;font-size:13px;}
              .ok{background:#123318;border:1px solid #53fc18;color:#a9ff8c;padding:12px;border-radius:10px;margin-bottom:14px;font-size:14px;}
              .err{background:#3a1518;border:1px solid #ff5c6c;color:#ffb4bc;padding:12px;border-radius:10px;margin-bottom:14px;font-size:14px;}
            </style></head>
            <body><div class="card">
              <h1>XtraPlus — Kick TV Login</h1>
              $statusBanner
              <p>1. Sign in to Kick on your phone:<br>
              <a class="btn" href="https://kick.com/login" target="_blank" rel="noopener">Open kick.com/login</a></p>
              <p>2. Paste your Kick <b>session_token</b> cookie below and tap Connect TV:</p>
              <form method="POST" action="/">
                <textarea name="token" placeholder="Paste session_token or Cookie header..." required></textarea>
                <button type="submit">Connect TV</button>
              </form>
            </div></body></html>
        """.trimIndent()
    }

    private fun writeHtml(output: OutputStream, status: Int, html: String) {
        val bytes = html.toByteArray(StandardCharsets.UTF_8)
        val header = "HTTP/1.1 $status OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
        }
    }

    private fun parseFormField(body: String, key: String): String? {
        for (pair in body.split('&')) {
            val k = pair.substringBefore('=')
            if (k == key) {
                val v = pair.substringAfter('=', "")
                return runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
            }
        }
        return null
    }

    private fun escapeHtml(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun findLocalIpAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
            ?.hostAddress
    }.getOrNull()

    private fun stopQrCompanionServer() {
        qrServerJob?.cancel()
        qrServerJob = null
        runCatching { qrServerSocket?.close() }
        qrServerSocket = null
    }

    private fun stopWebView() {
        pollJob?.cancel()
        pollJob = null
        cursorOverlay = null
        webView?.let { wv ->
            wv.stopLoading()
            wv.destroy()
        }
        webView = null
    }

    override fun onDestroy() {
        stopQrCompanionServer()
        stopWebView()
        super.onDestroy()
    }
}

/**
 * Lightweight virtual D-pad cursor overlay drawn over the Kick login WebView on Android TV.
 * Arrows move the green-ring pointer smoothly; pressing OK taps the exact underlying WebView coordinates.
 */
private class TvCursorOverlayView(context: Context) : View(context) {
    var cursorX: Float = 0f
        private set
    var cursorY: Float = 0f
        private set
    private var initialized = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(230, 83, 252, 24)
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * resources.displayMetrics.density
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeWidth = 6f * resources.displayMetrics.density
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initialized && w > 0 && h > 0) {
            initialized = true
            cursorX = w * 0.5f
            cursorY = h * 0.45f
        }
    }

    fun moveBy(dx: Float, dy: Float): Int {
        if (width <= 0 || height <= 0) return 0
        val margin = 12f * resources.displayMetrics.density
        val nextX = (cursorX + dx).coerceIn(margin, width - margin)
        val nextY = (cursorY + dy).coerceIn(margin, height - margin)
        var scrollY = 0
        if (dy < 0 && cursorY <= margin * 2.5f) scrollY = -72
        if (dy > 0 && cursorY >= height - margin * 2.5f) scrollY = 72
        cursorX = nextX
        cursorY = nextY
        invalidate()
        return scrollY
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!initialized) return
        val r = 10f * resources.displayMetrics.density
        canvas.drawCircle(cursorX, cursorY, r + 1.5f, shadowPaint)
        canvas.drawCircle(cursorX, cursorY, r, fillPaint)
        canvas.drawCircle(cursorX, cursorY, r, strokePaint)
    }
}

@Composable
private fun TvKickLoginScreen(
    username: String?,
    statusMessage: String?,
    qrUrl: String?,
    qrBitmap: Bitmap?,
    onOpenWebView: () -> Unit,
    onLogout: () -> Unit,
    onDone: () -> Unit,
) {
    val loginRequester = remember { FocusRequester() }
    val doneRequester = remember { FocusRequester() }
    LaunchedEffect(username) {
        runCatching { (if (username == null) loginRequester else doneRequester).requestFocus() }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(ComposeColor(0xFF0B0E0F))
            .padding(44.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .width(860.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(ComposeColor(0xFF16191D))
                .border(1.dp, ComposeColor(0x3353FC18), RoundedCornerShape(20.dp))
                .padding(32.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Kick branding + actions
            Column(
                modifier = Modifier.weight(1.15f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painter = painterResource(R.drawable.ic_platform_kick),
                        contentDescription = "Kick",
                        tint = ComposeColor.Unspecified,
                        modifier = Modifier.size(30.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.kick_account_title),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = ComposeColor.White,
                    )
                }

                Text(
                    text = if (!username.isNullOrBlank()) {
                        stringResource(R.string.kick_account_summary_signed_in, username)
                    } else {
                        stringResource(R.string.kick_login_web_description)
                    },
                    fontSize = 14.5.sp,
                    color = ComposeColor(0xFFB8BDC4),
                    lineHeight = 21.sp,
                )

                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ComposeColor(0xFF53FC18),
                    )
                }

                Spacer(Modifier.height(4.dp))

                ButtonRow(
                    label = stringResource(R.string.kick_login_web_button),
                    icon = R.drawable.ic_platform_kick,
                    modifier = Modifier.fillMaxWidth().focusRequester(loginRequester),
                    onClick = onOpenWebView,
                )

                if (!username.isNullOrBlank()) {
                    ButtonRow(
                        label = stringResource(R.string.log_out),
                        icon = R.drawable.tv_ic_close,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onLogout,
                    )
                }

                ButtonRow(
                    label = stringResource(R.string.tv_close_playback),
                    icon = R.drawable.tv_ic_close,
                    modifier = Modifier.fillMaxWidth().focusRequester(doneRequester),
                    onClick = onDone,
                )
            }

            // Right: QR Code companion card for phone login
            if (qrBitmap != null && !qrUrl.isNullOrBlank()) {
                Column(
                    modifier = Modifier
                        .width(270.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(ComposeColor(0xFF101316))
                        .border(1.dp, ComposeColor(0x26FFFFFF), RoundedCornerShape(16.dp))
                        .padding(18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.kick_login_qr_title),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = ComposeColor(0xFF53FC18),
                        textAlign = TextAlign.Center,
                    )
                    Box(
                        modifier = Modifier
                            .size(180.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(ComposeColor.White)
                            .padding(8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "QR Code",
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Text(
                        text = qrUrl,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ComposeColor.White,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.kick_login_qr_hint),
                        fontSize = 12.sp,
                        color = ComposeColor(0xFF9EA5AD),
                        textAlign = TextAlign.Center,
                        lineHeight = 16.sp,
                    )
                }
            }
        }
    }
}
