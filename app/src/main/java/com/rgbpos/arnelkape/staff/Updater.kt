package com.rgbpos.arnelkape.staff

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/**
 * Self-update from GitHub Releases (public repo, no token needed).
 *
 * The newest release's tag (v1.2.3) is turned into a versionCode with the same formula as
 * app/build.gradle.kts. If it is higher than this build, the user is offered the update; the APK
 * is downloaded, its SHA-256 is checked against GitHub's digest, and it is handed to Android's
 * PackageInstaller. Android itself refuses an APK that isn't signed with this app's key.
 */
class Updater(private val activity: Activity) {

    data class Release(
        val versionName: String,
        val versionCode: Int,
        val notes: String,
        val apkUrl: String,
        val sha256: String?,
        val size: Long,
    )

    private val prefs = activity.getSharedPreferences("updater", Context.MODE_PRIVATE)
    private val updatesDir = File(activity.cacheDir, "updates")
    private var checking = false
    private var dialog: AlertDialog? = null
    private var waitingForInstallPermission: File? = null

    init {
        updatesDir.deleteRecursively() // leftovers from an earlier update
    }

    /** Called from Activity.onResume: resume an install waiting on permission, or run the periodic check. */
    fun onResume() {
        val apk = waitingForInstallPermission
        if (apk != null) {
            if (activity.packageManager.canRequestPackageInstalls()) {
                waitingForInstallPermission = null
                install(apk)
            }
            return
        }
        val last = prefs.getLong(KEY_LAST_CHECK, 0)
        if (System.currentTimeMillis() - last >= CHECK_EVERY_MS) check(manual = false)
    }

    /** [manual] = the user tapped "Check for updates": report "up to date" and errors too. */
    fun check(manual: Boolean) {
        if (checking || dialog?.isShowing == true) return
        checking = true
        if (manual) toast("Checking for updates…")
        thread(name = "update-check") {
            val result = runCatching { fetchLatest() }
            activity.runOnUiThread {
                checking = false
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess { release ->
                    prefs.edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
                    if (release != null && release.versionCode > BuildConfig.VERSION_CODE) offer(release)
                    else if (manual) toast("You have the latest version (${BuildConfig.VERSION_NAME}).")
                }.onFailure {
                    if (manual) toast("Couldn't check for updates. Check the internet connection and try again.")
                }
            }
        }
    }

    private fun fetchLatest(): Release? {
        val conn = open("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (conn.responseCode == 404) return null // no release published yet
            if (conn.responseCode != 200) throw IOException("GitHub answered ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val versionName = json.getString("tag_name").removePrefix("v")
            val versionCode = versionCodeOf(versionName) ?: return null
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (!a.getString("name").endsWith(".apk")) continue
                val digest = a.optString("digest")
                return Release(
                    versionName = versionName,
                    versionCode = versionCode,
                    notes = json.optString("body").trim(),
                    apkUrl = a.getString("browser_download_url"),
                    sha256 = digest.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(),
                    size = a.optLong("size"),
                )
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    private fun offer(release: Release) {
        val notes = release.notes.take(800).let { if (release.notes.length > 800) "$it…" else it }
        dialog = AlertDialog.Builder(activity)
            .setTitle("Update available")
            .setMessage(buildString {
                append("Version ${release.versionName} is ready. You have ${BuildConfig.VERSION_NAME}.")
                if (notes.isNotEmpty()) append("\n\nWhat's new:\n").append(notes)
            })
            .setPositiveButton("Update now") { _, _ -> download(release) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun download(release: Release) {
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
            progressTintList = ColorStateList.valueOf(MainActivity.GREEN)
        }
        val label = TextView(activity).apply { text = "Starting download…" }
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(bar)
            addView(label)
        }
        val progressDialog = AlertDialog.Builder(activity)
            .setTitle("Downloading ${release.versionName}")
            .setView(box)
            .setCancelable(false)
            .show()
        dialog = progressDialog

        thread(name = "update-download") {
            val result = runCatching {
                updatesDir.mkdirs()
                val file = File(updatesDir, "ArnelKape-Staff-${release.versionName}.apk")
                downloadTo(release, file) { pct ->
                    activity.runOnUiThread {
                        bar.isIndeterminate = false
                        bar.progress = pct
                        label.text = "$pct%"
                    }
                }
                file
            }
            activity.runOnUiThread {
                progressDialog.dismiss()
                dialog = null
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                result.onSuccess { install(it) }.onFailure { e ->
                    AlertDialog.Builder(activity)
                        .setTitle("Download failed")
                        .setMessage(
                            if (e is ChecksumException) "The downloaded file was damaged. Please try again."
                            else "Check the internet connection and try again.",
                        )
                        .setPositiveButton("Try again") { _, _ -> download(release) }
                        .setNegativeButton("Later", null)
                        .show()
                }
            }
        }
    }

    private class ChecksumException : IOException("SHA-256 mismatch")

    private fun downloadTo(release: Release, file: File, onProgress: (Int) -> Unit) {
        val conn = open(release.apkUrl) // follows GitHub's https redirect to its file host
        try {
            if (conn.responseCode != 200) throw IOException("Download answered ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: release.size
            val sha = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                file.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        sha.update(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) { lastPct = pct; onProgress(pct) }
                        }
                    }
                }
            }
            val actual = sha.digest().joinToString("") { "%02x".format(it) }
            if (release.sha256 != null && actual != release.sha256) {
                file.delete()
                throw ChecksumException()
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun install(apk: File) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            waitingForInstallPermission = apk
            dialog = AlertDialog.Builder(activity)
                .setTitle("Allow updates")
                .setMessage("Android needs your OK once so ArnelKape Staff can install its own updates.\n\nTurn on \"Allow from this source\", then come back.")
                .setPositiveButton("Open settings") { _, _ ->
                    activity.startActivity(
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")),
                    )
                }
                .setNegativeButton("Cancel") { _, _ -> waitingForInstallPermission = null }
                .show()
            return
        }
        toast("Installing update…")
        thread(name = "update-install") {
            try {
                val installer = activity.packageManager.packageInstaller
                val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                    setAppPackageName(activity.packageName)
                    setSize(apk.length())
                    if (Build.VERSION.SDK_INT >= 31) {
                        setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                    }
                }
                val sessionId = installer.createSession(params)
                installer.openSession(sessionId).use { session ->
                    session.openWrite("base.apk", 0, apk.length()).use { out ->
                        apk.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val callback = PendingIntent.getBroadcast(
                        activity, sessionId, Intent(activity, InstallResultReceiver::class.java), flags,
                    )
                    session.commit(callback.intentSender)
                }
            } catch (e: Exception) {
                activity.runOnUiThread { toast("Couldn't start the update. Please try again.") }
            }
        }
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "ArnelKapeStaff/${BuildConfig.VERSION_NAME} (Android)")
        }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    companion object {
        private const val KEY_LAST_CHECK = "lastCheck"
        private const val CHECK_EVERY_MS = 4 * 60 * 60 * 1000L // on launch, then at most every 4 hours

        /** Must match app/build.gradle.kts: 1.2.3 -> 10203. */
        fun versionCodeOf(name: String): Int? =
            Regex("""^(\d+)\.(\d{1,2})\.(\d{1,2})$""").matchEntire(name)
                ?.destructured?.let { (a, b, c) -> a.toInt() * 10000 + b.toInt() * 100 + c.toInt() }
    }
}
