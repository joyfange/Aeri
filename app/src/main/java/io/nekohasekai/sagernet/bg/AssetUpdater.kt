/******************************************************************************
 *                                                                            *
 * Copyright (C) 2026  Exclave contributors                                   *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify      *
 * it under the terms of the GNU General Public License as published by      *
 * the Free Software Foundation, either version 3 of the License, or         *
 *  (at your option) any later version.                                       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.bg

import android.content.Context
import android.text.format.DateFormat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.getArray
import io.nekohasekai.sagernet.ktx.getString
import io.nekohasekai.sagernet.ktx.parseJson
import io.nekohasekai.sagernet.ktx.readableMessage
import io.nekohasekai.sagernet.ktx.validateGeoData
import libexclavecore.Libexclavecore
import java.io.File
import java.security.MessageDigest
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * round 53: the asset (geoip.dat / geosite.dat and the assets added by URL) update of
 * AssetsActivity's update buttons, moved here unchanged so that 规则集自动更新 ([reschedule],
 * [UpdateTask]) runs the very same code. Blocking: call on an IO thread.
 *
 * An updated file is used from the next connect or config reload; a running service is not
 * reloaded for it (a reload drops every open connection), as RuleSetManager does for rule sets.
 */
object AssetUpdater {

    val INTERNAL_FILES = arrayOf("geoip.dat", "geosite.dat")

    /** round 53: 规则集自动更新 values (DataStore.rulesAutoUpdate) */
    const val AUTO_UPDATE_OFF = 0
    const val AUTO_UPDATE_DAILY = 1
    const val AUTO_UPDATE_WEEKLY = 2

    private const val WORK_NAME = "AssetUpdater"

    enum class Outcome { UPDATED, UP_TO_DATE }

    fun versionFile(file: File) = File(file.parentFile, "${file.nameWithoutExtension}.version.txt")

    /** the version an update compares with: the saved release tag, else the file's date */
    fun localVersion(file: File, versionFile: File = versionFile(file)): String = if (file.isFile) {
        if (versionFile.isFile) {
            versionFile.readText().trim()
        } else {
            DateFormat.getDateFormat(app).format(Date(file.lastModified()))
        }
    } else {
        "<unknown>"
    }

    private fun newClient() = Libexclavecore.newHttpClient().apply {
        keepAlive()
        if (SagerNet.started && DataStore.startedProfile > 0) {
            useUDS(SagerNet.deviceStorage.noBackupFilesDir.toString() + "/ipc.sock")
        }
    }

    fun updateAsset(file: File, versionFile: File, localVersion: String): Outcome {
        val repo: String
        var fileName = file.name
        when (DataStore.rulesProvider) {
            3 -> return updateGeoAsset(file, versionFile)
            0 -> {
                if (file.name == INTERNAL_FILES[0]) {
                    repo = "v2fly/geoip"
                } else {
                    repo = "v2fly/domain-list-community"
                    fileName = "dlc.dat"
                }
            }
            1 -> repo = "Loyalsoldier/v2ray-rules-dat"
            2 -> repo = "Chocolate4U/Iran-v2ray-rules"
            4 -> repo = "runetfreedom/russia-v2ray-rules-dat"
            5 -> {
                repo = "XTLS/Xray-rules-dat"
                if (file.name == INTERNAL_FILES[0]) {
                    fileName = "geoip-lite.dat"
                }
            }
            else -> error("invalid asset provider")
        }

        val client = newClient()

        try {
            // Round 24: the GitHub API allows 60 requests an hour per IP without a token, and a proxy
            // node's exit IP is shared by many people, so the API often answered "HTTP 403 ... API
            // rate limit exceeded" and the update failed. Then the release is read from github.com
            // itself (not rate limited): releases/latest/download/<file>(.sha256sum), which every
            // preset provider publishes, and the tag from the releases feed.
            val release = try {
                latestFromApi(client, repo, fileName)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Logs.w("GitHub API failed for $repo, using github.com: ${e.readableMessage}")
                latestFromWeb(client, repo, fileName)
            }
            val tagName = release.tag
            val digest = release.digest
            val browserDownloadUrl = release.url

            // the API's tag is the release's own; from the web the file itself is compared
            val upToDate = if (release.fromApi) {
                tagName == localVersion
            } else {
                file.isFile && digest.contentEquals(file.sha256())
            }
            if (upToDate) return Outcome.UP_TO_DATE

            val response = client.newRequest().apply {
                setURL(browserDownloadUrl)
            }.execute()

            val cacheFile = File(file.parentFile, file.name + ".tmp")
            cacheFile.parentFile?.mkdirs()

            try {
                response.writeTo(cacheFile.canonicalPath)
                installAsset(cacheFile, file, digest)
            } finally {
                cacheFile.delete()
            }

            if (tagName != null) {
                versionFile.writeText(tagName)
            } else if (versionFile.isFile) {
                versionFile.delete() // the file date stands for the version
            }
            return Outcome.UPDATED
        } finally {
            client.close()
        }
    }

    private class LatestAsset(val tag: String?, val url: String, val digest: ByteArray, val fromApi: Boolean)

    private fun latestFromApi(client: libexclavecore.HTTPClient, repo: String, fileName: String): LatestAsset {
        val response = client.newRequest().apply {
            setURL("https://api.github.com/repos/$repo/releases/latest")
        }.execute()
        val release = parseJson(response.contentString).asJsonObject
        val tagName = release.getString("tag_name") ?: error("tag_name not found in release ${release["url"]}")
        val releaseAssets = release.getArray("assets")
        val assetToDownload = releaseAssets?.find { it.getString("name") == fileName }
            ?: error("File $fileName not found in release ${release["url"]}")
        val browserDownloadUrl = assetToDownload.getString("browser_download_url")
            ?: error("browser_download_url not found for $fileName in release ${release["url"]}")
        // Only the preset providers publish checksums; custom URLs (provider 3) are not checked.
        val digest = assetToDownload.getString("digest")
            ?.takeIf { it.startsWith("sha256:") }
            ?.removePrefix("sha256:")?.hexToByteArray()
            ?.takeIf { it.size == 32 } ?: error("invalid checksum for release ${release["url"]}")
        return LatestAsset(tagName, browserDownloadUrl, digest, fromApi = true)
    }

    /** the latest release from github.com pages, which the API's rate limit does not cover */
    private fun latestFromWeb(client: libexclavecore.HTTPClient, repo: String, fileName: String): LatestAsset {
        val url = "https://github.com/$repo/releases/latest/download/$fileName"
        val checksum = client.newRequest().apply {
            setURL("$url.sha256sum")
        }.execute().contentString
        val digest = checksum.trim().split(Regex("\\s+")).firstOrNull()
            ?.takeIf { it.length == 64 }?.hexToByteArray()
            ?: error("invalid checksum file $url.sha256sum")
        // the tag is only the version shown; without it the file's date is shown.
        // Round 27: taken from where github.com/<repo>/releases/latest redirects to, i.e. the same
        // release releases/latest/download serves (the newest one that is not a pre-release or a
        // draft). The releases feed used before lists pre-releases too, so its newest entry could
        // be a pre-release whose tag was then saved for the stable file.
        val tag = try {
            val response = client.newRequest().apply {
                setURL("https://github.com/$repo/releases/latest")
                setMethod("HEAD")
            }.execute()
            response.closeBody()
            Regex("/releases/tag/([^/?#]+)/?$").find(response.getFinalURL().substringBefore('?').substringBefore('#'))
                ?.groupValues?.get(1)?.let { android.net.Uri.decode(it) }?.takeIf { it.isNotBlank() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Logs.w(e)
            null
        }
        return LatestAsset(tag, url, digest, fromApi = false)
    }

    fun installAsset(cacheFile: File, file: File, digest: ByteArray? = null) {
        if (digest != null && !digest.contentEquals(cacheFile.sha256())) {
            error("checksum mismatch for ${file.name}")
        }
        if (file.name.endsWith(".dat")) {
            try {
                cacheFile.validateGeoData()
            } catch (e: IllegalArgumentException) {
                throw IllegalStateException("Invalid asset file: ${file.name} is not a valid geodata file", e)
            }
        }
        if (!cacheFile.renameTo(file)) {
            error("failed to rename ${cacheFile.name} to ${file.name}")
        }
    }

    private fun File.sha256(): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest()
    }

    fun updateGeoAsset(file: File, versionFile: File): Outcome {
        try {
            return updateCustomAsset(file, if (file.name == INTERNAL_FILES[0]) DataStore.rulesGeoipUrl else DataStore.rulesGeositeUrl)
        } finally {
            if (versionFile.isFile) {
                versionFile.delete()
            }
        }
    }

    fun updateCustomAsset(file: File, url: String): Outcome {
        val client = newClient()
        try {
            val response = client.newRequest().apply {
                setURL(url)
            }.execute()
            val cacheFile = File(file.parentFile, file.name + ".tmp")
            cacheFile.parentFile?.mkdirs()
            try {
                response.writeTo(cacheFile.canonicalPath)
                installAsset(cacheFile, file)
            } finally {
                cacheFile.delete()
            }
            return Outcome.UPDATED
        } finally {
            client.close()
        }
    }

    /**
     * round 53: every asset with an update button in AssetsActivity, updated the way the button
     * does; true when all went through (or were up to date)
     */
    fun updateAll(): Boolean {
        var ok = true
        val files = INTERNAL_FILES.map { File(app.externalAssets, it) }
        for (file in files) {
            try {
                val versionFile = versionFile(file)
                val result = updateAsset(file, versionFile, localVersion(file, versionFile))
                Logs.i("asset ${file.name}: $result")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Logs.w("asset ${file.name}: automatic update failed", e)
                ok = false
            }
        }
        for (asset in SagerDatabase.assetDao.getAll()) {
            if (asset.name in INTERNAL_FILES) continue
            try {
                updateCustomAsset(File(app.externalAssets, asset.name), asset.url)
                Logs.i("asset ${asset.name}: updated")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Logs.w("asset ${asset.name}: automatic update failed", e)
                ok = false
            }
        }
        return ok
    }

    /** round 53: 规则集自动更新 as periodic unique work that needs a network */
    fun reschedule() {
        val workManager = RemoteWorkManager.getInstance(app)
        val days = when (DataStore.rulesAutoUpdate) {
            AUTO_UPDATE_DAILY -> 1L
            AUTO_UPDATE_WEEKLY -> 7L
            else -> 0L
        }
        if (days > 0) {
            workManager.enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequest.Builder(UpdateTask::class.java, days, TimeUnit.DAYS)
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                    )
                    .build()
            )
        } else {
            workManager.cancelUniqueWork(WORK_NAME)
        }
    }

    class UpdateTask(
        appContext: Context, params: WorkerParameters
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            if (DataStore.rulesAutoUpdate == AUTO_UPDATE_OFF) return Result.success()
            // a failed asset is tried again at the next period, not retried in a loop
            updateAll()
            return Result.success()
        }
    }

}
