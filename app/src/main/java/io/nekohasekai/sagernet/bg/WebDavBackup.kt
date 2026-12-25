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
import android.net.Uri
import android.util.Base64
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteWorkManager
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ui.BackupFragment
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * round 49: WebDAV 备份同步. The backup JSON of [BackupFragment] is PUT to / GET from
 * `<server>/<folder>/aeri-backup.json` with Basic auth over [HttpURLConnection].
 *
 * HttpURLConnection refuses the MKCOL method, so the folder is not created: a PUT answered with
 * 409 (Conflict) means it does not exist yet, which the UI tells the user.
 */
object WebDavBackup {

    const val FILE_NAME = "aeri-backup.json"
    private const val WORK_NAME = "WebDavBackup"
    private const val TIMEOUT = 30_000

    /** round 49: the WebDAV settings are not part of a backup and survive a restore */
    val KEYS = setOf(
        Key.WEBDAV_URL,
        Key.WEBDAV_USERNAME,
        Key.WEBDAV_PASSWORD,
        Key.WEBDAV_FOLDER,
        Key.WEBDAV_AUTO_UPLOAD,
        // round 53: the backup password and the encryption choice stay on this device too
        Key.BACKUP_ENCRYPT,
        Key.BACKUP_REMEMBER_PASSWORD,
        Key.BACKUP_PASSWORD,
    )

    /** round 49: an answer other than 2xx; [code] is the HTTP status */
    class HttpException(val code: Int) : IOException("HTTP $code")

    val isConfigured get() = DataStore.webdavUrl.isNotBlank()

    fun isPlainHttp(url: String) = url.trim().startsWith("http://", true)

    fun isValidUrl(url: String) = url.trim().let {
        (it.startsWith("https://", true) || it.startsWith("http://", true)) &&
            Uri.parse(it).host?.isNotEmpty() == true
    }

    private fun fileUrl(): URL {
        val base = DataStore.webdavUrl.trim().trimEnd('/')
        require(isValidUrl(base)) { "invalid WebDAV URL" }
        val folder = DataStore.webdavFolder.split('/')
            .filter { it.isNotBlank() }
            .joinToString("") { "/" + Uri.encode(it.trim()) }
        return URL("$base$folder/$FILE_NAME")
    }

    private fun open(method: String): HttpURLConnection {
        val conn = fileUrl().openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = TIMEOUT
        conn.readTimeout = TIMEOUT
        conn.instanceFollowRedirects = true
        conn.useCaches = false
        val username = DataStore.webdavUsername
        if (username.isNotEmpty() || DataStore.webdavPassword.isNotEmpty()) {
            val token = Base64.encodeToString(
                "$username:${DataStore.webdavPassword}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP
            )
            conn.setRequestProperty("Authorization", "Basic $token")
        }
        return conn
    }

    /** round 49: blocking; call on an IO thread */
    fun upload(content: String) {
        val body = content.toByteArray(Charsets.UTF_8)
        val conn = open("PUT")
        try {
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(body.size)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code !in 200..299) throw HttpException(code)
        } finally {
            conn.disconnect()
        }
    }

    /** round 49: blocking; call on an IO thread */
    fun download(): String {
        val conn = open("GET")
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw HttpException(code)
            return conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    /** round 49: 每天自动上传 as daily unique work that needs a network */
    fun reschedule() {
        val workManager = RemoteWorkManager.getInstance(app)
        if (DataStore.webdavAutoUpload && isConfigured) {
            workManager.enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequest.Builder(UploadTask::class.java, 1, TimeUnit.DAYS)
                    .setConstraints(
                        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                    )
                    .build()
            )
        } else {
            workManager.cancelUniqueWork(WORK_NAME)
        }
    }

    class UploadTask(
        appContext: Context, params: WorkerParameters
    ) : CoroutineWorker(appContext, params) {
        override suspend fun doWork(): Result {
            if (!DataStore.webdavAutoUpload || !isConfigured) return Result.success()
            // round 53: with 加密备份 on, upload only when the password was remembered; never
            // fall back to a plaintext upload
            val password = if (DataStore.backupEncrypt) {
                DataStore.backupPassword.takeIf { DataStore.backupRememberPassword && it.isNotEmpty() }
                    ?: run {
                        Logs.w("WebDAV auto upload skipped: backup encryption is on but no password is remembered")
                        return Result.success()
                    }
            } else null
            return try {
                val backup = BackupFragment.doBackup(profile = true, rule = true, setting = true)
                upload(if (password != null) BackupCrypto.encrypt(backup, password) else backup)
                Result.success()
            } catch (e: HttpException) {
                // a refused login or a missing folder will not fix itself: wait for tomorrow
                Logs.w(e)
                Result.failure()
            } catch (e: Exception) {
                Logs.w(e)
                Result.retry()
            }
        }
    }

}
