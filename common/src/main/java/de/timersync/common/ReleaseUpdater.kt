package de.timersync.common

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Manual updater: looks for the newest GitHub release that carries an APK
 * named `<assetPrefix>-<version>.apk`, downloads it and hands it to the
 * Android package installer. Android always asks the user to confirm; the
 * installer itself rejects APKs signed with a different key.
 */
object ReleaseUpdater {
    private val executor = Executors.newSingleThreadExecutor()

    private data class ReleaseAsset(val tag: String, val downloadUrl: String)

    /**
     * @param assetPrefix `phone` or `watch`, matching the release asset names.
     * @param status receives German status messages on the UI thread.
     */
    fun check(activity: Activity, assetPrefix: String, status: (String) -> Unit) {
        status("Suche nach veröffentlichten Updates …")
        val appContext = activity.applicationContext
        executor.execute {
            fun post(message: String) = activity.runOnUiThread { status(message) }
            val apkFile = File(appContext.cacheDir, "$assetPrefix-update.apk")
            try {
                val asset = findNewestAsset(assetPrefix)
                if (asset == null) {
                    post("Kein passendes APK-Release gefunden.")
                    return@execute
                }

                val installedInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
                val installedName = installedInfo.versionName.orEmpty()
                // Skip the download if the tag already shows that nothing newer exists.
                if (AppVersion.isNewer(asset.tag, installedName) == false) {
                    post("Du hast bereits die aktuelle Version ($installedName).")
                    return@execute
                }

                download(asset.downloadUrl, apkFile)

                val archive = appContext.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
                    ?: throw IllegalStateException("Die heruntergeladene APK ist ungültig.")
                if (archive.packageName != appContext.packageName) {
                    throw IllegalStateException("Das Release enthält nicht die App für dieses Gerät.")
                }
                if (versionCodeOf(archive) <= versionCodeOf(installedInfo)) {
                    apkFile.delete()
                    post("Du hast bereits die aktuelle Version ($installedName).")
                    return@execute
                }

                if (Build.VERSION.SDK_INT >= 26 && !appContext.packageManager.canRequestPackageInstalls()) {
                    apkFile.delete()
                    activity.runOnUiThread {
                        status("Bitte erlaube zuerst Installationen aus dieser App und tippe danach erneut auf „Nach Updates suchen“.")
                        activity.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                                .setData(Uri.parse("package:${appContext.packageName}"))
                        )
                    }
                    return@execute
                }

                install(appContext, apkFile)
                post("Update ${asset.tag} gefunden. Android fragt jetzt nach der Installation.")
            } catch (error: Exception) {
                apkFile.delete()
                post("Update-Prüfung fehlgeschlagen: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun findNewestAsset(assetPrefix: String): ReleaseAsset? {
        val connection = (URL(SyncProtocol.RELEASES_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "GalaxyTimerSync-Updater")
        }
        val response = try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("GitHub antwortete mit HTTP ${connection.responseCode}.")
            }
            connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }

        // GitHub lists the newest release first.
        val releases = JSONArray(response)
        for (i in 0 until releases.length()) {
            val release = releases.getJSONObject(i)
            if (release.optBoolean("draft")) continue
            val assets = release.optJSONArray("assets") ?: continue
            for (j in 0 until assets.length()) {
                val asset = assets.getJSONObject(j)
                val name = asset.optString("name")
                if (name.startsWith("$assetPrefix-") && name.endsWith(".apk")) {
                    return ReleaseAsset(release.optString("tag_name"), asset.optString("browser_download_url"))
                }
            }
        }
        return null
    }

    private fun download(url: String, target: File) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "GalaxyTimerSync-Updater")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Download fehlgeschlagen (HTTP ${connection.responseCode}).")
            }
            connection.inputStream.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        } finally {
            connection.disconnect()
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: android.content.pm.PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()

    private fun install(context: Context, apkFile: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setSize(apkFile.length())
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            apkFile.inputStream().use { input ->
                session.openWrite("base.apk", 0, apkFile.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }
            val callback = PendingIntent.getBroadcast(
                context, sessionId, Intent(context, UpdateInstallReceiver::class.java),
                // The installer fills in status extras, so the intent must be mutable.
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(callback.intentSender)
        }
        apkFile.delete()
    }
}
