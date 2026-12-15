package com.exio.inkleaf.plugin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.ms.square.debugoverlay.extension.okhttp.DebugOverlayNetworkInterceptor
import com.ms.square.debugoverlay.model.NetworkRequest
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlinx.coroutines.flow.StateFlow
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.dnsoverhttps.DnsOverHttps

/** Network boundary shared by plugin-controlled requests. */
internal object PluginNetworkPolicy {
    private val debugOverlayInterceptor = DebugOverlayNetworkInterceptor(maxBodySize = 0L)

    fun diagnosticRequests(): List<String> =
        (debugOverlayInterceptor.requests as? StateFlow<List<NetworkRequest>>)?.value.orEmpty().map { request ->
            "${java.time.Instant.ofEpochMilli(request.timestampMs)} ${request.method} " +
                "${request.statusCode ?: "failed"} ${request.durationMs}ms"
        }

    /** 插件流量的默认解析器：系统 DNS 优先，失败/空答案/私网回答时走 DoH 兜底。 DoH 端点用 IP 字面量，避免 bootstrap 解析本身被污染。 */
    private val dohFallbackDns: Dns by lazy { DohFallbackDns(Dns.SYSTEM, dohResolver) }
    private val dohResolver: Dns by lazy {
        DnsOverHttps.Builder()
            .client(
                OkHttpClient.Builder()
                    .callTimeout(DOH_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build()
            )
            .url(DOH_RESOLVER_URL.toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName(DOH_BOOTSTRAP_HOST_PRIMARY),
                InetAddress.getByName(DOH_BOOTSTRAP_HOST_SECONDARY),
            )
            .build()
    }

    fun createCallFactory(
        context: Context?,
        client: OkHttpClient,
        followSslRedirects: Boolean,
    ): Call.Factory {
        val builder =
            client.newBuilder().dns(dohFallbackDns).addInterceptor(debugOverlayInterceptor)
        val policyBuilder =
            builder
                .addInterceptor(hostValidationInterceptor())
                .proxy(null)
                .proxySelector(validatingProxySelector())
                .followRedirects(client.followRedirects)
                .followSslRedirects(client.followSslRedirects && followSslRedirects)
        if (context != null) {
            val appContext = context.applicationContext ?: context
            appContext.getSystemService(ConnectivityManager::class.java)?.let { connectivityManager
                ->
                policyBuilder.addInterceptor(VpnNetworkInterceptor(connectivityManager))
            }
        }
        return policyBuilder.build()
    }

    internal fun requirePublicUrlHost(hostname: String) {
        if (!IP_LITERAL_PATTERN.matches(hostname)) return
        if (!isPublicAddress(InetAddress.getByName(hostname))) {
            throw UnknownHostException("Blocked non-public network destination: $hostname")
        }
    }

    internal fun requirePublicAddresses(
        hostname: String,
        addresses: List<InetAddress>,
        allowVpnFakeIp: Boolean = false,
    ): List<InetAddress> {
        // Fake-IP VPNs map public hostnames into the RFC 2544 benchmark range and route those
        // addresses through their tunnel. Keep the exception limited to active VPN lookups and
        // hostname-based requests so the DNS filter stays strict for every other private answer.
        val acceptVpnFakeIp = allowVpnFakeIp && !IP_LITERAL_PATTERN.matches(hostname)
        val allowedAddresses = addresses.filter { address ->
            isPublicAddress(address) || (acceptVpnFakeIp && isBenchmarkIpv4Address(address))
        }
        if (allowedAddresses.isEmpty()) {
            throw UnknownHostException("Blocked non-public network destination: $hostname")
        }
        return allowedAddresses
    }

    internal fun isPublicAddress(address: InetAddress): Boolean =
        when (address) {
            is Inet4Address -> isPublicIpv4(address.address)
            is Inet6Address -> isPublicIpv6(address.address)
            else -> false
        }

    internal fun areValidHttpHeaders(headers: Map<String, String>): Boolean =
        headers.size <= MAX_HEADER_COUNT &&
            headers.keys.all {
                it.isNotBlank() &&
                    it.length <= MAX_HEADER_NAME_LENGTH &&
                    HEADER_NAME_PATTERN.matches(it)
            } &&
            headers.values.all { value ->
                value.length <= MAX_HEADER_VALUE_LENGTH &&
                    value.all { it == '\t' || it in '\u0020'..'\u007e' }
            }

    private fun vpnDns(
        connectivityManager: ConnectivityManager,
        network: Network,
    ): Dns =
        object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (activeVpnNetwork(connectivityManager) != network) {
                    throw UnknownHostException("VPN changed during DNS lookup: $hostname")
                }
                val addresses = network.getAllByName(hostname).toList()
                if (activeVpnNetwork(connectivityManager) != network) {
                    throw UnknownHostException("VPN changed during DNS lookup: $hostname")
                }
                return requirePublicAddresses(hostname, addresses, allowVpnFakeIp = true)
            }
        }

    private fun activeVpnNetwork(connectivityManager: ConnectivityManager): Network? {
        val activeNetwork = connectivityManager.activeNetwork ?: return null
        val isVpn =
            connectivityManager
                .getNetworkCapabilities(activeNetwork)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        return activeNetwork.takeIf { isVpn }
    }

    private fun validatingProxySelector(
        connectivityManager: ConnectivityManager? = null,
        network: Network? = null,
    ): ProxySelector =
        object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> {
                if (
                    connectivityManager != null &&
                        network != null &&
                        activeVpnNetwork(connectivityManager) != network
                ) {
                    throw UnknownHostException("VPN changed before connection: ${uri.host}")
                }
                val hostname =
                    uri.host?.removeSurrounding("[", "]")
                        ?: throw UnknownHostException("Missing network destination")
                requirePublicUrlHost(hostname)
                return listOf(Proxy.NO_PROXY)
            }

            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        }

    private class VpnNetworkInterceptor(private val connectivityManager: ConnectivityManager) :
        Interceptor {
        @Volatile private var binding: VpnBinding? = null

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            val network = activeVpnNetwork(connectivityManager) ?: return chain.proceed(request)
            val binding = bindingFor(network)
            if (activeVpnNetwork(connectivityManager) != network) {
                throw UnknownHostException("VPN changed before request: ${request.url.host}")
            }
            return chain
                .withDns(binding.dns)
                .withProxySelector(binding.proxySelector)
                .withSocketFactory(binding.socketFactory)
                .proceed(request)
        }

        private fun bindingFor(network: Network): VpnBinding =
            binding?.takeIf { it.network == network }
                ?: synchronized(this) {
                    binding?.takeIf { it.network == network }
                        ?: VpnBinding(
                                network = network,
                                dns = vpnDns(connectivityManager, network),
                                proxySelector =
                                    validatingProxySelector(connectivityManager, network),
                                socketFactory = network.socketFactory,
                            )
                            .also { binding = it }
                }
    }

    private data class VpnBinding(
        val network: Network,
        val dns: Dns,
        val proxySelector: ProxySelector,
        val socketFactory: SocketFactory,
    )

    private fun hostValidationInterceptor(): Interceptor = Interceptor { chain ->
        requirePublicUrlHost(chain.request().url.host)
        chain.proceed(chain.request())
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        val third = bytes[2].toInt() and 0xff
        return when {
            first == 0 -> false
            first == 10 -> false
            first == 100 && second in 64..127 -> false
            first == 127 -> false
            first == 169 && second == 254 -> false
            first == 172 && second in 16..31 -> false
            first == 192 && second == 0 && third == 0 -> false
            first == 192 && second == 0 && third == 2 -> false
            first == 192 && second == 88 && third == 99 -> false
            first == 192 && second == 168 -> false
            first == 198 && second in 18..19 -> false
            first == 198 && second == 51 && third == 100 -> false
            first == 203 && second == 0 && third == 113 -> false
            first >= 224 -> false
            else -> true
        }
    }

    private fun isBenchmarkIpv4Address(address: InetAddress): Boolean {
        if (address !is Inet4Address) return false
        val bytes = address.address
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        return first == 198 && second in 18..19
    }

    private fun isPublicIpv6(bytes: ByteArray): Boolean {
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        val third = bytes[2].toInt() and 0xff
        val fourth = bytes[3].toInt() and 0xff

        // Only global unicast space is eligible. Explicitly reject special-use ranges inside it.
        if ((first and 0xe0) != 0x20) return false
        if (first == 0x20 && second == 0x01) {
            if (third == 0x00 && fourth == 0x00) return false // Teredo
            if (third == 0x00 && fourth == 0x02) return false // Benchmarking
            if (third == 0x00 && ((fourth and 0xf0) == 0x10 || (fourth and 0xf0) == 0x20)) {
                return false // ORCHID
            }
            if (third == 0x0d && fourth == 0xb8) return false // Documentation
        }
        if (first == 0x20 && second == 0x02) return false // 6to4
        if (first == 0x3f && second == 0xff && (third and 0xf0) == 0x00) return false
        return true
    }

    private const val DOH_RESOLVER_URL = "https://1.1.1.1/dns-query"
    private const val DOH_BOOTSTRAP_HOST_PRIMARY = "1.1.1.1"
    private const val DOH_BOOTSTRAP_HOST_SECONDARY = "1.0.0.1"
    private const val DOH_CALL_TIMEOUT_SECONDS = 4L
    private const val MAX_HEADER_COUNT = 64
    private const val MAX_HEADER_NAME_LENGTH = 256
    private const val MAX_HEADER_VALUE_LENGTH = 16 * 1024
    private val IP_LITERAL_PATTERN = Regex("^(?:[0-9a-fA-F]*:[0-9a-fA-F:.]*|[0-9.]+)$")
    private val HEADER_NAME_PATTERN = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")
}
