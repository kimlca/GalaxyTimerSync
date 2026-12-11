package de.timersync.wear

import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnScope
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.LinearProgressIndicator
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.TransformationSpec
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import de.timersync.common.BackgroundHealth
import de.timersync.common.DiagnosticLog
import de.timersync.common.DownloadProgress
import de.timersync.common.ReleaseUpdater
import de.timersync.common.SyncProtocol
import de.timersync.common.SystemSettings
import de.timersync.common.TimerCommandSender
import de.timersync.common.TimerMirror
import de.timersync.common.TimerStateLogic
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Watch app: a main screen with the permissions and settings that matter,
 * and a "Diagnose" screen with timer details and test controls.
 *
 * Built with Compose for Wear OS (Material 3). The scrolling list shrinks and
 * fades items near the top and bottom edge, so no text is cut off by the
 * round screen of the Galaxy Watch.
 */
class MainActivity : ComponentActivity() {

    /** Permission and setting state; read when the app comes to the front, not every second. */
    private data class Setup(
        val listenerEnabled: Boolean = false,
        val listenerState: BackgroundHealth.ListenerState = BackgroundHealth.ListenerState.MISSING,
        val batteryUnrestricted: Boolean = true,
        /** null: Android has no "pause if unused" here. */
        val pauseExempt: Boolean? = null,
        val pauseExemptBySystem: Boolean = false,
        val accessibilityEnabled: Boolean = false,
        val notificationsAllowed: Boolean = true,
        val mirrorEnabled: Boolean = true,
        val endAlertEnabled: Boolean = true,
    ) {
        /** What the everyday features need: reading the timer and showing the mirror. */
        val complete: Boolean get() = listenerEnabled && notificationsAllowed

        /**
         * Also reacts after days without being opened. The battery setting does not
         * count: Wear OS has no screen for it, and the watch does not need it.
         */
        val backgroundReady: Boolean get() =
            listenerState != BackgroundHealth.ListenerState.NOT_CONNECTED && pauseExempt != false
    }

    /** Timer state, refreshed once per second while the app is visible. */
    private data class Snapshot(
        val nowEpochMs: Long = 0L,
        val phoneView: TimerMirror.View = TimerMirror.View(TimerMirror.Kind.GONE),
        val localRaw: String? = null,
        val remoteRaw: String? = null,
        val feedback: String? = null,
    )

    private lateinit var prefs: SharedPreferences
    private var setup by mutableStateOf(Setup())
    private var snapshot by mutableStateOf(Snapshot())
    private var updateStatus by mutableStateOf("Updates werden nur auf Knopfdruck gesucht.")
    private var updateProgress by mutableStateOf<DownloadProgress?>(null)
    private var timerUiMessage by mutableStateOf<String?>(null)

    private val updateListener = object : ReleaseUpdater.Listener {
        override fun onStatus(message: String) {
            updateStatus = message
        }

        override fun onProgress(progress: DownloadProgress?) {
            updateProgress = progress
            // Keep the screen on while downloading, so the watch does not go ambient.
            if (progress == null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val refreshTicker = object : Runnable {
        override fun run() {
            refresh()
            uiHandler.postDelayed(this, 1_000L)
        }
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == SyncProtocol.PREF_MIRROR_NOTIFICATION) refreshSetup() else refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        DiagnosticLog.advertiseCapability(this, "watch")
        refreshSetup()
        refresh()
        setContent { TimerSyncApp() }
        requestNotificationPermissionIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        BackgroundHealth.ensureListenerBound(this, TimerNotificationListener::class.java, "watch", "App geöffnet")
        refreshSetup()
        uiHandler.removeCallbacks(refreshTicker)
        uiHandler.post(refreshTicker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(refreshTicker)
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onPause()
    }

    // ---------------------------------------------------------------- UI

    @Composable
    private fun TimerSyncApp() {
        MaterialTheme(colorScheme = timerSyncColors) {
            AppScaffold {
                val navController = rememberSwipeDismissableNavController()
                SwipeDismissableNavHost(navController = navController, startDestination = "home") {
                    composable("home") { TimerScreen(onOpenSettings = { navController.navigate("settings") }) }
                    composable("settings") {
                        SettingsScreen(
                            onOpenDiagnostics = { navController.navigate("diagnose") },
                            onOpenListenerHelp = { navController.navigate("listener_help") },
                        )
                    }
                    composable("diagnose") { DiagnosticsScreen() }
                    composable("listener_help") { ListenerHelpScreen() }
                }
            }
        }
    }

    /**
     * Start screen, like the Samsung timer app: the phone timer with its
     * remaining time and Pause/Resume/Cancel. Tapping the "Handy-Timer"
     * notification or its Now Bar entry opens this screen.
     */
    @Composable
    private fun TimerScreen(onOpenSettings: () -> Unit) {
        val s = snapshot
        val view = s.phoneView
        val active = view.kind == TimerMirror.Kind.RUNNING || view.kind == TimerMirror.Kind.PAUSED
        RoundList { spec ->
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text(if (active && view.label.isNotEmpty()) view.label else "Handy-Timer", maxLines = 1) }
            }
            item {
                Text(
                    if (active) TimerStateLogic.formatDuration(view.remainingMs) else "00:00",
                    modifier = Modifier.fillMaxWidth().then(edgeTransformation(spec)),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.displayMedium,
                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                DetailText(
                    when (view.kind) {
                        TimerMirror.Kind.RUNNING -> "endet um " +
                            DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(view.endEpochMs))
                        TimerMirror.Kind.PAUSED -> "Pausiert"
                        TimerMirror.Kind.UNCHANGED -> "Restzeit unbekannt"
                        TimerMirror.Kind.GONE -> "Kein Timer auf dem Handy"
                    } + when (view.others) {
                        0 -> ""
                        1 -> "\n+1 weiterer Timer auf dem Handy"
                        else -> "\n+${view.others} weitere Timer auf dem Handy"
                    },
                    spec,
                )
            }
            if (view.kind != TimerMirror.Kind.GONE) {
                item {
                    val running = view.kind != TimerMirror.Kind.PAUSED
                    Button(
                        onClick = { sendCommand(if (running) "pause" else "resume") },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        label = { Text(if (running) "Pause" else "Fortsetzen", maxLines = 1) },
                    )
                }
                item {
                    Button(
                        onClick = { sendCommand("cancel") },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        label = { Text("Abbrechen", maxLines = 1) },
                    )
                }
            }
            s.feedback?.let { message ->
                item { DetailText(message, spec, color = MaterialTheme.colorScheme.tertiary) }
            }
            if (!setup.complete || !setup.backgroundReady) {
                item {
                    Button(
                        onClick = onOpenSettings,
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary,
                            secondaryContentColor = MaterialTheme.colorScheme.onTertiary,
                        ),
                        label = { Text("Einrichtung prüfen", maxLines = 1) },
                        secondaryLabel = {
                            Text(if (!setup.complete) "Berechtigung fehlt" else "Hintergrund absichern", maxLines = 1)
                        },
                    )
                }
            }
            item {
                Button(
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.outlinedButtonColors(),
                    border = ButtonDefaults.outlinedButtonBorder(enabled = true),
                    label = { Text("Einstellungen", maxLines = 1) },
                )
            }
        }
    }

    /** Permissions, the mirror switch, updates and the way into the diagnostics. */
    @Composable
    private fun SettingsScreen(onOpenDiagnostics: () -> Unit, onOpenListenerHelp: () -> Unit) {
        val s = setup
        RoundList { spec ->
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Einstellungen") }
            }
            item { SectionHeader("Berechtigungen", spec) }
            item {
                StatusButton(
                    label = "Samsung-Timer lesen",
                    ok = s.listenerState == BackgroundHealth.ListenerState.CONNECTED,
                    okText = "aktiv",
                    missingText = if (s.listenerState == BackgroundHealth.ListenerState.NOT_CONNECTED) {
                        "nicht verbunden · neu angefordert"
                    } else {
                        "fehlt · per ADB freigeben"
                    },
                    spec = spec,
                    onClick = onOpenListenerHelp,
                )
            }
            item {
                StatusButton(
                    label = "Timer-Bedienung",
                    ok = s.accessibilityEnabled,
                    okText = "aktiv",
                    missingText = "in Bedienungshilfen aktivieren",
                    spec = spec,
                    onClick = ::openAccessibilitySettings,
                )
            }
            item {
                StatusButton(
                    label = "Benachrichtigungen",
                    ok = s.notificationsAllowed,
                    okText = "erlaubt",
                    missingText = "tippen zum Erlauben",
                    spec = spec,
                    onClick = ::requestOrOpenNotificationSettings,
                )
            }
            item { SectionHeader("Hintergrund", spec) }
            // Wear OS has neither a battery-optimisation screen nor a "pause if unused"
            // switch, so these are information only, except when the pause protection
            // is missing: that comes from the notification access.
            item {
                DetailText(
                    if (s.batteryUnrestricted) {
                        "Akku: nicht eingeschränkt"
                    } else {
                        "Akku: Standard. Auf der Uhr nicht einstellbar und nicht nötig."
                    },
                    spec,
                )
            }
            if (s.pauseExempt == false) {
                item {
                    StatusButton(
                        label = "Pausieren, wenn ungenutzt",
                        ok = false,
                        okText = "",
                        missingText = "an · Benachrichtigungszugriff erteilen",
                        spec = spec,
                        onClick = onOpenListenerHelp,
                    )
                }
            } else if (s.pauseExempt == true) {
                item {
                    DetailText(
                        if (s.pauseExemptBySystem) {
                            "Pausieren, wenn ungenutzt: aus. Android nimmt Apps mit Benachrichtigungszugriff aus."
                        } else {
                            "Pausieren, wenn ungenutzt: aus"
                        },
                        spec,
                    )
                }
            }
            item { SectionHeader("Einstellungen", spec) }
            item {
                SwitchButton(
                    checked = s.mirrorEnabled,
                    onCheckedChange = ::setMirrorEnabled,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Handy-Timer anzeigen", maxLines = 2) },
                    secondaryLabel = { Text("als Benachrichtigung", maxLines = 1) },
                )
            }
            item {
                SwitchButton(
                    checked = s.endAlertEnabled,
                    onCheckedChange = ::setEndAlertEnabled,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    label = { Text("Timerende melden", maxLines = 2) },
                    secondaryLabel = { Text("vibriert bei Ablauf", maxLines = 1) },
                )
            }
            item { SectionHeader("Updates", spec) }
            item {
                DetailText(updateProgress?.describe() ?: updateStatus, spec)
            }
            if (updateProgress != null) {
                item {
                    LinearProgressIndicator(
                        // Must read the state inside the lambda: the indicator observes
                        // it with snapshotFlow and never picks up a new lambda.
                        progress = { (updateProgress?.percent ?: 0) / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .then(edgeTransformation(spec)),
                    )
                }
            }
            item {
                Button(
                    onClick = {
                        // Prefer Wi-Fi: the default route on the watch is usually the slow Bluetooth proxy.
                        ReleaseUpdater.check(this@MainActivity, "watch", preferWifi = true, listener = updateListener)
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    label = { Text("Nach Updates suchen", maxLines = 2) },
                )
            }
            item {
                Button(
                    onClick = onOpenDiagnostics,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.outlinedButtonColors(),
                    border = ButtonDefaults.outlinedButtonBorder(enabled = true),
                    label = { Text("Diagnose", maxLines = 1) },
                    secondaryLabel = { Text("Details & Tests", maxLines = 1) },
                )
            }
        }
    }

    @Composable
    private fun DiagnosticsScreen() {
        val s = snapshot
        val accessibilityText = accessibilityStatusText(setup.accessibilityEnabled)
        RoundList { spec ->
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Diagnose") }
            }
            item { SectionHeader("Handy-Timer steuern", spec) }
            listOf(
                "pause" to "Pausieren",
                "resume" to "Fortsetzen",
                "cancel" to "Abbrechen",
            ).forEach { (command, label) ->
                item {
                    Button(
                        onClick = { sendCommand(command) },
                        modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                        transformation = SurfaceTransformation(spec),
                        colors = ButtonDefaults.filledTonalButtonColors(),
                        label = { Text(label, maxLines = 1) },
                    )
                }
            }
            item { DetailText(commandStatusText(), spec) }
            item { SectionHeader("Uhr-Timer", spec) }
            item {
                Button(
                    onClick = ::openSamsungTimer,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                    label = { Text("Samsung-Timer öffnen", maxLines = 2) },
                )
            }
            timerUiMessage?.let { message -> item { DetailText(message, spec) } }
            item { DetailText(accessibilityText, spec) }
            item { DetailText(formatState(s.localRaw, "Noch kein Timer erkannt."), spec) }
            item { SectionHeader("Handy-Timer", spec) }
            item { DetailText(formatState(s.remoteRaw, "Noch kein Handy-Timer empfangen."), spec) }
        }
    }

    @Composable
    private fun ListenerHelpScreen() {
        RoundList { spec ->
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
                    transformation = SurfaceTransformation(spec),
                ) { Text("Freigabe per ADB") }
            }
            item {
                DetailText(
                    "Wear OS bietet für den Benachrichtigungszugriff keinen Schalter. " +
                        "Einmalig am Computer ausführen (Uhr per WLAN-Debugging verbunden):",
                    spec,
                )
            }
            item {
                DetailText(
                    "adb shell cmd notification allow_listener " +
                        "de.timersync.phone/de.timersync.wear.TimerNotificationListener",
                    spec,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            item { DetailText("Anleitung: docs/EINRICHTUNG.md im Repository.", spec) }
        }
    }

    /** Scrolling list that follows the round screen; [content] gets the transformation spec. */
    @Composable
    private fun RoundList(
        content: TransformingLazyColumnScope.(TransformationSpec) -> Unit,
    ) {
        val listState = rememberTransformingLazyColumnState()
        val spec = rememberTransformationSpec()
        ScreenScaffold(scrollState = listState) { contentPadding ->
            TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
                content(spec)
            }
        }
    }

    /**
     * Shrinks and fades plain text near the round edge, like the buttons do via
     * [SurfaceTransformation], so it never runs into the clock at the top.
     */
    private fun TransformingLazyColumnItemScope.edgeTransformation(spec: TransformationSpec): Modifier =
        Modifier.transformedHeight(this, spec).graphicsLayer {
            with(spec) {
                applyContainerTransformation(scrollProgress)
                applyContentTransformation(scrollProgress)
            }
        }

    @Composable
    private fun TransformingLazyColumnItemScope.SectionHeader(
        title: String,
        spec: TransformationSpec,
    ) {
        Text(
            title.uppercase(),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp, bottom = 2.dp)
                .then(edgeTransformation(spec)),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.tertiary,
        )
    }

    @Composable
    private fun TransformingLazyColumnItemScope.StatusButton(
        label: String,
        ok: Boolean,
        okText: String,
        missingText: String,
        spec: TransformationSpec,
        onClick: () -> Unit,
    ) {
        Button(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().transformedHeight(this, spec),
            transformation = SurfaceTransformation(spec),
            // Missing permissions stand out in the orange accent color.
            colors = if (ok) {
                ButtonDefaults.filledTonalButtonColors()
            } else {
                ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                    secondaryContentColor = MaterialTheme.colorScheme.onTertiary,
                )
            },
            label = { Text(label, maxLines = 2) },
            secondaryLabel = {
                Text(if (ok) "✓ $okText" else "! $missingText", maxLines = 2)
            },
        )
    }

    @Composable
    private fun TransformingLazyColumnItemScope.DetailText(
        text: String,
        spec: TransformationSpec,
        color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 2.dp)
                .then(edgeTransformation(spec)),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodySmall,
            color = color,
        )
    }

    // ---------------------------------------------------------------- state

    /** Timer state only: cheap enough for the one-second tick while the app is visible. */
    private fun refresh() {
        val now = System.currentTimeMillis()
        val remote = prefs.getString("remote_state", null)
        snapshot = Snapshot(
            nowEpochMs = now,
            phoneView = TimerMirror.evaluate(parse(remote), now),
            localRaw = prefs.getString("local_state", null),
            remoteRaw = remote,
            feedback = TimerCommandSender.feedback(this, TimerCommandSender.Sender.WATCH, now),
        )
    }

    /** Permissions and settings: on start, when returning to the app and after changes. */
    private fun refreshSetup() {
        setup = Setup(
            listenerEnabled = SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java),
            listenerState = BackgroundHealth.listenerState(this, TimerNotificationListener::class.java),
            batteryUnrestricted = BackgroundHealth.isBatteryUnrestricted(this),
            pauseExempt = BackgroundHealth.isExemptFromPausing(this),
            pauseExemptBySystem = BackgroundHealth.isPausingExemptBySystem(this),
            accessibilityEnabled =
                SystemSettings.isAccessibilityServiceEnabled(this, SamsungTimerAccessibilityService::class.java),
            notificationsAllowed = notificationsAllowed(),
            mirrorEnabled = prefs.getBoolean(SyncProtocol.PREF_MIRROR_NOTIFICATION, true),
            endAlertEnabled = prefs.getBoolean(SyncProtocol.PREF_END_ALERT, true),
        )
    }

    private fun accessibilityStatusText(enabled: Boolean): String {
        val lastObservation = prefs.getLong("accessibility_last_snapshot_at", 0L)
        return when {
            enabled && lastObservation > 0L ->
                "Timer-Oberfläche: beobachtet · zuletzt " +
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastObservation))
            enabled -> "Timer-Oberfläche: wartet auf geöffnete Samsung-Timer-App"
            else -> "Timer-Oberfläche: Bedienungshilfe nicht aktiviert"
        }
    }

    private fun parse(raw: String?): JSONObject? =
        raw?.takeIf { it.isNotBlank() }?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun formatState(raw: String?, emptyText: String): String {
        if (raw.isNullOrBlank()) return emptyText
        return try {
            val json = JSONObject(raw)
            val statusValue = TimerStateLogic.effectiveStatus(
                json.optString("status"), json.optString("timerStatus")
            )
            val title = json.optString("title")
            val text = json.optString("text")
            val bigText = json.optString("bigText")
            val infoText = json.optString("infoText")
            val summaryText = json.optString("summaryText")
            val packageName = json.optString("package")
            val postedAt = json.optLong("postedAt", json.optLong("postTime", 0L))
            val actionLabels = json.optString("actions").ifBlank { "Keine Aktionen auslesbar" }
            val secondaryInfo = json.optString("secondaryInfo")
            val timerDisplayText = json.optString("timerDisplayText")
            val runningKnown = json.has("timerChronometerRunning") &&
                !json.isNull("timerChronometerRunning")
            val timerChronometerRunning = json.optBoolean("timerChronometerRunning")
            val remainingAtCapture = json.optLong("remainingAtCaptureMs", -1L)
            // Without a readable remaining time a "false" flag only means "not reported".
            val paused = TimerStateLogic.isPaused(
                statusValue, runningKnown && remainingAtCapture >= 0L, timerChronometerRunning
            )
            val remainingNow = TimerStateLogic.remainingNowMs(
                remainingAtCapture,
                json.optLong("capturedAtEpochMs", 0L),
                paused,
                System.currentTimeMillis()
            )
            val remainingText = if (remainingNow >= 0L) {
                "Restzeit: ${TimerStateLogic.formatDuration(remainingNow)}" +
                    if (paused) " (pausiert)" else ""
            } else {
                "Restzeit nicht auslesbar"
            }
            val flags = buildList {
                if (json.optBoolean("usesChronometer")) add("Chronometer aktiv")
                if (json.optBoolean("chronometerCountDown")) add("Countdown-Chronometer")
                if (json.optBoolean("ongoing")) add("Laufende Benachrichtigung")
                if (json.optInt("progress", -1) >= 0) {
                    add("Fortschritt ${json.optInt("progress")} / ${json.optInt("progressMax")}")
                }
                if (json.optBoolean("progressIndeterminate")) add("Unbestimmter Fortschritt")
            }.joinToString(", ").ifBlank { "Keine Chronometer-/Fortschrittsdaten" }

            val description = when (statusValue) {
                "notification_removed" -> "Timer-Benachrichtigung entfernt"
                else -> listOf(title, text, bigText, infoText, summaryText)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("\n")
                    .ifBlank { "Benachrichtigung erkannt (kein sichtbarer Timertext)" }
            }

            val source = if (json.optString("source") == "watch") "Uhr" else "Handy"
            val time = if (postedAt > 0L) {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(postedAt))
            } else {
                "unbekannt"
            }
            val customBundle = json.optJSONObject("customDisplayBundle")
                ?.toString()
                ?.take(500)
                ?.ifBlank { "leer" } ?: "nicht vorhanden"
            val samsungDisplay = listOf(secondaryInfo, timerDisplayText)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
                .ifBlank { "nicht vorhanden" }
            val samsungChronometer = when {
                timerChronometerRunning -> "Samsung-Timer: läuft"
                paused -> "Samsung-Timer: pausiert"
                else -> "Samsung-Timer: Laufstatus nicht gemeldet"
            }

            "$description\nQuelle: $source\nPaket: ${packageName.ifBlank { "unbekannt" }}\nAktionen: $actionLabels\nSamsung-Anzeige: $samsungDisplay\n$samsungChronometer\n$remainingText\nTimer-Metadaten: $flags\nSamsung-Zusatzdaten: $customBundle\nZuletzt aktualisiert: $time"
        } catch (_: Exception) {
            raw
        }
    }

    private fun commandStatusText(): String {
        val candidates = listOf(
            prefs.getString("last_watch_to_phone_command_result", null),
            prefs.getString("last_watch_to_phone_command_state_result", null)
        ).mapNotNull { parse(it) }
        val latest = candidates.maxByOrNull { it.optLong("time", 0L) }
        val shown = latest ?: parse(prefs.getString("last_watch_to_phone_command_send_status", null))
        return shown?.let { result ->
            val detail = result.optString("detail")
            "Steuerung: ${result.optString("command")} – ${result.optString("status")}" +
                if (detail.isNotBlank()) "\n$detail" else ""
        } ?: "Noch kein Befehl gesendet."
    }

    // ---------------------------------------------------------------- actions

    private fun setMirrorEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(SyncProtocol.PREF_MIRROR_NOTIFICATION, enabled).apply()
        PhoneTimerNotification.update(this, prefs.getString("remote_state", null))
        refreshSetup()
    }

    private fun setEndAlertEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(SyncProtocol.PREF_END_ALERT, enabled).apply()
        refreshSetup()
    }

    private fun sendCommand(command: String) {
        TimerCommandSender.send(this, TimerCommandSender.Sender.WATCH, command, "Watch-App") { refresh() }
    }

    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .onFailure { error ->
                timerUiMessage = "Bedienungshilfen konnten nicht geöffnet werden: ${error.javaClass.simpleName}"
            }
    }

    private fun notificationsAllowed(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Android 13+ / Wear OS 4+: the phone timer notification needs this permission. */
    private fun requestNotificationPermissionIfNeeded() {
        if (!notificationsAllowed()) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    private fun requestOrOpenNotificationSettings() {
        if (notificationsAllowed()) {
            openAppNotificationSettings()
        } else if (shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS) ||
            !prefs.getBoolean("notification_permission_asked", false)
        ) {
            prefs.edit().putBoolean("notification_permission_asked", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        } else {
            // Permanently denied: only the system settings can change it now.
            openAppNotificationSettings()
        }
    }

    private fun openAppNotificationSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetup()
        // The mirror may have been suppressed for lack of permission: show it now.
        PhoneTimerNotification.update(this, prefs.getString("remote_state", null))
    }

    private fun openSamsungTimer() {
        val targetPackage = SyncProtocol.WATCH_TIMER_PACKAGE
        val launchIntent = packageManager.getLaunchIntentForPackage(targetPackage)
        if (launchIntent == null) {
            DiagnosticLog.record(
                this, "watch", "Samsung-Timer kann nicht direkt geöffnet werden: keine Launcher-Activity gefunden",
                type = "timer_ui", action = "open", result = "launch_intent_missing",
                detail = "package=$targetPackage"
            )
            timerUiMessage = "Samsung-Timer konnte nicht direkt geöffnet werden: keine Launcher-Activity gefunden."
            return
        }

        runCatching {
            startActivity(launchIntent)
        }.onSuccess {
            timerUiMessage = null
            DiagnosticLog.record(
                this, "watch", "Originale Samsung-Timer-App geöffnet",
                type = "timer_ui", action = "open", result = "launched",
                detail = "package=$targetPackage"
            )
        }.onFailure { error ->
            DiagnosticLog.record(
                this, "watch", "Öffnen der Samsung-Timer-App fehlgeschlagen: " + error.javaClass.simpleName,
                type = "timer_ui", action = "open", result = "failed",
                detail = error.message ?: ""
            )
            timerUiMessage = "Samsung-Timer konnte nicht geöffnet werden: " + error.javaClass.simpleName
        }
    }

    private companion object {
        /** App colors: blue with an orange accent, matching the launcher icon. */
        val timerSyncColors = ColorScheme(
            primary = Color(0xFF8FB0FF),
            onPrimary = Color(0xFF0F2A6B),
            primaryContainer = Color(0xFF1A56DB),
            onPrimaryContainer = Color(0xFFFFFFFF),
            tertiary = Color(0xFFFF8A3D),
            onTertiary = Color(0xFF3A1500),
        )
    }
}
