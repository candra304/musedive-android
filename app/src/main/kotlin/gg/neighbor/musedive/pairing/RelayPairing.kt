// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.pairing

import android.content.Context
import gg.neighbor.musedive.BuildConfig
import gg.neighbor.musedive.core.pairing.MacRelay
import gg.neighbor.musedive.core.pairing.PairingCheck
import gg.neighbor.musedive.core.pairing.PairingResponder
import gg.neighbor.musedive.link.MuseClient
import gg.neighbor.musedive.link.MuseLinkService
import gg.neighbor.musedive.link.OkHttpMuseHttp
import gg.neighbor.musedive.museDive
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * Pairing through a second Android phone running MuseDive Relay on the same local network.
 * The relay only transports BLE packets (same MD01 framing as the Mac relay); pairing keys,
 * the SDK token and the Muse HTTP check never leave this phone. A one-time 6-digit code,
 * shown only on this screen, gates the single accepted relay connection.
 */
class RelayPairing(context: Context) {
    private val app = context.applicationContext.museDive

    sealed class State {
        data class Waiting(val address: String, val code: String) : State()
        data object Advertising : State()
        data object Checking : State()
        data class Paired(val vm: String) : State()
        data object Failed : State()
        data object Rejected : State()
        data class Offline(val reason: String) : State()
        data object Storage : State()
    }

    suspend fun run(token: String, update: (State) -> Unit) {
        var server: ServerSocket? = null
        var socket: Socket? = null
        try {
            var reason = "HTTP"
            withTimeout(300_000) {
                val code = "%06d".format(SecureRandom().nextInt(1_000_000))
                val listener = ServerSocket(PORT)
                server = listener
                val closer = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally {
                        runCatching { socket?.close() }
                        runCatching { listener.close() }
                    }
                }
                try {
                    update(State.Waiting(localAddress(), code))
                    val accepted = withContext(Dispatchers.IO) { acceptRelay(listener, code) }
                    socket = accepted
                    val peer = PairingResponder(PairingResponder.newSession(token, BuildConfig.VERSION_NAME), token)
                    val result = withContext(Dispatchers.IO) {
                        MacRelay(peer).serve(accepted.getInputStream(), accepted.getOutputStream(), {
                            update(State.Advertising)
                        }) { record ->
                            update(State.Checking)
                            val client = MuseClient.okHttp.newBuilder()
                                .callTimeout(8, TimeUnit.SECONDS)
                                .followRedirects(false)
                                .build()
                            val http = OkHttpMuseHttp(client) { error ->
                                reason = when (error) {
                                    is java.net.UnknownHostException -> "DNS"
                                    is javax.net.ssl.SSLException -> "TLS"
                                    is java.io.InterruptedIOException -> "timeout"
                                    is java.net.ConnectException -> "TCP"
                                    else -> "I/O"
                                }
                            }
                            when (val checked = PairingCheck.verify(record, BuildConfig.VERSION_NAME, PairingCheck.retryReads(http))) {
                                is PairingCheck.Result.NoNetwork -> MacRelay.Result.OFFLINE
                                is PairingCheck.Result.AuthFailed -> MacRelay.Result.REJECTED
                                is PairingCheck.Result.Ok -> {
                                    if (!runCatching { app.pairing.saveNew(checked.record) }.getOrDefault(false)) {
                                        MacRelay.Result.STORAGE_ERROR
                                    } else {
                                        update(State.Paired(checked.vmName))
                                        MuseLinkService.instance?.restartLink()
                                        MacRelay.Result.SAVED
                                    }
                                }
                            }
                        }
                    }
                    when (result) {
                        MacRelay.Result.SAVED -> Unit
                        MacRelay.Result.REJECTED -> update(State.Rejected)
                        MacRelay.Result.OFFLINE -> update(State.Offline(reason))
                        MacRelay.Result.STORAGE_ERROR -> update(State.Storage)
                    }
                } finally {
                    closer.cancel()
                }
            }
        } catch (_: TimeoutCancellationException) {
            update(State.Failed)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            update(State.Failed)
        } finally {
            runCatching { socket?.close() }
            runCatching { server?.close() }
        }
    }

    /** One relay only: a wrong code burns one of three tries, then the session is dead. */
    private fun acceptRelay(listener: ServerSocket, code: String): Socket {
        var tries = 0
        while (true) {
            val candidate = listener.accept()
            candidate.soTimeout = 180_000
            val hello = ByteArray(HELLO_BYTES)
            val read = runCatching {
                var offset = 0
                val input = candidate.getInputStream()
                while (offset < hello.size) {
                    val n = input.read(hello, offset, hello.size - offset)
                    if (n < 0) break
                    offset += n
                }
                offset
            }.getOrDefault(0)
            val expected = ("MDR1" + code).toByteArray(Charsets.US_ASCII)
            val ok = read == hello.size && MessageDigest.isEqual(hello, expected)
            runCatching {
                candidate.getOutputStream().write(if (ok) "OK\n".toByteArray() else "NO\n".toByteArray())
                candidate.getOutputStream().flush()
            }
            if (ok) return candidate
            candidate.close()
            if (++tries >= 3) throw IllegalStateException("relay code")
        }
    }

    private fun localAddress(): String {
        val interfaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull()
        while (interfaces != null && interfaces.hasMoreElements()) {
            val addresses = interfaces.nextElement().inetAddresses
            while (addresses.hasMoreElements()) {
                val address = addresses.nextElement()
                if (address is Inet4Address && address.isSiteLocalAddress && !address.isLoopbackAddress) {
                    return address.hostAddress ?: continue
                }
            }
        }
        return "?"
    }

    companion object {
        const val PORT = 47653
        private const val HELLO_BYTES = 10
    }
}
