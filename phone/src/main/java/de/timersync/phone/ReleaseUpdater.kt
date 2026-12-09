package de.timersync.phone

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

object ReleaseUpdater {
    private const val RELEASES_URL = "https://api.github.com/repos/kimlca/GalaxyTimerSync/releases?per_page=30"
    private val executor = Executors.newSingleThreadExecutor()

    fun check(activity: Activity, assetPrefix: String, status: (String) -> Unit) {
        status("Suche nach veröffentlichten Updates …")
        executor.execute {
            try {
                val connection = (URL(RELEASES_URL).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("User-Agent", "GalaxyTimerSync-Updater")
                }
                val response = connection.inputStream.bufferedReader().use { it.readText() }
                connection.disconnect()
                val releases = JSONArray(response)
                var downloadUrl: String? = null
                var releaseLabel = ""
                for (i in 0 until releases.length()) {
                    val release = releases.getJSONObject(i)
                    if (release.optBoolean("draft")) continue
                    val assets = release.optJSONArray("assets") ?: continue
                    for (j in 0 until assets.length()) {
                        val asset = assets.getJSONObject(j)
                        val name = asset.optString("name")
                        if (name.startsWith("$assetPrefix-") && name.endsWith(".apk")) {
                            downloadUrl = asset.optString("browser_download_url")
                            releaseLabel = release.optString("tag_name")
                            break
                        }
                    }
                    if (downloadUrl != null) break
                }

                if (downloadUrl.isNullOrBlank()) {
                    activity.runOnUiThread { status("Kein passendes APK-Release gefunden.") }
                    return@execute
                }

                val apkFile = File(activity.cacheDir, "$assetPrefix-update.apk")
                val apkConnection = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 60000
                    setRequestProperty("User-Agent", "GalaxyTimerSync-Updater")
                }
                apkConnection.inputStream.use { input ->
                    apkFile.outputStream().use { output -> input.copyTo(output) }
                }
                apkConnection.disconnect()

                val archive = activity.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
                    ?: throw IllegalStateException("Die heruntergeladene APK ist ungültig.")
                if (archive.packageName != activity.packageName) {
                    throw IllegalStateException("Das Release enthält nicht die App für dieses Gerät.")
                }
                val remoteVersion = if (Build.VERSION.SDK_INT >= 28) archive.longVersionCode else archive.versionCode.toLong()
                val installedInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
                val installedVersion = if (Build.VERSION.SDK_INT >= 28) installedInfo.longVersionCode else installedInfo.versionCode.toLong()

                if (remoteVersion <= installedVersion) {
                    apkFile.delete()
                    activity.runOnUiThread { status("Du hast bereits die aktuelle Version (${installedInfo.versionName}).") }
                    return@execute
                }

                if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
                    activity.runOnUiThread {
                        status("Bitte erlaube zuerst Installationen aus dieser App und tippe danach erneut auf „Nach Updates suchen“.")
                        val intent = Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                            data = Uri.parse("package:${activity.packageName}")
                        }
                        activity.startActivity(intent)
                    }
                    apkFile.delete()
                    return@execute
                }

                install(activity, apkFile)
                activity.runOnUiThread { status("Update $releaseLabel gefunden. Android fragt jetzt nach der Installation.") }
            } catch (error: Exception) {
                activity.runOnUiThread {
                    status("Update-Prüfung fehlgeschlagen: ${error.message ?: "Unbekannter Fehler"}")
                }
            }
        }
    }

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
            val callbackIntent = Intent(context, UpdateInstallReceiver::class.java)
            val callback = PendingIntent.getBroadcast(
                context, sessionId, callbackIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            )
            session.commit(callback.intentSender)
        }
    }
}
