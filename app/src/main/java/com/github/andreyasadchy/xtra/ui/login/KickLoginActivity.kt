package com.github.andreyasadchy.xtra.ui.login

import android.annotation.SuppressLint
import android.content.Context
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
import com.github.andreyasadchy.xtra.ui.view.TvUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Isolated Kick login activity supporting both Mobile and Android TV.
 *
 * - Opens Kick's direct login page (`https://kick.com/login`) with JS fallback to open the login modal.
 * - Clears any stale `.kick.com` WebView cookies before opening the login screen when signed out so
 *   logging out and logging back in always prompts for credentials (without touching Twitch cookies).
 * - On Android TV: equips the WebView with a virtual D-pad cursor for effortless remote navigation.
 */
class KickLoginActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private var cursorOverlay: TvCursorOverlayView? = null
    private var pollJob: Job? = null

    private var checkingSession = false
    private var statusMessage by mutableStateOf<String?>(null)
    private var currentUsername by mutableStateOf<String?>(null)
    private var showingWebView by mutableStateOf(false)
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

        val auth = (application as XtraApp).xtraModule.kickAuthManager
        if (!auth.isLoggedIn(this)) {
            auth.clearKickWebCookies()
        }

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
            delay(2_000L)
            while (isActive && showingWebView) {
                checkForKickSessionCookie()
                delay(1_500L)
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

        checkingSession = true
        lifecycleScope.launch {
            try {
                val module = (application as XtraApp).xtraModule
                module.kickAuthManager.saveSession(
                    context = this@KickLoginActivity,
                    accessToken = token,
                    cookies = cookies,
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
                        cookies = cookies,
                        userId = user.userId,
                        username = user.username,
                        avatarUrl = user.avatarUrl,
                    )
                    currentUsername = user.username
                    statusMessage = getString(R.string.kick_login_success, user.username)
                    setResult(RESULT_OK)
                    Toast.makeText(
                        this@KickLoginActivity,
                        getString(R.string.kick_login_success, user.username),
                        Toast.LENGTH_SHORT,
                    ).show()
                    if (TvUi.isTv(this@KickLoginActivity)) {
                        showTvScreen()
                    } else {
                        finish()
                    }
                } else {
                    module.kickAuthManager.logout(this@KickLoginActivity)
                }
            } finally {
                checkingSession = false
            }
        }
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
        stopWebView()
        super.onDestroy()
    }
}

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
        Column(
            modifier = Modifier
                .width(560.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(ComposeColor(0xFF16191D))
                .border(1.dp, ComposeColor(0x3353FC18), RoundedCornerShape(20.dp))
                .padding(32.dp),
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
    }
}
