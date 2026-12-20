package app.homing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Checks that only the transport code can use the network, and that the map style has no web
 * addresses. Together with the build's library allowlist (verifyPrivacy), this keeps Homing's
 * promise: data goes only to the partner's phone.
 */
class PrivacyTest {
    private val sourceRoot = File("src/main/java/app/homing")
    private val networkApis = listOf(
        "java.net.Socket", "java.net.ServerSocket", "java.net.URL", "java.net.HttpURLConnection",
        "java.net.DatagramSocket", "javax.net.", "okhttp3.", "java.net.InetSocketAddress", "android.net.http",
        // Texts are a network too: only the transport code may send them, and only to the partner.
        "android.telephony.SmsManager",
    )
    /** The only files allowed to touch the network: Tor, emergency texts and the encrypted link, and the map's network block. */
    private val allowed = setOf("transport", "map/MapNetwork.kt")

    @Test
    fun onlyTheTransportCodeUsesTheNetwork() {
        assertTrue("Source folder not found from ${File(".").absolutePath}", sourceRoot.isDirectory)
        val offenders = sourceRoot.walkTopDown().filter { it.extension == "kt" }.mapNotNull { file ->
            val rel = file.relativeTo(sourceRoot).invariantSeparatorsPath
            if (allowed.any { rel == it || rel.startsWith("$it/") }) return@mapNotNull null
            val text = file.readText()
            networkApis.filter { text.contains(it) }.takeIf { it.isNotEmpty() }?.let { "$rel uses $it" }
        }.toList()
        assertEquals(emptyList<String>(), offenders)
    }

    @Test
    fun theMapStyleHasNoWebAddresses() {
        val style = File("src/main/assets/map/style.json").readText()
        assertTrue(!style.contains("http://") && !style.contains("https://"))
    }
}
