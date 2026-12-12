package de.timersync.common

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Network
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manual updater: looks for the newest GitHub release that carries an APK
 * named `<assetPrefix>-<version>.apk`, downloads it and hands it to the
 * Android package installer. Android always asks the user to confirm; the
 * installer itself rejects APKs signed with a different key.
 */
object ReleaseUpdater {
    /** How long the watch waits for Wi-Fi before falling back to the phone connection. */
    private const val WIFI_TIMEOUT_MS = 10_000L

    private val executor = Executors.newSingleThreadExecutor()
    private val running = AtomicBoolean(false)

    private data class ReleaseAsset(val tag: String, val downloadUrl: String)

    /** Receives updater feedback on the UI thread. */
    interface Listener {
        /** A German status message for the user. */
        fun onStatus(message: String)

        /**
         * Download progress while an APK is being fetched, `null` once no
         * download is running any more (finished, skipped or failed).
         */
        fun onProgress(progress: DownloadProgress?) {}
    }

    /**
     * @param assetPrefix `phone` or `watch`, matching the release asset names.
     * @param preferWifi request Wi-Fi first and use it if it becomes available
     *   within [WIFI_TIMEOUT_MS]. Meant for Wear OS, where the default network
     *   is usually the phone's Bluetooth proxy.
     */
    fun check(activity: Activity, assetPrefix: String, preferWifi: Boolean, listener: Listener) {
        if (!running.compareAndSet(false, true)) {
            listener.onStatus(Lang.t("Die Update-Prüfung läuft bereits.", "The update check is already running."))
            return
        }
        listener.onStatus(Lang.t("Suche nach veröffentlichten Updates …", "Looking for published updates …"))
        val appContext = activity.applicationContext
        executor.execute {
            fun post(message: String) = activity.runOnUiThread { listener.onStatus(message) }
            fun progress(value: DownloadProgress?) = activity.runOnUiThread { listener.onProgress(value) }

            val apkFile = File(appContext.cacheDir, "$assetPrefix-update.apk")
            var wifi: WifiNetwork.Lease? = null
            try {
                if (preferWifi) {
                    post(Lang.t("Verbinde mit WLAN …", "Connecting to Wi-Fi …"))
                    wifi = WifiNetwork.acquire(appContext, WIFI_TIMEOUT_MS)
                }
                val network = wifi?.network
                val via = when {
                    !preferWifi -> ""
                    network != null -> Lang.t(" über WLAN", " over Wi-Fi")
                    else -> Lang.t(" über die Handyverbindung (kein WLAN verfügbar)", " over the phone connection (no Wi-Fi available)")
                }
                if (preferWifi) post(Lang.t("Suche nach veröffentlichten Updates", "Looking for published updates") + "$via …")

                val asset = findNewestAsset(network, assetPrefix)
                if (asset == null) {
                    post(Lang.t("Kein passendes APK-Release gefunden.", "No matching APK release found."))
                    return@execute
                }

                val installedInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
                val installedName = installedInfo.versionName.orEmpty()
                // Skip the download if the tag already shows that nothing newer exists.
                if (AppVersion.isNewer(asset.tag, installedName) == false) {
                    post(Lang.t("Du hast bereits die aktuelle Version ($installedName).", "You already have the current version ($installedName)."))
                    return@execute
                }

                var lastPercent: Int? = -1
                var lastReportAt = 0L
                download(network, asset.downloadUrl, apkFile) { current ->
                    // Report each percent step, or every 500 ms while the size is unknown.
                    val now = System.currentTimeMillis()
                    val percent = current.percent
                    if (percent != lastPercent || (percent == null && now - lastReportAt >= 500)) {
                        lastPercent = percent
                        lastReportAt = now
                        progress(current)
                        post(Lang.t("Lade ", "Downloading ") + "${asset.tag}$via: ${current.describe()}")
                    }
                }
                progress(null)

                val archive = appContext.packageManager.getPackageArchiveInfo(apkFile.absolutePath, 0)
                    ?: throw IllegalStateException(Lang.t("Die heruntergeladene APK ist ungültig.", "The downloaded APK is invalid."))
                if (archive.packageName != appContext.packageName) {
                    throw IllegalStateException(Lang.t("Das Release enthält nicht die App für dieses Gerät.", "The release does not contain the app for this device."))
                }
                if (versionCodeOf(archive) <= versionCodeOf(installedInfo)) {
                    apkFile.delete()
                    post(Lang.t("Du hast bereits die aktuelle Version ($installedName).", "You already have the current version ($installedName)."))
                    return@execute
                }

                if (Build.VERSION.SDK_INT >= 26 && !appContext.packageManager.canRequestPackageInstalls()) {
                    apkFile.delete()
                    activity.runOnUiThread {
                        listener.onStatus(Lang.t(
                            "Bitte erlaube zuerst Installationen aus dieser App und tippe danach erneut auf „Nach Updates suchen“.",
                            "Please allow installs from this app first, then tap \"Check for updates\" again."
                        ))
                        activity.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                                .setData(Uri.parse("package:${appContext.packageName}"))
                        )
                    }
                    return@execute
                }

                post(Lang.t("Bereite die Installation von ${asset.tag} vor …", "Preparing the installation of ${asset.tag} …"))
                install(appContext, apkFile)
                post(Lang.t(
                    "Update ${asset.tag} geladen. Android fragt jetzt nach der Installation.",
                    "Update ${asset.tag} downloaded. Android now asks to install it."
                ))
            } catch (error: Exception) {
                apkFile.delete()
                post(Lang.t("Update-Prüfung fehlgeschlagen: ", "Update check failed: ") + (error.message ?: error.javaClass.simpleName))
            } finally {
                progress(null)
                wifi?.close()
                running.set(false)
            }
        }
    }

    /**
     * Downloads the newest release asset `<assetPrefix>-*.apk` to [target] without
     * installing it (the phone fetches the watch app this way). Blocking.
     *
     * @return the release tag, e.g. `v0.1.14`.
     */
    fun downloadNewest(assetPrefix: String, target: File, onProgress: (DownloadProgress) -> Unit): String {
        val asset = findNewestAsset(null, assetPrefix)
            ?: throw IllegalStateException(Lang.t("Kein passendes APK-Release gefunden.", "No matching APK release found."))
        download(null, asset.downloadUrl, target, onProgress)
        return asset.tag
    }

    private fun open(network: Network?, url: String): HttpURLConnection =
        (if (network != null) network.openConnection(URL(url)) else URL(url).openConnection()) as HttpURLConnection

    private fun findNewestAsset(network: Network?, assetPrefix: String): ReleaseAsset? {
        val connection = open(network, SyncProtocol.RELEASES_URL).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "GalaxyTimerSync-Updater")
        }
        val response = try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException(Lang.t("GitHub antwortete mit HTTP ", "GitHub answered with HTTP ") + "${connection.responseCode}.")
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

    private fun download(
        network: Network?,
        url: String,
        target: File,
        onProgress: (DownloadProgress) -> Unit
    ) {
        val connection = open(network, url).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "GalaxyTimerSync-Updater")
        }
        try {
            if (connection.responseCode !in 200..299) {
                throw IllegalStateException("Download fehlgeschlagen (HTTP ${connection.responseCode}).")
            }
            val total = connection.contentLengthLong.takeIf { it > 0 }
            var received = 0L
            onProgress(DownloadProgress(0, total))
            connection.inputStream.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        received += read
                        onProgress(DownloadProgress(received, total))
                    }
                }
            }
            if (total != null && received != total) {
                throw IllegalStateException(Lang.t(
                    "Download unvollständig ($received von $total Bytes).",
                    "Download incomplete ($received of $total bytes)."
                ))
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
