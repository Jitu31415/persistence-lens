package com.persistencelens.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.UnknownHostException

enum class DnsStatus {
    SAFE,
    MISCONFIGURED,
    NOT_FILTERING,
    OFFLINE
}

data class DnsCheckResult(
    val status: DnsStatus,
    val detail: String
) {
    val isSafe: Boolean
        get() = status == DnsStatus.SAFE
}

object DnsChecker {

    @Volatile
    var isDnsVerifiedSafe: Boolean = false

    private const val CONFIG_GRANT_MS = 180_000L
    private const val CONFIG_COOLDOWN_MS = 600_000L

    @Volatile
    private var configuringUntil = 0L

    @Volatile
    private var lastGrantStart = 0L

    /**
     * True while a time-boxed DNS setup grant is active (pauses the capture and coercion loops).
     * Setting true grants CONFIG_GRANT_MS. Once the guard is running, a new grant is refused until
     * CONFIG_COOLDOWN_MS after the previous one started. Setting false revokes the grant.
     */
    var isConfiguringDns: Boolean
        get() = DeviceClock.elapsedMs() < configuringUntil
        set(value) {
            val now = DeviceClock.elapsedMs()
            when {
                !value -> configuringUntil = 0L
                now < configuringUntil -> Unit
                ScanEngine.isActive &&
                        lastGrantStart != 0L && now - lastGrantStart < CONFIG_COOLDOWN_MS -> Unit
                else -> {
                    lastGrantStart = now
                    configuringUntil = now + CONFIG_GRANT_MS
                }
            }
        }

    private val defaultAllowedPrivateDnsHosts = setOf("familyshield.opendns.com")

    val allowedHosts: Set<String> get() = defaultAllowedPrivateDnsHosts

    private val knownBlockIps = setOf(
        "0.0.0.0",
        "127.0.0.1",
        "146.112.61.106",
        "146.112.61.107",
        "208.67.222.222",
        "208.67.220.220"
    )

    private const val LOOKUP_TIMEOUT_MS = 4_000L

    // Detached scope: a blocked native lookup cannot be cancelled, so it must not hold a caller's scope open.
    private val lookupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private sealed class Lookup {
        class Ok(val addresses: Array<InetAddress>) : Lookup()
        object NxDomain : Lookup()
        class Failed(val message: String) : Lookup()
        object TimedOut : Lookup()
    }

    /** DNS lookup that gives up after [LOOKUP_TIMEOUT_MS]; InetAddress.getAllByName has no timeout of its own. */
    private suspend fun resolve(host: String): Lookup {
        val job = lookupScope.async {
            try {
                Lookup.Ok(InetAddress.getAllByName(host))
            } catch (_: UnknownHostException) {
                Lookup.NxDomain
            } catch (e: Exception) {
                Lookup.Failed(e.message ?: "unknown")
            }
        }
        val result = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { job.await() }
        if (result == null) job.cancel()
        return result ?: Lookup.TimedOut
    }

    suspend fun checkSafeDns(
        context: Context,
        canaryDomain: String = "pornhub.com",
        reachabilityHost: String = "dns.google",
        allowedPrivateDnsHosts: Set<String> = defaultAllowedPrivateDnsHosts
    ): DnsCheckResult {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val activeNetwork = cm?.activeNetwork
        val caps = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val linkProperties = activeNetwork?.let { cm.getLinkProperties(it) }

        if (activeNetwork == null || linkProperties == null ||
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true
        ) {
            return DnsCheckResult(DnsStatus.OFFLINE, "No active network connection with internet capability.")
        }

        val privateDnsHost = linkProperties.privateDnsServerName?.trim()?.lowercase()
        val normalizedAllowed = allowedPrivateDnsHosts.map { it.trim().lowercase() }.toSet()

        if (!linkProperties.isPrivateDnsActive || privateDnsHost.isNullOrEmpty() || privateDnsHost !in normalizedAllowed) {
            return DnsCheckResult(
                DnsStatus.MISCONFIGURED,
                "Private DNS active=${linkProperties.isPrivateDnsActive}, host=${privateDnsHost ?: "none"} (expected: $normalizedAllowed)."
            )
        }

        // Strict Private DNS whose server cannot be reached leaves the network unvalidated. Fail fast
        // instead of waiting for lookups to time out.
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            return DnsCheckResult(
                DnsStatus.OFFLINE,
                "Connected, but Android hasn't validated internet access (no internet, or $privateDnsHost is unreachable on this network)."
            )
        }

        when (val reach = resolve(reachabilityHost)) {
            is Lookup.Ok -> Unit
            Lookup.TimedOut -> return DnsCheckResult(DnsStatus.OFFLINE, "Reachability lookup for $reachabilityHost timed out.")
            Lookup.NxDomain -> return DnsCheckResult(DnsStatus.OFFLINE, "Reachability lookup for $reachabilityHost failed (NXDOMAIN).")
            is Lookup.Failed -> return DnsCheckResult(DnsStatus.OFFLINE, "Reachability lookup for $reachabilityHost failed: ${reach.message}.")
        }

        return when (val canary = resolve(canaryDomain)) {
            is Lookup.Ok -> {
                val addresses = canary.addresses
                val allBlocked = addresses.isNotEmpty() && addresses.all { addr ->
                    val ip = addr.hostAddress ?: return@all false
                    ip in knownBlockIps || addr.isLoopbackAddress || addr.isAnyLocalAddress
                }
                if (allBlocked) {
                    DnsCheckResult(DnsStatus.SAFE, "Canary $canaryDomain sinkholed/blocked.")
                } else {
                    DnsCheckResult(
                        DnsStatus.NOT_FILTERING,
                        "Canary $canaryDomain resolved to ${addresses.joinToString { it.hostAddress ?: "?" }}."
                    )
                }
            }
            Lookup.NxDomain -> DnsCheckResult(DnsStatus.SAFE, "Canary $canaryDomain blocked (NXDOMAIN).")
            Lookup.TimedOut -> DnsCheckResult(DnsStatus.OFFLINE, "Canary lookup for $canaryDomain timed out; couldn't verify.")
            is Lookup.Failed -> DnsCheckResult(DnsStatus.NOT_FILTERING, "Canary probe error for $canaryDomain: ${canary.message}.")
        }
    }
}