package com.github.andreyasadchy.xtra.ui.login

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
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
import com.github.andreyasadchy.xtra.ui.tv.TvColors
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
 * Captures Kick's `session_token` cookie after WebView authentication, verifies the user via
 * `https://kick.com/api/v1/user`, and stores credentials strictly under `kick_*` keys in `tokenPrefs()`.
 * Never modifies Twitch tokens or accounts.
 */
class KickLoginActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private var pollJob: Job? = null
    private var checkingSession = false
    private var statusMessage by mutableStateOf<String?>(null)
    private var currentUsername by mutableStateOf<String?>(null)
    private var showingWebView by mutableStateOf(false)

    override fun attachBaseContext(newBase: android.content.Context) {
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
        stopWebView()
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
            settings.databaseEnabled = true
            settings.userAgentString = KickHttpClient.USER_AGENT
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    checkForKickSessionCookie()
                }

                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return false
                }
            }
        }
        container.addView(wv)
        setContentView(container)
        webView = wv
        wv.loadUrl("https://kick.com/")

        pollJob = lifecycleScope.launch {
            while (isActive && showingWebView) {
                delay(1_500L)
                checkForKickSessionCookie()
            }
        }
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
                // Persist temporary session so KickHttpClient can verify it against /api/v1/user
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
            .padding(horizontal = 56.dp, vertical = 28.dp)
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    painter = painterResource(R.drawable.ic_platform_kick),
                    contentDescription = null,
                    tint = ComposeColor.Unspecified,
                    modifier = Modifier.size(34.dp),
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.kick_account_title),
                        fontSize = 28.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = ComposeColor.White,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (username != null) stringResource(R.string.tv_login_status_user, username)
                        else stringResource(R.string.tv_login_status_none),
                        fontSize = 16.sp,
                        color = ComposeColor(0xFFB8C0CC),
                    )
                    if (!statusMessage.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(statusMessage, fontSize = 15.sp, color = ComposeColor(0xFF53FC18))
                    }
                }
                Spacer(Modifier.width(24.dp))
                if (username != null) {
                    ButtonRow(stringResource(R.string.log_out), Modifier.width(200.dp), onClick = onLogout)
                    Spacer(Modifier.width(12.dp))
                }
                ButtonRow(
                    stringResource(R.string.tv_login_done_button),
                    Modifier.width(180.dp).focusRequester(doneRequester),
                    onClick = onDone,
                )
            }
            Spacer(Modifier.height(28.dp))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(TvColors.item)
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.kick_login_web_title),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ComposeColor.White,
                )
                Text(
                    stringResource(R.string.kick_login_web_description),
                    fontSize = 16.sp,
                    color = ComposeColor(0xFFD0D6E0),
                )
                Spacer(Modifier.height(6.dp))
                ButtonRow(
                    stringResource(R.string.kick_login_web_button),
                    Modifier.width(300.dp).focusRequester(loginRequester),
                    onClick = onOpenWebView,
                )
            }
        }
    }
}
