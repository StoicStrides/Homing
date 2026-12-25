package app.homing.updates

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import app.homing.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File

/**
 * Updates for our own apps, passed straight from one phone to the other over the encrypted link: whichever
 * phone has the newer version gives it to the other. Nothing is looked up online.
 */
object Updates {
    /** The apps we've made that both phones can have. Each must also be under <queries> in the manifest. */
    val APPS = linkedMapOf(
        "app.homing" to "Homing",
        "com.stoicstrides.exercitium" to "Exercitium",
        "app.filex" to "Filex",
        "com.stoicstrides.cdcase" to "CD Case",
    )
    private const val CHANNEL = "app_updates"
    private const val FIRST_ID = 700

    /** Set by the location service: an SOS, walk or live view is using the connection. */
    @Volatile var busy = false

    @Volatile private var made: UpdateEngine? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    fun engine(context: Context): UpdateEngine = made ?: synchronized(this) {
        made ?: run {
            val app = context.applicationContext
            val jobs = Channel<() -> Unit>(Channel.UNLIMITED)
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { for (job in jobs) runCatching { job() } }
            UpdateEngine(Phone(app)) { jobs.trySend(it) }.also { made = it }
        }
    }

    fun label(app: String) = APPS[app] ?: app

    /** Opens Android's installer for a fetched update. */
    fun install(context: Context, file: File): Intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.getUriForFile(context, "app.homing.files", file), APK)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    const val APK = "application/vnd.android.package-archive"

    /** An app file shared to Homing for the partner's phone, for apps this phone doesn't have itself. */
    class Shared(val app: String, val versionName: String, val version: Long, val file: File)

    /** Copies and reads [uri]; null if it isn't one of our apps. */
    fun readShared(context: Context, uri: Uri): Shared? {
        val dir = givenDir(context).also { it.mkdirs() }
        val temp = File(dir, "incoming.tmp")
        return runCatching {
            context.contentResolver.openInputStream(uri)!!.use { input -> temp.outputStream().use { input.copyTo(it) } }
            val info = context.packageManager.getPackageArchiveInfo(temp.path, 0)!!
            check(info.packageName in APPS)
            Shared(info.packageName, info.versionName.orEmpty(), info.longVersionCode, temp)
        }.getOrElse {
            temp.delete()
            null
        }
    }

    /** Keeps [shared] to give to the partner's phone. */
    fun give(context: Context, shared: Shared) {
        shared.file.renameTo(File(givenDir(context), "${shared.app}.apk"))
        engine(context).tick()
    }

    /** They changed their mind: the copy goes. */
    fun discardShared(context: Context) {
        File(givenDir(context), "incoming.tmp").delete()
    }

    private fun givenDir(context: Context) = File(context.filesDir, "updates-given")

    private class Phone(private val context: Context) : UpdateHost {
        private val packages = context.packageManager
        private val given = HashMap<String, Pair<String, UpdateSource>>()
        override val dir = File(context.filesDir, "updates").also { it.mkdirs() }

        private fun info(app: String): PackageInfo? = runCatching { packages.getPackageInfo(app, 0) }.getOrNull()

        override fun installed(): Map<String, Long> =
            APPS.keys.mapNotNull { app -> info(app)?.let { app to it.longVersionCode } }.toMap()

        override fun installedFile(app: String) = info(app)?.applicationInfo?.sourceDir?.let(::File)?.takeIf { it.canRead() }

        override fun source(app: String): UpdateSource? {
            val mine = info(app)?.let { i ->
                val a = i.applicationInfo
                // An app installed in several parts can't be passed on as one file. Ours never are.
                if (a == null || !a.splitSourceDirs.isNullOrEmpty()) null
                else UpdateSource(i.longVersionCode, i.versionName.orEmpty(), File(a.sourceDir))
            }
            val file = File(givenDir(context), "$app.apk")
            val given = if (!file.exists()) null else {
                val stamp = "${file.length()}:${file.lastModified()}"
                given[app]?.takeIf { it.first == stamp }?.second ?: packages.getPackageArchiveInfo(file.path, 0)
                    ?.let { UpdateSource(it.longVersionCode, it.versionName.orEmpty(), file) }?.also { given[app] = stamp to it }
            }
            return listOfNotNull(mine, given).maxByOrNull { it.version }
        }

        override fun unmetered() = !context.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered

        override fun busy() = busy

        override fun check(app: String, version: Long, file: File): String? {
            val flags = PackageManager.GET_SIGNING_CERTIFICATES
            val new = packages.getPackageArchiveInfo(file.path, flags) ?: return "Not a working app file"
            if (new.packageName != app || new.longVersionCode != version) return "Not the app it should be"
            val old = runCatching { packages.getPackageInfo(app, flags) }.getOrNull() ?: return "No longer installed"
            if (version <= old.longVersionCode) return "Already up to date"
            // Some Android versions can't read a file's signature here. Android checks it again when installing.
            val theirs = signers(new)
            if (theirs.isNotEmpty() && theirs != signers(old)) return "Signed with a different key"
            return null
        }

        private fun signers(info: PackageInfo) =
            info.signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()

        override fun onReady(update: Incoming) {
            val file = update.file ?: return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "New versions from your partner's phone."
                },
            )
            val id = FIRST_ID + APPS.keys.indexOf(update.app)
            val open = PendingIntent.getActivity(
                context, id, install(context, file), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            manager.notify(
                id,
                NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_homing)
                    .setContentTitle("${label(update.app)} ${update.versionName} is ready")
                    .setContentText("Tap to install")
                    .setColor(0xFFF0388F.toInt())
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build(),
            )
        }
    }
}
