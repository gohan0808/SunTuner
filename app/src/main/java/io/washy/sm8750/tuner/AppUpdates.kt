package io.washy.sm8750.tuner

import android.app.Application
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.SigningInfo
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

internal const val SUN_TUNER_REPOSITORY = "https://github.com/washyda/SunTuner"
internal const val SUN_TUNER_RELEASES = "$SUN_TUNER_REPOSITORY/releases"

internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object StartingDownload : UpdateState
    enum class Message(@param:StringRes val textRes: Int) : UpdateState {
        UP_TO_DATE(R.string.update_up_to_date),
        CHECK_FAILED(R.string.update_check_failed),
        DOWNLOAD_STARTED(R.string.update_download_started),
        DOWNLOAD_INTERRUPTED(R.string.update_download_interrupted),
        DOWNLOAD_FAILED(R.string.update_download_failed),
    }
    data class Available(
        val version: String,
        val notes: String,
        val apkUrl: String,
        val expectedSize: Long = 0L,
        val expectedSha256: String? = null,
    ) : UpdateState {
        val apkName: String get() = apkUrl.substringAfterLast('/')
    }
}

internal const val APK_MIME_TYPE = "application/vnd.android.package-archive"

internal data class PendingUpdate(
    val id: Long,
    val version: String,
    val offered: Boolean = false,
    val expectedSize: Long = 0L,
    val expectedSha256: String? = null,
) {
    val apkName: String get() = "SunTuner-$version-release.apk"
}

private fun updatePreferences(context: Context) =
    context.getSharedPreferences("app_updates", Context.MODE_PRIVATE)

private fun readPendingUpdate(context: Context): PendingUpdate? {
    val preferences = updatePreferences(context)
    val id = preferences.getLong("download_id", -1)
    val version = preferences.getString("version", null) ?: return null
    if (id < 0 || ReleaseVersion.parse(version) == null) return null
    val size = preferences.getLong("expected_size", 0L).coerceAtLeast(0L)
    val sha = preferences.getString("expected_sha256", null)?.takeIf(::isSha256Hex)
    return PendingUpdate(id, version, preferences.getBoolean("offered", false), size, sha)
}

private fun writePendingUpdate(context: Context, pending: PendingUpdate?) {
    updatePreferences(context).edit {
        if (pending == null) {
            clear()
        } else {
            putLong("download_id", pending.id)
            putString("version", pending.version)
            putBoolean("offered", pending.offered)
            putLong("expected_size", pending.expectedSize)
            putString("expected_sha256", pending.expectedSha256)
        }
    }
}

private fun isSha256Hex(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

private fun downloadStatus(manager: DownloadManager, id: Long): Int? =
    manager.query(DownloadManager.Query().setFilterById(id))?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
        else null
    }

private fun externalUpdateFile(context: Context, pending: PendingUpdate): File? =
    context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)?.let { File(it, "updates/${pending.apkName}") }

private fun privateUpdateFile(context: Context, pending: PendingUpdate): File =
    File(File(context.cacheDir, "updates"), pending.apkName)

private fun removeCachedUpdate(context: Context, pending: PendingUpdate) {
    context.getSystemService(DownloadManager::class.java)?.remove(pending.id)
    val externalDeleted = externalUpdateFile(context, pending)?.let { !it.exists() || it.delete() } ?: true
    val privateFile = privateUpdateFile(context, pending)
    val privateDeleted = !privateFile.exists() || privateFile.delete()
    if (externalDeleted && privateDeleted) {
        if (readPendingUpdate(context)?.id == pending.id) writePendingUpdate(context, null)
    }
}

private fun isInstalled(context: Context, pending: PendingUpdate): Boolean {
    val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    val current = ReleaseVersion.parse(installed) ?: return false
    val target = ReleaseVersion.parse(pending.version) ?: return false
    return current >= target
}

private fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

private fun fileSha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(16_384)
        while (true) {
            val n = input.read(buffer)
            if (n <= 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun signerDigests(info: SigningInfo?): Set<String> {
    if (info == null) return emptySet()
    val signatures = if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
    return signatures?.map { sha256Hex(it.toByteArray()) }?.toSet().orEmpty()
}

@Suppress("DEPRECATION")
private fun verifyPrivateUpdateApk(context: Context, apkFile: File, download: PendingUpdate): Boolean {
    if (!apkFile.isFile || apkFile.length() <= 0L) return false
    if (download.expectedSize > 0L && apkFile.length() != download.expectedSize) return false
    if (download.expectedSha256 != null &&
        !fileSha256Hex(apkFile).equals(download.expectedSha256, ignoreCase = true)
    ) {
        return false
    }
    val pm = context.packageManager
    val flags = PackageManager.GET_SIGNING_CERTIFICATES
    val archiveInfo = if (Build.VERSION.SDK_INT >= 33) {
        pm.getPackageArchiveInfo(apkFile.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
        pm.getPackageArchiveInfo(apkFile.path, flags)
    } ?: return false
    if (archiveInfo.packageName != context.packageName) return false
    if (archiveInfo.versionName != download.version) return false

    val installedInfo = if (Build.VERSION.SDK_INT >= 33) {
        pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
    } else {
        pm.getPackageInfo(context.packageName, flags)
    }
    val installedSigners = signerDigests(installedInfo.signingInfo)
    val archiveSigners = signerDigests(archiveInfo.signingInfo)
    return installedSigners.isNotEmpty() && archiveSigners == installedSigners
}

private fun stageVerifiedUpdateApk(context: Context, download: PendingUpdate): File? {
    val external = externalUpdateFile(context, download)?.takeIf { it.isFile && it.length() > 0L }
    val privateFile = privateUpdateFile(context, download)
    val privateDir = privateFile.parentFile ?: return null
    if (!privateDir.isDirectory && !privateDir.mkdirs()) return null

    if (external != null) {
        val temp = File(privateDir, "${download.apkName}.tmp")
        try {
            external.inputStream().use { input ->
                temp.outputStream().use { output -> input.copyTo(output) }
            }
            if (!verifyPrivateUpdateApk(context, temp, download)) {
                temp.delete()
                return null
            }
            if (privateFile.exists()) privateFile.delete()
            if (!temp.renameTo(privateFile)) {
                temp.delete()
                return null
            }
            external.delete()
            return privateFile
        } catch (_: IOException) {
            temp.delete()
            return null
        }
    }
    return privateFile.takeIf { verifyPrivateUpdateApk(context, it, download) }
}

internal class UpdateInstalledReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val result = goAsync()
        val app = context.applicationContext
        thread {
            try {
                val pending = readPendingUpdate(app)
                if (pending != null && isInstalled(app, pending)) {
                    runCatching { removeCachedUpdate(app, pending) }
                }
            } finally {
                result.finish()
            }
        }
    }
}

internal class AppUpdatesViewModel(private val app: Application) : AndroidViewModel(app) {
    private val manager = checkNotNull(app.getSystemService(DownloadManager::class.java))
    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state = mutableState.asStateFlow()

    private val mutablePending = MutableStateFlow(readPendingUpdate(app))
    val pending = mutablePending.asStateFlow()

    fun dismiss(state: UpdateState) {
        mutableState.compareAndSet(state, UpdateState.Idle)
    }

    fun check(installedVersion: String) {
        if (mutableState.value == UpdateState.Checking || mutableState.value == UpdateState.StartingDownload) return
        mutableState.value = UpdateState.Checking
        viewModelScope.launch {
            mutableState.value = try {
                withContext(Dispatchers.IO) { checkGitHubReleases(installedVersion) }
            } catch (_: IOException) {
                UpdateState.Message.CHECK_FAILED
            } catch (_: JSONException) {
                UpdateState.Message.CHECK_FAILED
            } catch (_: SecurityException) {
                UpdateState.Message.CHECK_FAILED
            }
        }
    }

    fun download(update: UpdateState.Available) {
        if (!mutableState.compareAndSet(update, UpdateState.StartingDownload)) return
        val previous = mutablePending.value
        viewModelScope.launch {
            val download = withContext(Dispatchers.IO) {
                runCatching { enqueueUpdate(update, previous) }.getOrNull()
            }
            if (download == null) {
                mutableState.value = UpdateState.Message.DOWNLOAD_FAILED
            } else {
                writePendingUpdate(app, download)
                mutablePending.value = download
                if (previous != null && previous.id != download.id) {
                    withContext(Dispatchers.IO) { runCatching { removeCachedUpdate(app, previous) } }
                }
                mutableState.value = if (download.id == previous?.id) UpdateState.Idle
                else UpdateState.Message.DOWNLOAD_STARTED
            }
        }
    }

    private fun enqueueUpdate(update: UpdateState.Available, previous: PendingUpdate?): PendingUpdate? {
        if (previous?.version == update.version) {
            when (downloadStatus(manager, previous.id)) {
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED ->
                    return previous.copy(
                        offered = false,
                        expectedSize = update.expectedSize,
                        expectedSha256 = update.expectedSha256,
                    )
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val ready = externalUpdateFile(app, previous)?.let { it.isFile && it.length() > 0L } == true ||
                        privateUpdateFile(app, previous).let { it.isFile && it.length() > 0L }
                    if (ready) {
                        return previous.copy(
                            offered = false,
                            expectedSize = update.expectedSize,
                            expectedSha256 = update.expectedSha256,
                        )
                    }
                }
            }
            removeCachedUpdate(app, previous)
        }
        val downloadsDir = app.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
        val updatesDir = File(downloadsDir, "updates")
        if (!updatesDir.isDirectory && !updatesDir.mkdirs()) return null
        val targetFile = File(updatesDir, update.apkName)
        if (targetFile.exists() && !targetFile.delete()) return null

        val request = DownloadManager.Request(update.apkUrl.toUri())
            .setTitle(update.apkName)
            .setMimeType(APK_MIME_TYPE)
            .setDestinationInExternalFilesDir(app, Environment.DIRECTORY_DOWNLOADS, "updates/${update.apkName}")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        val id = manager.enqueue(request)
        if (id < 0) return null
        return PendingUpdate(id, update.version, false, update.expectedSize, update.expectedSha256)
    }

    suspend fun awaitInstaller(download: PendingUpdate): Uri? {
        if (isInstalled(app, download)) {
            finishDownload(download)
            return null
        }
        if (download.offered) return null
        while (true) {
            val status = withContext(Dispatchers.IO) { runCatching { downloadStatus(manager, download.id) }.getOrNull() }
            when (status) {
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED -> delay(700)
                DownloadManager.STATUS_SUCCESSFUL -> {
                    val uri = withContext(Dispatchers.IO) {
                        val verified = stageVerifiedUpdateApk(app, download)
                        verified?.let {
                            runCatching { FileProvider.getUriForFile(app, "${app.packageName}.updates", it) }.getOrNull()
                        }
                    }
                    if (uri != null) return uri
                    break
                }
                else -> break
            }
        }
        val stillCurrent = mutablePending.value == download
        finishDownload(download)
        if (stillCurrent) {
            mutableState.compareAndSet(UpdateState.Idle, UpdateState.Message.DOWNLOAD_INTERRUPTED)
            if (mutableState.value == UpdateState.Message.DOWNLOAD_STARTED) {
                mutableState.value = UpdateState.Message.DOWNLOAD_INTERRUPTED
            }
        }
        return null
    }

    private suspend fun finishDownload(download: PendingUpdate) {
        withContext(Dispatchers.IO) { runCatching { removeCachedUpdate(app, download) } }
        mutablePending.compareAndSet(download, null)
    }

    fun markInstallerOffered(download: PendingUpdate): Boolean {
        val offered = download.copy(offered = true)
        if (!mutablePending.compareAndSet(download, offered)) return false
        writePendingUpdate(app, offered)
        return true
    }
}

private fun checkGitHubReleases(installedVersion: String): UpdateState {
    val connection = URL("https://api.github.com/repos/washyda/SunTuner/releases?per_page=100")
        .openConnection() as HttpURLConnection
    return try {
        connection.connectTimeout = 10_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "SunTuner/$installedVersion")
        val body = connection.inputStream.bufferedReader().use { it.readText() }
        findAppUpdate(JSONArray(body), installedVersion)
    } finally {
        connection.disconnect()
    }
}

internal fun findAppUpdate(releases: JSONArray, installedVersion: String): UpdateState {
    val installed = ReleaseVersion.parse(installedVersion) ?: return UpdateState.Message.CHECK_FAILED
    val latest = (0 until releases.length()).asSequence()
        .map(releases::getJSONObject)
        .filterNot { it.optBoolean("draft", false) }
        .mapNotNull { release ->
            val tag = release.optString("tag_name", "")
            if (!tag.startsWith("v")) return@mapNotNull null
            val name = tag.removePrefix("v")
            val version = ReleaseVersion.parse(name) ?: return@mapNotNull null
            val apkName = "SunTuner-$name-release.apk"
            val apkUrl = "$SUN_TUNER_RELEASES/download/$tag/$apkName"
            val assets = release.optJSONArray("assets") ?: return@mapNotNull null
            val matchedAsset = (0 until assets.length()).asSequence()
                .map(assets::getJSONObject)
                .firstOrNull { asset ->
                    asset.optString("name") == apkName && asset.optString("state") == "uploaded" &&
                        asset.optLong("size") > 0L && asset.optString("browser_download_url") == apkUrl
                } ?: return@mapNotNull null
            val expectedSize = matchedAsset.optLong("size", 0L)
            val rawDigest = if (matchedAsset.isNull("digest")) "" else matchedAsset.optString("digest", "")
            val expectedSha = rawDigest.removePrefix("sha256:").takeIf { rawDigest.startsWith("sha256:") && isSha256Hex(it) }
            val notes = if (release.isNull("body")) "" else release.optString("body", "")
            version to UpdateState.Available(name, notes, apkUrl, expectedSize, expectedSha)
        }
        .maxByOrNull { it.first }
        ?: return UpdateState.Message.CHECK_FAILED
    return if (latest.first > installed) latest.second else UpdateState.Message.UP_TO_DATE
}

internal data class ReleaseVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val stable: Boolean,
    val beta: Int,
) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.stable }, { it.beta })

    companion object {
        private val pattern = Regex("""(\d+)\.(\d+)\.(\d+)(?:(beta)(?:[.-]?(\d+))?)?""")

        fun parse(name: String): ReleaseVersion? {
            val match = pattern.matchEntire(name) ?: return null
            val (major, minor, patch, betaLabel, betaNumber) = match.destructured
            return ReleaseVersion(
                major.toIntOrNull() ?: return null,
                minor.toIntOrNull() ?: return null,
                patch.toIntOrNull() ?: return null,
                stable = betaLabel.isEmpty(),
                beta = if (betaNumber.isEmpty()) 0 else betaNumber.toIntOrNull() ?: return null,
            )
        }
    }
}
