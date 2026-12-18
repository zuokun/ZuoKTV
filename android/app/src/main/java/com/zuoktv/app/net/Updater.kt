package com.zuoktv.app.net

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.zuoktv.app.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Updates the app from the android-latest GitHub release: GitHub Actions publishes ZuoKTV.apk there with a
 * version.json beside it. One press checks, and when a newer build is out, downloads and installs it.
 */
class Updater(private val context: Context, private val scope: CoroutineScope) {
    val status = MutableStateFlow("")
    private var busy = false
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    fun run() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                status.value = "Checking for updates…"
                val (code, name) = withContext(Dispatchers.IO) { latest() }
                if (code <= BuildConfig.VERSION_CODE) {
                    status.value = "Up to date (${BuildConfig.VERSION_NAME})"
                    return@launch
                }
                if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
                    askToAllowInstalls()
                    return@launch
                }
                withContext(Dispatchers.IO) { install(name) }
            } catch (e: Exception) {
                status.value = "Update failed: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    private fun latest(): Pair<Int, String> {
        val body = get("$BASE/version.json").use { it.body!!.string() }
        val o = Json.parseToJsonElement(body).jsonObject
        return o["versionCode"]!!.jsonPrimitive.int to o["versionName"]!!.jsonPrimitive.content
    }

    private fun get(url: String) = http.newCall(Request.Builder().url(url).build()).execute().also {
        if (!it.isSuccessful) { it.close(); error("HTTP ${it.code}") }
    }

    /** Streams the APK into a PackageInstaller session; Android then asks to confirm the update. */
    private fun install(name: String) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            get("$BASE/ZuoKTV.apk").use { response ->
                val body = response.body!!
                val total = body.contentLength()
                session.openWrite("ZuoKTV.apk", 0, total).use { out ->
                    val input = body.byteStream()
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        val percent = if (total > 0) (done * 100 / total).toInt() else -1
                        if (percent != shown) { shown = percent; status.value = "Downloading $name… ${if (percent >= 0) "$percent%" else ""}" }
                    }
                    session.fsync(out)
                }
            }
            status.value = "Installing $name…"
            listen()
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val intent = Intent(ACTION).setPackage(context.packageName)
            session.commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        }
    }

    private var receiver: BroadcastReceiver? = null

    /** The installer reports back here: first to ask the user to confirm, then success or failure. */
    private fun listen() {
        if (receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        @Suppress("DEPRECATION")
                        val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                        confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
                    }
                    PackageInstaller.STATUS_SUCCESS -> status.value = "Updated. Open ZuoKTV again."
                    else -> status.value = "Update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"}"
                }
            }
        }
        ContextCompat.registerReceiver(context, r, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver = r
    }

    /** First update only: Android needs permission for ZuoKTV to install apps. */
    private fun askToAllowInstalls() {
        status.value = "Allow ZuoKTV to install apps, then press Update again"
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            status.value = "Allow it in Settings › Apps › Security & restrictions › Unknown sources › ZuoKTV, then press Update again"
        }
    }

    fun release() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }

    companion object {
        const val BASE = "https://github.com/zuokun/ZuoKTV/releases/download/android-latest"
        private const val ACTION = "com.zuoktv.app.UPDATE_STATUS"
    }
}
