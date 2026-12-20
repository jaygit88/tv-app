package uk.tvguide

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A published version of the app, from the repository's GitHub releases. */
data class Release(val versionCode: Int, val name: String, val notes: String, val apkApiUrl: String)

object Updates {
    private const val TAG = "TvGuideUpdates"
    private const val CHECK_EVERY_MS = 12 * 60 * 60 * 1000L

    /** The newest release, or null if there isn't one with an APK. */
    fun latest(): Release? {
        val json = JSONObject(get("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest", "application/vnd.github+json").use { it.readBytes() }.decodeToString())
        val code = json.optString("tag_name").removePrefix("v").toIntOrNull() ?: return null
        val assets = json.optJSONArray("assets") ?: return null
        val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
            .firstOrNull { it.optString("name").endsWith(".apk") } ?: return null
        return Release(code, json.optString("name"), json.optString("body"), apk.getString("url"))
    }

    fun isNewer(r: Release) = r.versionCode > BuildConfig.VERSION_CODE

    /** Downloads the release's APK into the app's cache. */
    fun download(context: Context, r: Release): File {
        val file = File(File(context.cacheDir, "updates").apply { mkdirs() }, "tv-guide.apk")
        // GitHub answers with a redirect to the file's storage, which must not get our token.
        val conn = open(r.apkApiUrl, "application/octet-stream", withToken = true)
        conn.instanceFollowRedirects = false
        val stream = if (conn.responseCode in 300..399) {
            val location = conn.getHeaderField("Location") ?: throw IOException("No download location")
            conn.disconnect()
            val next = open(location, "application/octet-stream", withToken = false)
            if (next.responseCode != 200) throw IOException("HTTP ${next.responseCode} downloading update")
            next.inputStream
        } else {
            if (conn.responseCode != 200) throw IOException("HTTP ${conn.responseCode} downloading update")
            conn.inputStream
        }
        stream.use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    /** Hands the APK to Android's installer, which asks the user to confirm. */
    fun install(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("tv-guide.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val status = PendingIntent.getBroadcast(
                context, id, Intent(context, InstallResultReceiver::class.java), flags,
            )
            session.commit(status.intentSender)
        }
    }

    private fun open(url: String, accept: String, withToken: Boolean = true): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "TV-Guide-app")
            if (withToken && BuildConfig.UPDATE_TOKEN.isNotEmpty()) {
                setRequestProperty("Authorization", "Bearer ${BuildConfig.UPDATE_TOKEN}")
            }
        }

    private fun get(url: String, accept: String) = open(url, accept).let { c ->
        if (c.responseCode != 200) {
            c.disconnect()
            throw IOException(
                if (c.responseCode == 404) "No releases found (the repository may be private)"
                else "HTTP ${c.responseCode} checking for updates"
            )
        }
        c.inputStream
    }

    /**
     * Checks for an update and, if there is one, offers to install it.
     * [quiet]: say nothing unless an update exists, and check at most every 12 hours.
     */
    fun checkAndOffer(activity: Activity, scope: CoroutineScope, quiet: Boolean) {
        val prefs = activity.getSharedPreferences("updates", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (quiet && now - prefs.getLong("last_check", 0) < CHECK_EVERY_MS) return
        prefs.edit().putLong("last_check", now).apply()
        if (!quiet) Toast.makeText(activity, "Checking for updates…", Toast.LENGTH_SHORT).show()

        scope.launch {
            val release = try {
                withContext(Dispatchers.IO) { latest() }
            } catch (e: Exception) {
                Log.w(TAG, "Update check failed", e)
                if (!quiet) toast(activity, "Couldn't check for updates: ${e.message}")
                return@launch
            }
            if (activity.isFinishing) return@launch
            if (release == null || !isNewer(release)) {
                if (!quiet) toast(activity, "You have the latest version (${BuildConfig.VERSION_NAME})")
                return@launch
            }
            if (quiet && prefs.getInt("skipped", 0) == release.versionCode) return@launch
            AlertDialog.Builder(activity)
                .setTitle("Update available")
                .setMessage(
                    "${release.name.ifEmpty { "Version ${release.versionCode}" }}\n" +
                        "${release.notes}\n\nYou have ${BuildConfig.VERSION_NAME}."
                )
                .setPositiveButton("Install") { _, _ -> downloadAndInstall(activity, scope, release) }
                .setNegativeButton("Not now") { _, _ -> prefs.edit().putInt("skipped", release.versionCode).apply() }
                .show()
        }
    }

    private fun downloadAndInstall(activity: Activity, scope: CoroutineScope, release: Release) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            toast(activity, "Allow TV Guide to install apps, then choose Install again")
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            try {
                activity.startActivity(intent)
            } catch (e: Exception) {
                toast(activity, "Allow it in Settings → Apps → Security & restrictions → Unknown sources → TV Guide")
            }
            activity.getSharedPreferences("updates", Context.MODE_PRIVATE).edit().remove("last_check").apply()
            return
        }
        toast(activity, "Downloading update…")
        scope.launch {
            try {
                val apk = withContext(Dispatchers.IO) { download(activity, release) }
                withContext(Dispatchers.IO) { install(activity, apk) }
            } catch (e: Exception) {
                Log.w(TAG, "Update failed", e)
                toast(activity, "Update failed: ${e.message}")
            }
        }
    }

    private fun toast(context: Context, text: String) =
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}

/** Receives the installer's progress: shows its confirmation screen, then any error. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "error $status"
                Toast.makeText(context, "Update not installed: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
