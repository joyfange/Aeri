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

package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.os.SystemClock
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.TunImplementation
import io.nekohasekai.sagernet.aidl.ISagerNetService
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.bg.SagerConnection
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProfileManager
import io.nekohasekai.sagernet.databinding.LayoutDiagnosticsBinding
import io.nekohasekai.sagernet.databinding.LayoutDiagnosticsRowBinding
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ktx.USER_AGENT
import io.nekohasekai.sagernet.ktx.parseJson
import io.nekohasekai.sagernet.ktx.readableMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libexclavecore.Libexclavecore
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.concurrent.thread

/**
 * round 49: 连接诊断 (我的 → 工具 → 网络 → 连接诊断). One run checks, one after another: DNS, the exit IP,
 * IPv6, the TCP / TLS / first-byte times of two sites and the proxy itself; each row fails on its own.
 *
 * Aeri's own sockets are usually kept out of its VPN (only the system TUN stack includes the app), so
 * DNS, IPv6 and the latency rows measure this device's network; the exit IP goes through the core's
 * local socket when connected, like subscription updates, so it shows where proxied traffic leaves.
 */
class DiagnosticsActivity : ThemedActivity(), SagerConnection.Callback {

    private enum class Status(val mark: String) { PENDING("…"), RUNNING("…"), OK("✓"), FAILED("✗"), NONE("–") }

    private class Outcome(val status: Status, val detail: String)

    private lateinit var binding: LayoutDiagnosticsBinding
    private lateinit var rows: List<LayoutDiagnosticsRowBinding>
    private val connection = SagerConnection()
    private var state = BaseService.State.Idle
    private var job: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = LayoutDiagnosticsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.diagScroll) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.updatePadding(left = bars.left, right = bars.right, bottom = bars.bottom)
            insets
        }
        setSupportActionBar(findViewById(R.id.toolbar))
        supportActionBar?.apply {
            setTitle(R.string.diag_title)
            setDisplayHomeAsUpEnabled(true)
            setHomeAsUpIndicator(R.drawable.ic_navigation_close)
        }

        val titles = listOf(
            getString(R.string.diag_dns),
            getString(R.string.diag_exit_ip),
            getString(R.string.diag_ipv6),
            getString(R.string.diag_latency, HOST_GSTATIC),
            getString(R.string.diag_latency, HOST_BAIDU),
            getString(R.string.diag_proxy),
        )
        rows = titles.map { title ->
            LayoutDiagnosticsRowBinding.inflate(layoutInflater, binding.diagRows, true).also {
                it.diagTitle.text = title
                setRow(it, Status.PENDING, getString(R.string.diag_not_run))
            }
        }
        binding.diagStart.setOnClickListener { start() }

        connection.connect(this, this)
    }

    override fun snackbarInternal(text: CharSequence): Snackbar {
        return Snackbar.make(binding.coordinator, text, Snackbar.LENGTH_LONG)
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {
        this.state = state
    }

    override fun onServiceConnected(service: ISagerNetService) {
        state = try {
            BaseService.State.entries[service.state]
        } catch (e: Exception) {
            Logs.w(e)
            BaseService.State.Idle
        }
    }

    override fun onServiceDisconnected() {
        state = BaseService.State.Idle
    }

    override fun onBinderDied() {
        connection.disconnect(this)
        connection.connect(this, this)
    }

    override fun onDestroy() {
        job?.cancel()
        connection.disconnect(this)
        super.onDestroy()
    }

    private fun setRow(row: LayoutDiagnosticsRowBinding, status: Status, detail: String) {
        row.diagStatus.text = status.mark
        when (status) {
            Status.OK -> row.diagStatus.setTextColor(
                MaterialColors.getColor(row.diagStatus, androidx.appcompat.R.attr.colorPrimary)
            )
            Status.FAILED -> row.diagStatus.setTextColor(
                MaterialColors.getColor(row.diagStatus, androidx.appcompat.R.attr.colorError)
            )
            // the detail line's secondary text color
            else -> row.diagStatus.setTextColor(row.diagDetail.textColors)
        }
        row.diagDetail.text = detail
    }

    private fun start() {
        if (job?.isActive == true) return
        rows.forEach { setRow(it, Status.PENDING, getString(R.string.diag_waiting)) }
        binding.diagNote.setText(
            if (appInVpn()) R.string.diag_note_vpn else R.string.diag_note_direct
        )
        binding.diagStart.isEnabled = false
        job = lifecycleScope.launch {
            try {
                runRow(0) { checkDns() }
                runRow(1) { checkExitIp() }
                runRow(2) { checkIpv6() }
                runRow(3) { checkLatency("https://$HOST_GSTATIC/generate_204") }
                runRow(4) { checkLatency("https://$HOST_BAIDU/") }
                runRow(5) { checkProxy() }
            } finally {
                binding.diagStart.isEnabled = true
            }
        }
    }

    private suspend fun runRow(index: Int, check: suspend () -> Outcome) {
        val row = rows[index]
        setRow(row, Status.RUNNING, getString(R.string.diag_running))
        val outcome = try {
            withContext(Dispatchers.IO) { check() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            Outcome(Status.FAILED, e.readableMessage)
        }
        setRow(row, outcome.status, outcome.detail)
    }

    /** same as VpnService: the app is only inside its own VPN with the system TUN stack */
    private fun appInVpn() = SagerNet.started && DataStore.serviceMode == Key.MODE_VPN &&
        DataStore.tunImplementation == TunImplementation.SYSTEM

    private fun ms(start: Long) = SystemClock.elapsedRealtime() - start

    /**
     * A libexclavecore request has no timeout of its own: run it on a thread and stop waiting after
     * [millis] (the request is then left to finish in the background).
     */
    private suspend fun <T : Any> blockingWithTimeout(millis: Long, block: () -> T): T {
        val result = CompletableDeferred<T>()
        thread(isDaemon = true, name = "diagnostics") {
            try {
                result.complete(block())
            } catch (e: Throwable) {
                result.completeExceptionally(e)
            }
        }
        return withTimeoutOrNull(millis) { result.await() }
            ?: throw SocketTimeoutException(getString(R.string.diag_timeout))
    }

    // (a) DNS through the system resolver
    private fun checkDns(): Outcome {
        var ok = true
        val lines = listOf(HOST_GOOGLE, HOST_BAIDU).map { host ->
            val start = SystemClock.elapsedRealtime()
            try {
                val addresses = InetAddress.getAllByName(host).mapNotNull { it.hostAddress }
                val shown = addresses.take(2).joinToString(", ") + if (addresses.size > 2) " …" else ""
                getString(R.string.diag_dns_line, host, shown, ms(start))
            } catch (e: Exception) {
                ok = false
                getString(R.string.diag_failed_line, host, e.readableMessage)
            }
        }
        return Outcome(if (ok) Status.OK else Status.FAILED, lines.joinToString("\n"))
    }

    // (b) 出口 IP: api.ip.sb, then ipinfo.io
    private suspend fun checkExitIp(): Outcome {
        val viaProxy = SagerNet.started && DataStore.startedProfile > 0
        val path = getString(if (viaProxy) R.string.diag_via_proxy else R.string.diag_via_direct)
        var lastError: Exception? = null
        for ((url, ispKey) in listOf("https://api.ip.sb/geoip" to "isp", "https://ipinfo.io/json" to "org")) {
            try {
                val json = parseJson(blockingWithTimeout(10_000) { fetchViaCore(url, viaProxy) }).asJsonObject
                fun field(key: String) = json.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                val ip = field("ip").ifEmpty { throw IOException("no ip in $url") }
                val parts = listOf(ip, field("country"), field(ispKey)).filter { it.isNotEmpty() }
                return Outcome(Status.OK, parts.joinToString(" · ") + "\n" + path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                lastError = e
            }
        }
        return Outcome(Status.FAILED, (lastError?.readableMessage ?: "") + "\n" + path)
    }

    private fun fetchViaCore(url: String, viaProxy: Boolean): String {
        val client = Libexclavecore.newHttpClient().apply {
            if (viaProxy) useUDS(SagerNet.deviceStorage.noBackupFilesDir.toString() + "/ipc.sock")
        }
        try {
            val response = client.newRequest().apply {
                setURL(url)
                setUserAgent(USER_AGENT)
            }.execute()
            return response.contentString
        } finally {
            client.close()
        }
    }

    // (c) IPv6, 5 s
    private fun checkIpv6(): Outcome {
        val conn = URL("https://api6.ipify.org").openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            val code = conn.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val address = conn.inputStream.bufferedReader().use { it.readText() }.trim().take(64)
            Outcome(Status.OK, getString(R.string.diag_ipv6_ok, address))
        } catch (e: Exception) {
            Outcome(Status.FAILED, getString(R.string.diag_ipv6_failed, e.readableMessage))
        } finally {
            conn.disconnect()
        }
    }

    // (d) 延迟分段: DNS, TCP connect, TLS handshake and the first byte of the answer, 5 s each
    private fun checkLatency(link: String): Outcome {
        val url = URL(link)
        val host = url.host
        val port = if (url.port > 0) url.port else 443
        var start = SystemClock.elapsedRealtime()
        val address = InetAddress.getByName(host)
        val dns = ms(start)
        return Socket().use { socket ->
            start = SystemClock.elapsedRealtime()
            socket.connect(InetSocketAddress(address, port), 5000)
            socket.soTimeout = 5000
            val tcp = ms(start)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            (factory.createSocket(socket, host, port, true) as SSLSocket).use { ssl ->
                start = SystemClock.elapsedRealtime()
                ssl.startHandshake()
                if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
                    throw SSLPeerUnverifiedException(host)
                }
                val tls = ms(start)
                start = SystemClock.elapsedRealtime()
                val request = "GET ${url.file.ifEmpty { "/" }} HTTP/1.1\r\nHost: $host\r\n" +
                    "User-Agent: $USER_AGENT\r\nConnection: close\r\n\r\n"
                ssl.outputStream.apply {
                    write(request.toByteArray(Charsets.US_ASCII))
                    flush()
                }
                if (ssl.inputStream.read() < 0) throw IOException("connection closed")
                val firstByte = ms(start)
                Outcome(
                    Status.OK,
                    getString(R.string.diag_latency_detail, dns, tcp, tls, firstByte) + "\n" + address.hostAddress
                )
            }
        }
    }

    // (e) 代理状态: connected?, the node, and the core's URL test of it
    private fun checkProxy(): Outcome {
        val service = connection.service
        if (state != BaseService.State.Connected || service == null) {
            return Outcome(Status.NONE, getString(R.string.diag_proxy_off))
        }
        val name = runCatching { service.profileName }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: ProfileManager.getProfile(DataStore.startedProfile)?.displayName()
            ?: "-"
        return try {
            val elapsed = service.urlTest()
            Outcome(Status.OK, getString(R.string.diag_proxy_ok, name, elapsed))
        } catch (e: Exception) {
            Logs.w(e)
            Outcome(Status.FAILED, getString(R.string.diag_proxy_test_failed, name, e.readableMessage))
        }
    }

    companion object {
        private const val HOST_GOOGLE = "www.google.com"
        private const val HOST_BAIDU = "www.baidu.com"
        private const val HOST_GSTATIC = "www.gstatic.com"
    }

}
