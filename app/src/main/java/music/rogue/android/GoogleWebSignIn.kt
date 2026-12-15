package music.rogue.android

import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceError
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

private val googleSignInUrl = Uri.parse("https://accounts.google.com/ServiceLogin").buildUpon()
    .appendQueryParameter("service", "youtube")
    .appendQueryParameter("continue", "$YOUTUBE_MUSIC_ORIGIN/")
    .build().toString()

private val allowedHosts = setOf(
    "accounts.google.com", "accounts.youtube.com", "consent.google.com", "consent.youtube.com",
    "music.youtube.com", "myaccount.google.com", "support.google.com", "www.google.com", "www.youtube.com",
)

@Composable
fun GoogleWebSignIn(status: AccountState, checkSession: () -> Unit, close: () -> Unit) {
    var navigationError by remember { mutableStateOf<String?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val verify by rememberUpdatedState(checkSession)
    val currentStatus by rememberUpdatedState(status)
    // Google can complete a challenge without finishing another WebView navigation.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (!currentStatus.connected) {
                verify()
                delay(if (currentStatus.message == null) 1200L else 8000L)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = close) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close sign-in")
            }
            Text("Sign in with Google", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (status.message != null) {
                TextButton(onClick = checkSession, enabled = !status.connecting) { Text("Retry") }
            }
        }
        if (status.connecting) LinearProgressIndicator(Modifier.fillMaxWidth())
        (navigationError ?: status.message)?.let {
            Text(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.error)
        }
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (!request.isForMainFrame) return false
                            val allowed = request.url.scheme == "https" && request.url.host in allowedHosts
                            if (!allowed) {
                                navigationError = if (request.url.scheme != "https") {
                                    "If the Google prompt doesn't appear, choose Try another way."
                                } else {
                                    "This link opens outside the YouTube Music sign-in flow."
                                }
                            }
                            return !allowed
                        }

                        override fun onPageFinished(view: WebView, url: String) {
                            navigationError = null
                        }

                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                            if (request.isForMainFrame) navigationError = "Couldn't open Google sign-in. Go back and try again."
                        }
                    }
                    loadUrl(googleSignInUrl)
                }
            },
            onRelease = { view ->
                view.stopLoading()
                view.destroy()
            },
        )
    }
}
