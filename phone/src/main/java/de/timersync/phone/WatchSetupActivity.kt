package de.timersync.phone

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import de.timersync.common.AppVersion
import de.timersync.common.DiagnosticLog
import de.timersync.common.ReleaseUpdater
import de.timersync.phone.PhoneUi.actionButton
import de.timersync.phone.PhoneUi.addHeader
import de.timersync.phone.PhoneUi.card
import de.timersync.phone.PhoneUi.dp
import de.timersync.phone.PhoneUi.matchWrap
import de.timersync.phone.PhoneUi.rounded
import de.timersync.phone.PhoneUi.sectionTitle
import de.timersync.phone.PhoneUi.setupScreen
import de.timersync.phone.adb.AdbClient
import de.timersync.phone.adb.AdbDiscovery
import de.timersync.phone.adb.AdbIdentity
import de.timersync.phone.adb.AdbPairing
import de.timersync.phone.adb.WatchSetupCommands
import java.io.File
import java.util.concurrent.Executors

/**
 * Installs and sets up the watch app over Wireless debugging, without a computer.
 *
 * The watch is found on the Wi-Fi by itself (mDNS, see [AdbDiscovery]); the user
 * only types the pairing code shown on the watch. After pairing once, "Alles
 * einrichten" installs the newest watch release and grants notification access,
 * the accessibility service and the battery exemption via ADB.
 */
class WatchSetupActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var discovery: AdbDiscovery
    private var endpoints: List<AdbDiscovery.Endpoint> = emptyList()
    private var selectedHost: String? = null
    private var busy = false

    /** Address of the connect port that was last checked, so each one is checked once. */
    private var checkedAddress: String? = null
    /** Bumped whenever a running check's answer would be outdated. */
    private var checkGeneration = 0

    private lateinit var linkDot: View
    private lateinit var linkText: TextView
    private lateinit var foundText: TextView
    private lateinit var choices: LinearLayout
    private lateinit var codeInput: EditText
    private lateinit var pairButton: Button
    private lateinit var setupButton: Button
    private lateinit var installButton: Button
    private lateinit var permissionsButton: Button
    private lateinit var progress: ProgressBar
    private lateinit var log: TextView

    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private val identity by lazy { AdbIdentity.loadOrCreate(File(filesDir, "adb")) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = setupScreen()
        addHeader(root, "Uhr per WLAN einrichten")

        if (Build.VERSION.SDK_INT < 29) {
            root.addView(card().apply {
                addView(text("Dafür braucht das Handy Android 10 oder neuer. Die Uhr lässt sich weiter " +
                    "per Computer und adb einrichten (siehe Anleitung).", PhoneUi.WARNING))
            }, matchWrap())
            return
        }
        selectedHost = prefs.getString(PREF_HOST, null)

        root.addView(card().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            linkDot = View(this@WatchSetupActivity)
            addView(linkDot, LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(12) })
            linkText = text("", PhoneUi.BRIGHT)
            addView(linkText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            // Tap to check the connection again, e.g. after switching on Wireless debugging.
            setOnClickListener {
                checkedAddress = null
                showEndpoints()
            }
        }, matchWrap())
        showLink(Link.SEARCHING)

        root.addView(sectionTitle("1 · AUF DER UHR"))
        root.addView(card().apply {
            addView(text(
                "Uhr und Handy ins selbe WLAN. Auf der Uhr:\n" +
                    "• Einstellungen → Info zur Uhr → Software → 7× auf „Softwareversion“ tippen " +
                    "(Entwickleroptionen, nur einmal nötig)\n" +
                    "• Einstellungen → Entwickleroptionen → „ADB-Debugging“ an und „Debugging über WLAN“ an\n" +
                    "• Darin „Neues Gerät koppeln“ öffnen und offen lassen\n\n" +
                    "Adresse und Port sucht die App selbst. Du gibst nur den Code ein. " +
                    "Ist die Uhr schon gekoppelt, reicht „Debugging über WLAN“ an.",
                PhoneUi.MUTED
            ))
        }, matchWrap())

        root.addView(sectionTitle("2 · KOPPELN"))
        root.addView(card().apply {
            foundText = text("Suche die Uhr im WLAN …", PhoneUi.BRIGHT)
            addView(foundText)
            choices = LinearLayout(this@WatchSetupActivity).apply { orientation = LinearLayout.VERTICAL }
            addView(choices)
            addView(text("Kopplungscode von der Uhr", PhoneUi.MUTED, size = 12f).apply {
                setPadding(0, dp(12), 0, 0)
            })
            codeInput = EditText(this@WatchSetupActivity).apply {
                hint = "6 Ziffern"
                inputType = InputType.TYPE_CLASS_NUMBER
                filters = arrayOf(InputFilter.LengthFilter(6))
                textSize = 22f
                isSingleLine = true
                setTextColor(PhoneUi.BRIGHT)
                setHintTextColor(PhoneUi.MUTED)
                addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                    override fun afterTextChanged(s: Editable?) {
                        // Wide spacing reads well for digits, but stretched the hint text.
                        letterSpacing = if (s.isNullOrEmpty()) 0f else 0.2f
                        // Pairing starts only with the button, never by itself.
                        updateButtons()
                    }
                })
            }
            addView(codeInput, matchWrap())
            pairButton = actionButton("Koppeln") { pair() }
            addView(pairButton)
        }, matchWrap())

        root.addView(sectionTitle("3 · EINRICHTEN"))
        root.addView(card().apply {
            setupButton = actionButton("Alles einrichten") { runSetup(install = true, permissions = true) }
            installButton = actionButton("Nur Watch-App installieren / aktualisieren") {
                runSetup(install = true, permissions = false)
            }
            permissionsButton = actionButton("Nur Berechtigungen auf der Uhr setzen") {
                runSetup(install = false, permissions = true)
            }
            addView(setupButton)
            addView(installButton)
            addView(permissionsButton)
            addView(text(
                "Setzt auf der Uhr: Benachrichtigungszugriff, Bedienungshilfe „Timer-Bedienung“ und " +
                    "Akku nicht eingeschränkt. Danach „Debugging über WLAN“ auf der Uhr wieder ausschalten, " +
                    "das spart Akku. Die Kopplung bleibt für das nächste Mal gespeichert.",
                PhoneUi.MUTED, size = 12f
            ).apply { setPadding(0, dp(8), 0, 0) })
            progress = ProgressBar(this@WatchSetupActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                visibility = View.GONE
            }
            addView(progress)
        }, matchWrap())

        root.addView(sectionTitle("PROTOKOLL"))
        log = text("", PhoneUi.MUTED, size = 12f).apply {
            typeface = Typeface.MONOSPACE
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = rounded(PhoneUi.SURFACE, 18)
        }
        root.addView(log, matchWrap())

        discovery = AdbDiscovery(this) { found ->
            endpoints = found
            showEndpoints()
        }
        showEndpoints()
    }

    override fun onResume() {
        super.onResume()
        if (::discovery.isInitialized) discovery.start()
    }

    override fun onPause() {
        // mDNS discovery only while this screen is visible.
        if (::discovery.isInitialized) discovery.stop()
        // Check the connection again when the screen comes back.
        checkedAddress = null
        checkGeneration++
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ discovery

    /** Hosts that announce Wireless debugging, with their pairing and connect ports. */
    private fun hosts(): List<String> = endpoints.map { it.host }.distinct()

    private fun pairingEndpoint(): AdbDiscovery.Endpoint? =
        endpoints.filter { it.kind == AdbDiscovery.Kind.PAIRING }
            .let { list -> list.firstOrNull { it.host == selectedHost } ?: list.singleOrNull() }

    private fun connectEndpoint(): AdbDiscovery.Endpoint? =
        endpoints.filter { it.kind == AdbDiscovery.Kind.CONNECT }
            .let { list -> list.firstOrNull { it.host == selectedHost } ?: list.singleOrNull() }

    private fun showEndpoints() {
        val hosts = hosts()
        if (selectedHost !in hosts && hosts.size == 1) selectedHost = hosts.first()
        val pairing = pairingEndpoint()
        val connect = connectEndpoint()
        foundText.text = when {
            hosts.isEmpty() -> "Suche die Uhr im WLAN … (Debugging über WLAN auf der Uhr an?)"
            pairing != null -> "Kopplungsmodus gefunden: ${pairing.address}\nJetzt den Code von der Uhr eingeben."
            connect != null -> "Uhr gefunden: ${connect.address}\nBereits gekoppelt? Dann direkt „Alles einrichten“. " +
                "Sonst auf der Uhr „Neues Gerät koppeln“ öffnen."
            else -> "Mehrere Geräte gefunden – bitte die Uhr auswählen."
        }
        when {
            connect == null -> {
                checkedAddress = null
                checkGeneration++
                showLink(if (pairing != null) Link.PAIRING else Link.SEARCHING)
            }
            connect.address != checkedAddress && !busy -> checkConnection(connect)
        }
        choices.removeAllViews()
        if (hosts.size > 1) {
            hosts.forEach { host ->
                val kinds = endpoints.filter { it.host == host }
                    .joinToString(", ") { if (it.kind == AdbDiscovery.Kind.PAIRING) "koppelbereit" else "verbindbar" }
                choices.addView(actionButton((if (host == selectedHost) "● " else "○ ") + "$host ($kinds)") {
                    selectedHost = host
                    showEndpoints()
                })
            }
        }
        updateButtons()
    }

    private fun updateButtons() {
        if (!::pairButton.isInitialized) return
        pairButton.isEnabled = !busy && pairingEndpoint() != null && codeInput.text.length == 6
        val canConnect = !busy && connectEndpoint() != null
        setupButton.isEnabled = canConnect
        installButton.isEnabled = canConnect
        permissionsButton.isEnabled = canConnect
        codeInput.isEnabled = !busy
    }

    // ------------------------------------------------------------------ actions

    private fun pair() {
        val endpoint = pairingEndpoint() ?: return
        val code = codeInput.text.toString()
        if (code.length != 6 || busy) return
        setBusy(true)
        append("Kopple mit ${endpoint.address} …")
        worker.execute {
            try {
                AdbPairing.pair(endpoint.host, endpoint.port, code, identity, deviceName())
                prefs.edit().putString(PREF_HOST, endpoint.host).apply()
                ui {
                    selectedHost = endpoint.host
                    codeInput.setText("")
                    append("Gekoppelt. Die Uhr zeigt „$PAIRING_NAME“ unter den gekoppelten Geräten.")
                    record("ADB-Kopplung erfolgreich")
                    if (connectEndpoint() == null) append("Warte auf den Verbindungsport der Uhr …")
                    // Check the connection right away with the new pairing.
                    checkedAddress = null
                }
            } catch (error: AdbPairing.WrongCodeException) {
                ui { append("Code falsch oder abgelaufen. Auf der Uhr erneut „Neues Gerät koppeln“ öffnen.") }
            } catch (error: Exception) {
                ui { append("Koppeln fehlgeschlagen: ${describe(error)}") }
                record("ADB-Kopplung fehlgeschlagen: ${error.javaClass.simpleName}")
            } finally {
                ui {
                    setBusy(false)
                    showEndpoints()
                }
            }
        }
    }

    private fun runSetup(install: Boolean, permissions: Boolean) {
        val endpoint = connectEndpoint() ?: return
        setBusy(true)
        checkGeneration++
        append("Verbinde mit ${endpoint.address} …")
        worker.execute {
            try {
                AdbClient.connect(endpoint.host, endpoint.port, identity).use { adb ->
                    ui {
                        append("Verbunden mit ${adb.model ?: "der Uhr"}.")
                        connected(endpoint, adb.model)
                    }
                    if (install) installWatchApp(adb)
                    if (permissions) {
                        for (step in WatchSetupCommands.permissionSteps()) {
                            val result = step.run(adb)
                            ui { append("${if (result.ok) "✓" else "✗"} ${step.title}${result.detail?.let { ": $it" } ?: ""}") }
                        }
                    }
                }
                ui { append("Fertig. Auf der Uhr „Debugging über WLAN“ jetzt wieder ausschalten.") }
                record("ADB-Einrichtung der Uhr abgeschlossen (install=$install, permissions=$permissions)")
            } catch (error: AdbClient.NotPairedException) {
                ui {
                    append("Die Uhr kennt dieses Handy noch nicht. Auf der Uhr „Neues Gerät koppeln“ öffnen und den Code eingeben.")
                    checkedAddress = endpoint.address
                    showLink(Link.NOT_PAIRED, endpoint.address)
                }
            } catch (error: Exception) {
                ui {
                    append("Fehlgeschlagen: ${describe(error)}")
                    // Check again whether the connection itself still works.
                    checkedAddress = null
                }
                record("ADB-Einrichtung fehlgeschlagen: ${error.javaClass.simpleName}")
            } finally {
                ui {
                    progress.visibility = View.GONE
                    setBusy(false)
                    showEndpoints()
                }
            }
        }
    }

    /** Downloads the newest watch release and installs it, unless the watch already has it. */
    private fun installWatchApp(adb: AdbClient) {
        val installed = WatchSetupCommands.installedVersion(adb)
        ui { append(if (installed == null) "Watch-App ist noch nicht installiert." else "Auf der Uhr: Version $installed.") }
        val apk = File(cacheDir, "watch-adb.apk")
        try {
            ui {
                append("Lade die neueste Watch-App …")
                progress.visibility = View.VISIBLE
                progress.progress = 0
            }
            val tag = ReleaseUpdater.downloadNewest("watch", apk) { current ->
                current.percent?.let { percent -> ui { progress.progress = percent / 2 } }
            }
            if (installed != null && AppVersion.isNewer(tag, installed) == false) {
                ui { append("Watch-App ist schon aktuell ($installed).") }
                return
            }
            ui { append("Installiere $tag auf der Uhr …") }
            val size = apk.length()
            val answer = apk.inputStream().use { input ->
                adb.install(input, size) { sent -> ui { progress.progress = 50 + (sent * 50 / size).toInt() } }
            }
            if (answer.startsWith("Success")) {
                ui { append("✓ Watch-App $tag installiert.") }
            } else {
                throw IllegalStateException("Installation abgelehnt: $answer")
            }
        } finally {
            apk.delete()
        }
    }

    // ------------------------------------------------------------------ connection

    private enum class Link { SEARCHING, PAIRING, CHECKING, CONNECTED, NOT_PAIRED, UNREACHABLE }

    /**
     * Opens a short ADB connection to [endpoint] and closes it again, to show whether
     * the paired connection works. Runs once per connect port, after pairing and on tap.
     */
    private fun checkConnection(endpoint: AdbDiscovery.Endpoint) {
        checkedAddress = endpoint.address
        val generation = ++checkGeneration
        showLink(Link.CHECKING, endpoint.address)
        worker.execute {
            val (state, model) = try {
                AdbClient.connect(endpoint.host, endpoint.port, identity, readTimeoutMs = CHECK_TIMEOUT_MS)
                    .use { adb -> Link.CONNECTED to adb.model }
            } catch (error: AdbClient.NotPairedException) {
                Link.NOT_PAIRED to null
            } catch (error: Exception) {
                Link.UNREACHABLE to null
            }
            ui {
                if (generation != checkGeneration) return@ui
                if (state == Link.CONNECTED) connected(endpoint, model) else showLink(state, endpoint.address)
            }
        }
    }

    private fun connected(endpoint: AdbDiscovery.Endpoint, model: String?) {
        checkedAddress = endpoint.address
        checkGeneration++
        showLink(Link.CONNECTED, "${model ?: "Uhr"} · ${endpoint.address}")
    }

    private fun showLink(state: Link, detail: String? = null) {
        val (color, message) = when (state) {
            Link.SEARCHING -> PhoneUi.MUTED to "Keine Verbindung\nUhr nicht im WLAN gefunden"
            Link.PAIRING -> PhoneUi.WARNING to "Nicht verbunden\nKopplungsmodus offen – Code eingeben und „Koppeln“ tippen"
            Link.CHECKING -> PhoneUi.ACCENT to "Prüfe Verbindung …\n$detail"
            Link.CONNECTED -> PhoneUi.GREEN to "Verbunden\n$detail"
            Link.NOT_PAIRED -> PhoneUi.WARNING to "Nicht gekoppelt\nUhr gefunden ($detail) – bitte zuerst koppeln"
            Link.UNREACHABLE -> ERROR to "Keine Verbindung\nUhr antwortet nicht ($detail) – zum erneuten Prüfen tippen"
        }
        linkDot.background = rounded(color, 6)
        linkText.text = message
    }

    // ------------------------------------------------------------------ helpers

    private fun setBusy(value: Boolean) {
        busy = value
        updateButtons()
    }

    private fun append(line: String) {
        log.text = if (log.text.isEmpty()) line else "${log.text}\n$line"
    }

    private fun ui(block: () -> Unit) = runOnUiThread { if (!isDestroyed) block() }

    private fun record(message: String) = DiagnosticLog.record(applicationContext, "phone", message)

    private fun deviceName(): String = "$PAIRING_NAME@${Build.MODEL.replace(' ', '_')}"

    private fun describe(error: Exception): String = when (error) {
        // Seen right after switching on Wireless debugging: the watch's Wi-Fi or
        // screen was still asleep. A second try usually works.
        is java.net.SocketTimeoutException, is java.net.ConnectException, is java.net.NoRouteToHostException ->
            "Die Uhr antwortet nicht. Bildschirm der Uhr anlassen, kurz warten und erneut versuchen."
        else -> error.message ?: error.javaClass.simpleName
    }

    private fun text(value: String, color: Int, size: Float = 14f) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
    }

    companion object {
        private const val PREFS = "watch_setup"
        private const val PREF_HOST = "paired_host"
        private const val PAIRING_NAME = "GalaxyTimerSync"
        private const val CHECK_TIMEOUT_MS = 8_000
        private val ERROR = Color.rgb(255, 112, 112)
    }
}
