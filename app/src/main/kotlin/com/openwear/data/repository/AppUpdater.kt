package com.openwear.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.openwear.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "OpenWear:Updater"
private const val VERSION_JSON_URL =
    "https://github.com/nandakumarjobs9090-png/OpenWear/releases/download/latest-dev/version.json"

sealed class UpdateState {
    object Idle : UpdateState()
    object Checking : UpdateState()
    object UpToDate : UpdateState()
    data class Available(
        val buildNumber: Int,
        val sha: String,
        val message: String,
        val apkUrl: String
    ) : UpdateState()
    data class Downloading(val progress: Int) : UpdateState()
    data class Error(val message: String) : UpdateState()
}

@Singleton
class AppUpdater @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    suspend fun checkForUpdate() = withContext(Dispatchers.IO) {
        _state.value = UpdateState.Checking
        try {
            val conn = (URL(VERSION_JSON_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("Cache-Control", "no-cache")
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                _state.value = UpdateState.Error("No release found yet (HTTP $code)")
                return@withContext
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val remoteBuild = json.optInt("buildNumber", 0)
            val remoteSha = json.optString("sha", "")
            val remoteMsg = json.optString("message", "New GitHub Actions build")
            val apkUrl = json.optString("apkUrl", "")

            val isNewer = remoteBuild > BuildConfig.BUILD_NUMBER ||
                (remoteSha.isNotBlank() && remoteSha != BuildConfig.GIT_SHA)

            _state.value = if (isNewer && apkUrl.isNotBlank()) {
                UpdateState.Available(remoteBuild, remoteSha, remoteMsg, apkUrl)
            } else {
                UpdateState.UpToDate
            }
        } catch (e: Exception) {
            Log.e(TAG, "Update check failed", e)
            _state.value = UpdateState.Error(e.message ?: "Network error")
        }
    }

    suspend fun downloadAndInstall(apkUrl: String) = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            withContext(Dispatchers.Main) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
            _state.value = UpdateState.Error("Allow 'Install unknown apps' for OpenWear, then tap Update again.")
            return@withContext
        }

        _state.value = UpdateState.Downloading(0)
        try {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val apkFile = File(dir, "openwear-update.apk")
            if (apkFile.exists()) apkFile.delete()

            val conn = (URL(apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            val total = conn.contentLength.coerceAtLeast(1)
            conn.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    var downloaded = 0L
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                        downloaded += read
                        val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                        _state.value = UpdateState.Downloading(pct)
                    }
                }
            }

            withContext(Dispatchers.Main) {
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(installIntent)
            }
            _state.value = UpdateState.Idle
        } catch (e: Exception) {
            Log.e(TAG, "APK download failed", e)
            _state.value = UpdateState.Error(e.message ?: "Download failed")
        }
    }
}
