package music.rogue.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import androidx.compose.runtime.*

private const val REPO = "MrCrafter32/rogue-music"
private const val WORK = "stable-updates"
private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.MINUTES).build()
private val updateLock = Mutex()
private val Context.prefs get() = getSharedPreferences(WORK, Context.MODE_PRIVATE)

internal enum class DownloadMode(val label: String) {
    ASK("Ask first"), WIFI("Wi-Fi only"), ANY("Any connection")
}

private fun Context.mode() = DownloadMode.entries.firstOrNull {
    it.name == prefs.getString("mode", null)
} ?: DownloadMode.ASK

private fun Context.canDownload() = when (mode()) {
    DownloadMode.ASK -> false
    DownloadMode.ANY -> true
    DownloadMode.WIFI -> {
        val network = getSystemService(ConnectivityManager::class.java)
        network.getNetworkCapabilities(network.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }
}

internal data class Release(val version: String, val notes: String, val hash: String, val size: Long) {
    val url get() = "https://github.com/$REPO/releases/download/v$version/Rogue-Music-v$version.apk"
}

private fun versionParts(name: String): List<Int> {
    require(Regex("[0-9]+[.][0-9]+[.][0-9]+").matches(name))
    return name.split('.').map(String::toInt)
}

internal fun parseRelease(data: JSONObject, installed: String): Release? {
    if (data.getBoolean("draft") || data.getBoolean("prerelease")) return null
    val tag = data.getString("tag_name")
    val version = tag.removePrefix("v")
    val parts = versionParts(version)
    val current = versionParts(installed)
    val different = parts.indices.firstOrNull { parts[it] != current[it] } ?: return null
    if (parts[different] < current[different]) return null
    val assets = data.getJSONArray("assets")
    val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
        .single { it.getString("name") == "Rogue-Music-v$version.apk" }
    val digest = apk.getString("digest")
    require(Regex("sha256:[a-f0-9]{64}").matches(digest))
    val notes = data.optString("body").substringBefore("### APK SHA-256")
        .replace(Regex("(?m)^#+ +"), "").replace("**", "").trim()
    return Release(version, notes, digest.substringAfter(':'), apk.getLong("size")).also {
        require(it.url == apk.getString("browser_download_url") && it.size > 0)
    }
}

private fun Context.latest(installed: String): Release? {
    val request = Request.Builder().url("https://api.github.com/repos/$REPO/releases/latest")
        .header("User-Agent", "Rogue-Music/$installed").build()
    val response = try {
        client.newCall(request).execute().use {
            if (!it.isSuccessful) throw IOException("GitHub returned ${it.code}")
            it.body!!.string()
        }
    } catch (error: IOException) {
        val cached = prefs.getString("pending", null) ?: throw error
        return parseRelease(JSONObject(cached), installed) ?: throw error
    }
    val release = parseRelease(JSONObject(response), installed)
    prefs.edit().putString("pending", response.takeIf { release != null }).apply()
    return release
}

private fun Context.apk(release: Release) = File(cacheDir, "updates/${release.hash}.apk")

@Suppress("DEPRECATION")
private fun Context.verify(file: File, release: Release) {
    require(file.length() == release.size)
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val bytes = ByteArray(65536)
        while (true) {
            val n = input.read(bytes)
            if (n < 0) break
            digest.update(bytes, 0, n)
        }
    }
    require(digest.digest().joinToString("") { "%02x".format(it) } == release.hash)
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    fun PackageInfo.signers() = if (Build.VERSION.SDK_INT >= 28) signingInfo!!.apkContentsSigners.toSet()
        else signatures!!.toSet()
    val current = packageManager.getPackageInfo(packageName, flags)
    val candidate = requireNotNull(packageManager.getPackageArchiveInfo(file.path, flags))
    require(candidate.packageName == packageName && candidate.versionName == release.version)
    require(PackageInfoCompat.getLongVersionCode(candidate) > PackageInfoCompat.getLongVersionCode(current))
    require(candidate.signers().isNotEmpty() && candidate.signers() == current.signers())
}

private suspend fun Context.fetch(release: Release, automatic: Boolean, progress: (Float) -> Unit = {}) {
    val target = apk(release)
    if (target.isFile) {
        try {
            verify(target, release)
            return
        } catch (_: Exception) {
            target.delete()
        }
    }
    val directory = target.parentFile!!
    directory.mkdirs()
    val temp = File(directory, "pending.apk")
    try {
        val request = Request.Builder().url(release.url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException()
            response.body!!.byteStream().use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(65536)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (automatic && !canDownload()) return
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= release.size)
                        output.write(buffer, 0, count)
                        progress(total.toFloat() / release.size)
                    }
                }
            }
        }
        verify(temp, release)
        check(temp.renameTo(target))
    } finally {
        temp.delete()
    }
}

private fun Context.installedVersion() = packageManager.getPackageInfo(packageName, 0).versionName!!

class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        try {
            updateLock.withLock {
                if (app.canDownload()) app.latest(app.installedVersion())?.let { app.fetch(it, true) }
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            Result.retry()
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

internal class Updates(private val app: Application) : AndroidViewModel(app) {
    val installed = app.installedVersion()
    var mode by mutableStateOf(app.mode())
        private set
    var release by mutableStateOf<Release?>(null)
        private set
    var visible by mutableStateOf(false)
    var ready by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var status by mutableStateOf<String?>(null)
        private set
    private var awaitingPermission = false

    fun choose(value: DownloadMode) {
        app.prefs.edit().putString("mode", value.name).apply()
        mode = value
        val manager = WorkManager.getInstance(app)
        if (value == DownloadMode.ASK) {
            manager.cancelUniqueWork(WORK)
        } else {
            val network = if (value == DownloadMode.WIFI) NetworkType.UNMETERED else NetworkType.CONNECTED
            val task = PeriodicWorkRequestBuilder<UpdateWorker>(12, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(network).build()).build()
            manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, task)
        }
    }

    fun checkLatest() {
        if (busy || awaitingPermission) return
        busy = true
        status = null
        progress = 0f
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    updateLock.withLock {
                        val latest = app.latest(installed)
                        app.cacheDir.resolve("updates").listFiles()?.filter { latest == null || it != app.apk(latest) }
                            ?.forEach { it.delete() }
                        val download = latest != null && app.canDownload()
                        withContext(Dispatchers.Main) {
                            release = latest
                            ready = false
                            visible = latest != null && !download
                            if (latest == null) status = "Up to date"
                        }
                        if (latest != null) {
                            if (download || app.apk(latest).isFile) {
                                app.fetch(latest, true) { progress = it }
                            }
                            ready = app.apk(latest).isFile
                            visible = true
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = if (release == null) "Couldn’t check for updates." else "Update unavailable. Try again."
                visible = release != null
            } finally {
                busy = false
            }
        }
    }

    fun resume(context: Context) {
        if (!awaitingPermission) return
        awaitingPermission = false
        if (Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()) {
            installOrDownload(context)
        } else status = "Allow installs from Rogue to install the update."
    }

    fun installOrDownload(context: Context) {
        val update = release ?: return
        if (busy) return
        val install = ready
        busy = true
        progress = 0f
        status = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    updateLock.withLock {
                        if (install) {
                            app.verify(app.apk(update), update)
                        } else {
                            app.fetch(update, false) { progress = it }
                        }
                    }
                }
                ready = true
                if (!install || !visible) return@launch
                if (Build.VERSION.SDK_INT >= 26 && !app.packageManager.canRequestPackageInstalls()) {
                    awaitingPermission = true
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
                } else {
                    val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", app.apk(update))
                    context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                awaitingPermission = false
                ready = false
                status = "Couldn’t prepare the update. Try again."
            } finally {
                busy = false
            }
        }
    }
}
