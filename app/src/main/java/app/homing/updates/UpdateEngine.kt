package app.homing.updates

import app.homing.transport.BulkPeer
import app.homing.transport.WireMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile

/** A version of an app this phone can give the partner's. */
class UpdateSource(val version: Long, val versionName: String, val file: File)

/** An update on its way to this phone. */
data class Incoming(
    val app: String,
    val version: Long,
    val versionName: String,
    val stage: Stage,
    /** Bytes that had to come from the partner (the rest was already here), and how many have. */
    val needed: Long = 0,
    val got: Long = 0,
    /** The finished file, once [stage] is READY. */
    val file: File? = null,
    val problem: String? = null,
) {
    enum class Stage { WAITING, NEEDS_WIFI, GETTING, READY, FAILED }
}

/** An update the partner's phone doesn't have yet. */
data class Outgoing(val app: String, val versionName: String, val lastAsked: Long = 0)

data class UpdateState(val incoming: List<Incoming> = emptyList(), val outgoing: List<Outgoing> = emptyList())

/** What the engine needs from the phone it runs on. */
interface UpdateHost {
    /** Which of our apps are installed, with their version codes. */
    fun installed(): Map<String, Long>
    fun installedFile(app: String): File?
    fun source(app: String): UpdateSource?
    val dir: File
    fun unmetered(): Boolean

    /** An SOS, walk or live sharing needs the connection. */
    fun busy(): Boolean

    /** Null if [file] really is a newer [app], signed like the one installed; otherwise what's wrong. */
    fun check(app: String, version: Long, file: File): String?
    fun onReady(update: Incoming)
}

/**
 * Keeps our apps the same on both phones. Each phone says which it has; whichever has a newer one offers
 * it, and the other fetches the pieces it's missing (see [Chunks]) and checks the result. Installing is
 * always the person's choice, and Android itself refuses an update signed with a different key.
 *
 * Everything runs on [run], one job at a time, so nothing here needs locking.
 */
class UpdateEngine(
    private val host: UpdateHost,
    private val clock: () -> Long = System::currentTimeMillis,
    private val run: (() -> Unit) -> Unit,
) : BulkPeer {
    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private class Prepared(val source: UpdateSource, val stamp: String, val sha256: ByteArray, val offsets: LongArray, val chunks: List<Chunk>)

    private class Get(val offer: WireMessage.UpdateOffer, val versionName: String) {
        val list = ArrayList<Chunk>()
        var listAskedAt = 0L
        var assembly: Assembly? = null
        var needed = 0L
        val asked = HashMap<Int, Long>()
        var now = false
        var file: File? = null
        var problem: String? = null

        /** Pieces, or whole files, that arrived wrong and were asked for again. */
        var bad = 0

        fun startOver() {
            list.clear()
            listAskedAt = 0
            assembly = null
            needed = 0
            asked.clear()
        }
    }

    private var send: ((WireMessage) -> Unit)? = null
    private var partner: Map<String, Long>? = null
    private var told: Map<String, Long>? = null
    private val offered = HashMap<String, Long>()
    private val prepared = HashMap<String, Prepared>()
    private val outgoing = LinkedHashMap<String, Outgoing>()
    private val gets = LinkedHashMap<String, Get>()

    init {
        run { restore() }
    }

    override fun onConnected(send: (WireMessage) -> Unit) = run {
        this.send = send
        partner = null
        offered.clear()
        gets.values.forEach { it.asked.clear(); it.listAskedAt = 0 }
        tellVersions()
    }

    override fun onDisconnected(send: (WireMessage) -> Unit) = run {
        if (this.send === send) {
            this.send = null
            publish()
        }
    }

    override fun onMessage(message: WireMessage) = run {
        when (message) {
            is WireMessage.AppVersions -> {
                partner = message.apps.toMap()
                offerNewer()
            }
            is WireMessage.UpdateOffer -> onOffer(message)
            is WireMessage.UpdateAsk -> onAsk(message)
            is WireMessage.UpdateList -> onList(message)
            is WireMessage.UpdateChunk -> onChunk(message)
            else -> Unit
        }
    }

    /** Every so often: notices apps updated on this phone, Wi-Fi coming back, and answers that never came. */
    fun tick() = run {
        forgetInstalled()
        if (send != null) {
            if (host.installed() != told) tellVersions()
            offerNewer()
        }
        pump()
    }

    /** Fetch [app] now, on mobile data if need be; or try again, if it went wrong. */
    fun getNow(app: String) = run {
        gets[app]?.let {
            it.now = true
            if (it.problem != null) {
                it.problem = null
                it.bad = 0
                it.startOver()
            }
        }
        pump()
    }

    // --- Giving ---

    private fun tellVersions() {
        val mine = host.installed()
        told = mine
        tell(WireMessage.AppVersions(mine.toList()))
    }

    private fun offerNewer() {
        val theirs = partner ?: return
        for ((app, version) in theirs) {
            val source = host.source(app)
            if (source == null || source.version <= version) {
                outgoing -= app
                continue
            }
            if (offered[app] == source.version) continue
            val p = prepare(app, source) ?: continue
            offered[app] = source.version
            outgoing[app] = Outgoing(app, source.versionName)
            tell(WireMessage.UpdateOffer(app, source.version, source.versionName, p.offsets.last(), p.sha256, p.chunks.size))
        }
        publish()
    }

    private fun prepare(app: String, source: UpdateSource): Prepared? {
        val stamp = "${source.file.path}:${source.file.length()}:${source.file.lastModified()}"
        prepared[app]?.let { if (it.stamp == stamp) return it }
        return runCatching {
            val chunks = ArrayList<Chunk>()
            val sha = Chunks.scan(source.file) { _, c -> chunks += c }
            val offsets = LongArray(chunks.size + 1)
            for (i in chunks.indices) offsets[i + 1] = offsets[i] + chunks[i].length
            Prepared(source, stamp, sha, offsets, chunks).also { prepared[app] = it }
        }.getOrNull()
    }

    private fun onAsk(ask: WireMessage.UpdateAsk) {
        val p = prepared[ask.app]?.takeIf { it.source.version == ask.version } ?: return
        // My mobile data counts too, unless they chose not to wait. They'll ask again.
        if (host.busy() || (!ask.now && !host.unmetered())) return
        outgoing[ask.app]?.let { outgoing[ask.app] = it.copy(lastAsked = clock()) }
        if (ask.listFrom >= 0) {
            val from = ask.listFrom.coerceAtMost(p.chunks.size)
            tell(WireMessage.UpdateList(ask.app, ask.version, from, p.chunks.subList(from, minOf(from + WireMessage.MAX_LIST, p.chunks.size))))
        } else {
            runCatching {
                RandomAccessFile(p.source.file, "r").use { file ->
                    for (i in ask.chunks) {
                        if (i !in p.chunks.indices) continue
                        val data = ByteArray(p.chunks[i].length)
                        file.seek(p.offsets[i])
                        file.readFully(data)
                        tell(WireMessage.UpdateChunk(ask.app, ask.version, i, data))
                    }
                }
            }
        }
        publish()
    }

    // --- Getting ---

    private fun onOffer(offer: WireMessage.UpdateOffer) {
        val have = host.installed()[offer.app] ?: return
        if (offer.version <= have || offer.size !in 1..MAX_SIZE || offer.chunks !in 1..MAX_CHUNKS) return
        val known = gets[offer.app]
        if (known != null) {
            // Already fetching, fetched or refused this one, or something newer.
            if (known.offer.version > offer.version) return
            if (known.offer.version == offer.version && known.offer.sha256.contentEquals(offer.sha256)) return pump()
        }
        // An unfinished older version is no use now. (A finished one can be installed until this one's ready.)
        host.dir.listFiles()?.filter { it.name.startsWith("${offer.app}~") && it.name.endsWith(".part") && it.name != partName(offer) }?.forEach { it.delete() }
        gets[offer.app] = Get(offer, clean(offer.versionName))
        pump()
    }

    private fun onList(message: WireMessage.UpdateList) {
        val get = gets[message.app]?.takeIf { it.offer.version == message.version && it.assembly == null } ?: return
        if (message.from != get.list.size) return
        get.list += message.chunks
        get.listAskedAt = 0
        if (get.list.size >= get.offer.chunks) {
            if (get.list.size != get.offer.chunks || get.list.any { it.length !in 1..Chunks.MAX } ||
                get.list.sumOf { it.length.toLong() } != get.offer.size
            ) {
                return fail(get, "Didn't arrive properly")
            }
            if (host.dir.usableSpace < get.offer.size * 2) return fail(get, "Not enough space")
            val assembly = Assembly(File(host.dir, partName(get.offer)), get.list)
            runCatching { assembly.prepare(host.installedFile(get.offer.app)) }.onFailure { return fail(get, COULDNT_SAVE) }
            get.assembly = assembly
            get.needed = assembly.missingBytes
        }
        pump()
    }

    private fun onChunk(message: WireMessage.UpdateChunk) {
        val get = gets[message.app]?.takeIf { it.offer.version == message.version } ?: return
        val assembly = get.assembly ?: return
        get.asked -= message.index
        val right = runCatching { assembly.put(message.index, message.data) }.getOrElse { return fail(get, COULDNT_SAVE) }
        // A damaged piece is simply asked for again, within reason.
        if (!right && ++get.bad > MAX_BAD) return fail(get, "Didn't arrive properly")
        pump()
    }

    /** Moves the first unfinished update along: asks for whatever is next, if now's a good time. */
    private fun pump() {
        val get = gets.values.firstOrNull { it.file == null && it.problem == null }
        if (get != null) {
            val assembly = get.assembly
            val now = clock()
            if (assembly?.done == true) {
                finish(get, assembly)
                return pump()
            }
            if (send != null && !host.busy() && (get.now || host.unmetered())) {
                val offer = get.offer
                if (assembly == null) {
                    if (now - get.listAskedAt > ANSWER_MS) {
                        get.listAskedAt = now
                        tell(WireMessage.UpdateAsk(offer.app, offer.version, get.list.size, emptyList(), get.now))
                    }
                } else {
                    get.asked.values.removeAll { now - it > ANSWER_MS }
                    if (get.asked.size <= WINDOW / 2) {
                        val next = assembly.next(WINDOW - get.asked.size, get.asked.keys)
                        next.forEach { get.asked[it] = now }
                        if (next.isNotEmpty()) tell(WireMessage.UpdateAsk(offer.app, offer.version, -1, next, get.now))
                    }
                }
            }
        }
        publish()
    }

    private fun finish(get: Get, assembly: Assembly) {
        val offer = get.offer
        val part = File(host.dir, partName(offer))
        if (assembly.size != offer.size || !Chunks.sha256(part).contentEquals(offer.sha256)) {
            part.delete()
            // Once more from the start; twice wrong isn't chance.
            if (++get.bad > 1) return fail(get, "Didn't arrive properly")
            return get.startOver()
        }
        host.check(offer.app, offer.version, part)?.let { problem ->
            part.delete()
            return fail(get, problem)
        }
        val file = File(host.dir, "${offer.app}~${offer.version}~${get.versionName}.apk")
        if (!part.renameTo(file)) return fail(get, COULDNT_SAVE)
        host.dir.listFiles()?.filter { it.name.startsWith("${offer.app}~") && it.name != file.name }?.forEach { it.delete() }
        get.file = file
        publish()
        host.onReady(incoming(get))
    }

    private fun fail(get: Get, problem: String) {
        get.problem = problem
        publish()
    }

    /** Updates fetched before Homing last restarted. */
    private fun restore() {
        val installed = host.installed()
        host.dir.mkdirs()
        host.dir.listFiles()?.filter { it.name.endsWith(".apk") }?.forEach { file ->
            val (app, version, name) = file.name.removeSuffix(".apk").split('~').takeIf { it.size == 3 } ?: return@forEach
            val v = version.toLongOrNull() ?: return@forEach
            val have = installed[app]
            if (have == null || v <= have || v < (gets[app]?.offer?.version ?: 0)) {
                file.delete()
            } else {
                gets[app] = Get(WireMessage.UpdateOffer(app, v, name, file.length(), Chunks.sha256(file), 0), name).also { it.file = file }
            }
        }
        publish()
    }

    private fun forgetInstalled() {
        val installed = host.installed()
        gets.values.removeAll { get ->
            val have = installed[get.offer.app]
            (have == null || have >= get.offer.version).also { if (it) { get.file?.delete(); File(host.dir, partName(get.offer)).delete() } }
        }
        // An older one that was ready, and has been installed while a newer one is on its way.
        host.dir.listFiles()?.forEach { file ->
            val (app, version) = file.name.split('~').takeIf { it.size == 3 } ?: return@forEach
            if ((version.toLongOrNull() ?: return@forEach) <= (installed[app] ?: 0)) file.delete()
        }
    }

    private fun tell(message: WireMessage) {
        val s = send ?: return
        // A failed send means the connection has gone; onDisconnected follows.
        runCatching { s(message) }
    }

    private fun incoming(get: Get): Incoming {
        val stage = when {
            get.problem != null -> Incoming.Stage.FAILED
            get.file != null -> Incoming.Stage.READY
            !get.now && !host.unmetered() -> Incoming.Stage.NEEDS_WIFI
            get.assembly != null && send != null -> Incoming.Stage.GETTING
            else -> Incoming.Stage.WAITING
        }
        val left = get.assembly?.missingBytes ?: 0
        return Incoming(get.offer.app, get.offer.version, get.versionName, stage, get.needed, get.needed - left, get.file, get.problem)
    }

    private fun publish() {
        _state.value = UpdateState(gets.values.map(::incoming), outgoing.values.toList())
    }

    private fun partName(offer: WireMessage.UpdateOffer) = "${offer.app}~${offer.version}.part"

    companion object {
        private const val WINDOW = 12
        private const val ANSWER_MS = 60_000L
        private const val MAX_BAD = 3
        private const val COULDNT_SAVE = "Couldn't save it"
        private const val MAX_SIZE = 400L * 1024 * 1024
        private const val MAX_CHUNKS = 60_000

        /** Version names come from the other phone and go in a file name. */
        fun clean(name: String) = name.filter { it.isLetterOrDigit() || it in ".-_ " }.trim('.', ' ').take(30).ifEmpty { "new" }
    }
}
