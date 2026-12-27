package ly.anoma.hex.updates

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import ly.anoma.hex.Card
import ly.anoma.hex.Entry
import ly.anoma.hex.Label
import ly.anoma.hex.MainActivity
import ly.anoma.hex.R
import ly.anoma.hex.Rule
import ly.anoma.hex.Toggle
import ly.anoma.hex.keyboard.StripNotice
import java.io.File
import java.io.FileInputStream
import java.lang.ref.WeakReference
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

/** Hex Preview's update check and in-app installer, from its channel on GitHub (Play builds have none: src/play).
 * It looks when the app opens and at most once a day from the keyboard. Download update fetches the release's APK
 * from GitHub, checks its size and SHA-256 against latest.json, and hands it to Android's own installer, which asks
 * the person and accepts only an APK signed with Hex Preview's key. */
internal object Updates {
    enum class Problem { Connection, Server }
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object Current : State
        data class CheckFailed(val problem: Problem) : State
        data class Available(val release: Release) : State
    }
    private val flow = MutableStateFlow<State>(State.Idle)
    val state = flow.asStateFlow()
    private val installFlow = MutableStateFlow<InstallState>(InstallState.Idle)
    val install = installFlow.asStateFlow()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Hex Preview updates") }
    private val main = Handler(Looper.getMainLooper())
    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    private var loaded = false
    private var checking = false
    private var checkedThisRun = false
    /** The keyboard's field now: where a check's answer goes, unless it is a password field. */
    private var keyboard: ((StripNotice?) -> Unit)? = null
    private var appContext: Context? = null
    private var job: InstallJob? = null
    private var permissionPending = false
    private var pendingConfirmation: Intent? = null
    private var resumed: WeakReference<Activity>? = null
    private var lifecycleWatched = false
    private var nextJob = 0

    private class InstallJob {
        @Volatile var cancelled = false
        @Volatile var sessionId = -1
        var confirmationLaunched = false
        var release: Release? = null
    }

    private fun prefs(c: Context) = c.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private fun automatic(c: Context) = prefs(c).getBoolean("automatic", true)
    private fun installed(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0)

    @Synchronized private fun load(c: Context) {
        if (loaded) return
        loaded = true
        appContext = c.applicationContext
        watchActivities(c)
        val saved = prefs(c).getString("release", null)?.let { Release.parse(it, c.getString(R.string.update_channel)) }
        if (saved != null && saved.code > installed(c).longVersionCode) flow.value = State.Available(saved)
        else prefs(c).edit().remove("release").apply()
        // Builds before in-app updates downloaded updates into the cache themselves. Downloads run on this same
        // single-thread worker, so this queued cleanup always finishes before any download starts.
        // A file already downloaded for the release on offer is kept, to install without downloading it again.
        val keep = (flow.value as? State.Available)?.release?.let { apk(c, it) }
        worker.execute { File(c.cacheDir, "updates").listFiles()?.filter { it != keep }?.forEach { it.delete() } }
    }

    private fun apk(c: Context, r: Release) = File(File(c.cacheDir, "updates"), "${r.code}.apk")

    private fun watchActivities(context: Context) {
        if (lifecycleWatched) return
        lifecycleWatched = true
        val app = context.applicationContext as? Application ?: return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                resumed = WeakReference(activity)
                resumeInstall()
                launchPendingConfirmation()
            }
            override fun onActivityPaused(activity: Activity) {
                if (resumed?.get() === activity) resumed = null
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                if (resumed?.get() === activity) resumed = null
            }
        })
    }

    fun appOpened(context: Context) {
        val c = context.applicationContext
        if (context is Activity) resumed = WeakReference(context)
        load(c)
        val r = (flow.value as? State.Available)?.release
        if (prefs(c).getBoolean("pendingInstall", false)) {
            prefs(c).edit().remove("pendingInstall").apply()
            permissionPending = false
            if (r != null && c.packageManager.canRequestPackageInstalls()) startDownload(c, r)
        }
        launchPendingConfirmation()
        if (automatic(c) && (!checkedThisRun || System.currentTimeMillis() - prefs(c).getLong("checked", 0) > HOUR)) check(c, false)
    }

    fun keyboardShown(context: Context, secure: Boolean, show: (StripNotice?) -> Unit) {
        if (secure) { keyboard = null; show(null); return }
        val c = context.applicationContext
        load(c)
        keyboard = show
        show(notice(c))
        if (automatic(c) && System.currentTimeMillis() - prefs(c).getLong("checked", 0) >= DAY) check(c, false)
    }

    private fun notice(c: Context): StripNotice? {
        val r = (flow.value as? State.Available)?.release ?: return null
        if (prefs(c).getLong("stripDismissed", 0) >= r.code) return null
        val gone = { prefs(c).edit().putLong("stripDismissed", r.code).apply() }
        return StripNotice(c.getString(R.string.updates_strip), c.getString(R.string.updates_strip_dismiss), tap = {
            gone()
            c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }, dismiss = gone)
    }

    fun checkNow(context: Context) = check(context.applicationContext, true)

    private fun check(c: Context, manual: Boolean) {
        synchronized(this) {
            if (checking) return
            checking = true
        }
        if (manual) flow.value = State.Checking
        worker.execute {
            val outcome = try { Result.success(Channel.latest(c)) } catch (e: Channel.Failure) { Result.failure(e) }
            prefs(c).edit().putLong("checked", System.currentTimeMillis()).apply()
            main.post {
                checking = false; checkedThisRun = true
                val r = outcome.getOrNull()
                when {
                    r != null && r.code > installed(c).longVersionCode && r.minSdk <= Build.VERSION.SDK_INT -> {
                        prefs(c).edit().putString("release", r.json()).apply()
                        flow.value = State.Available(r)
                    }
                    r != null -> { prefs(c).edit().remove("release").apply(); flow.value = State.Current }
                    manual || flow.value == State.Checking ->
                        flow.value = State.CheckFailed((outcome.exceptionOrNull() as Channel.Failure).problem)
                }
                keyboard?.invoke(notice(c))
            }
        }
    }

    /** The person tapped Download update or Retry: ask for Android's Install unknown apps permission if needed,
     * then download in the background and hand the verified APK to Android's installer. */
    fun update(context: Context) {
        val r = (flow.value as? State.Available)?.release ?: return
        val c = context.applicationContext
        if (permissionPending || InstallRules.start(installFlow.value, r.size) == null) return
        // A new attempt starts: abandon any session left from the previous attempt.
        job?.let { old ->
            old.cancelled = true
            abandon(c, old)
        }
        job = null
        if (!c.packageManager.canRequestPackageInstalls()) {
            permissionPending = true
            prefs(c).edit().putBoolean("pendingInstall", true).apply()
            try {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}")))
            } catch (e: ActivityNotFoundException) {
                permissionPending = false
                prefs(c).edit().remove("pendingInstall").apply()
                installFlow.value = InstallRules.startFailed(installFlow.value, InstallProblem.Blocked)
            } catch (e: SecurityException) {
                permissionPending = false
                prefs(c).edit().remove("pendingInstall").apply()
                installFlow.value = InstallRules.startFailed(installFlow.value, InstallProblem.Blocked)
            }
            return
        }
        prefs(c).edit().remove("pendingInstall").apply()
        startDownload(c, r)
    }

    private fun startDownload(c: Context, r: Release) {
        val next = InstallRules.start(installFlow.value, r.size) ?: return
        val j = InstallJob()
        j.release = r
        job = j
        permissionPending = false
        installFlow.value = next
        // Android 14+ cuts a plain download off once the phone is locked or Hex left; a user-initiated job keeps it
        // going. If Android won't take the job, it downloads here as before.
        if (Build.VERSION.SDK_INT >= 34 && UpdateJob.schedule(c, r)) return
        download(c, j)
    }

    /** UpdateJob's start: false when there is nothing to download, as after the process was killed. */
    internal fun runScheduled(c: Context, progress: (Int) -> Unit, done: () -> Unit): Boolean {
        val j = job ?: return false
        if (j.cancelled) return false
        download(c, j, progress, done)
        return true
    }

    /** Android stopped the job: the download ends at its next read, and the card offers Retry. */
    internal fun jobStopped() {
        val j = job ?: return
        if (installFlow.value !is InstallState.Downloading) return
        j.cancelled = true
        job = null
        installFlow.value = InstallRules.downloadFailed(installFlow.value, InstallProblem.Connection)
    }

    /** Downloads [j]'s release on the worker and hands it to the installer; [done] runs once that is over. */
    private fun download(c: Context, j: InstallJob, progress: (Int) -> Unit = {}, done: () -> Unit = {}) {
        val r = j.release ?: return
        worker.execute {
            val file = apk(c, r)
            try {
                if (file.length() != r.size || sha256(file) != r.sha256) {
                    var shown = -1
                    Channel.download(r, file, onProgress = { bytes ->
                        val percent = InstallRules.percent(bytes, r.size)
                        if (percent != shown) { shown = percent; progress(percent) }
                        main.post { if (job === j && !j.cancelled) installFlow.value = InstallRules.progress(installFlow.value, bytes) }
                    }, cancelled = { j.cancelled })
                }
                if (j.cancelled) return@execute
                main.post { if (job === j && !j.cancelled) installFlow.value = InstallRules.downloaded(installFlow.value) }
                installSession(c, r, file, j)
            } catch (e: CancellationException) {
                file.delete()
            } catch (e: Exception) {
                file.delete()
                val problem = (e as? Channel.DownloadFailure)?.problem ?: InstallProblem.BadDownload
                main.post { if (job === j && !j.cancelled) installFlow.value = InstallRules.downloadFailed(installFlow.value, problem) }
            } finally {
                main.post(done)
            }
        }
    }

    private fun installSession(c: Context, r: Release, file: File, j: InstallJob) {
        try {
            if (j.cancelled) return
            val installer = c.getSystemService(PackageInstaller::class.java) ?: error("No PackageInstaller")
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(c.packageName)
                setSize(r.size)
            }
            val id = installer.createSession(params)
            j.sessionId = id
            installer.openSession(id).use { session ->
                val out = session.openWrite("HexPreview.apk", 0, r.size)
                try {
                    FileInputStream(file).use { input -> input.copyTo(out, 64 * 1024) }
                    out.flush()
                    session.fsync(out)
                } finally {
                    out.close()
                }
                val status = PendingIntent.getBroadcast(c, id,
                    Intent(c, InstallReceiver::class.java).setAction(INSTALL_STATUS_ACTION).setPackage(c.packageName)
                        .putExtra(EXTRA_INSTALL_SESSION, id),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(status.intentSender)
            }
            // The file stays until Android answers, so leaving its dialog doesn't cost another download.
        } catch (e: Exception) {
            file.delete()
            abandon(c, j)
            main.post {
                if (job === j) {
                    job = null
                    val problem = if (e is SecurityException) InstallProblem.Blocked else InstallProblem.InstallFailed
                    installFlow.value = InstallRules.installerFailed(installFlow.value, problem, "${e.javaClass.simpleName}: ${e.message}")
                    clearCache(c)
                }
            }
        }
    }

    private fun abandon(c: Context, j: InstallJob) {
        val id = j.sessionId
        if (id < 0) return
        j.sessionId = -1
        runCatching { c.getSystemService(PackageInstaller::class.java)?.abandonSession(id) }
    }

    private fun clearCache(c: Context) {
        worker.execute { File(c.cacheDir, "updates").deleteRecursively() }
    }

    /** Called on the main thread by [InstallReceiver] with PackageInstaller's status for an install session. */
    fun installStatus(context: Context, status: Int, sessionId: Int, confirmation: Intent?, reason: String) {
        val c = context.applicationContext
        main.post {
            val j = job ?: return@post
            if (sessionId >= 0 && j.sessionId != sessionId) return@post
            val outcome = when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> InstallOutcome.Pending
                PackageInstaller.STATUS_SUCCESS -> InstallOutcome.Success
                PackageInstaller.STATUS_FAILURE_ABORTED -> InstallOutcome.Declined
                PackageInstaller.STATUS_FAILURE_BLOCKED -> InstallOutcome.Blocked
                else -> InstallOutcome.Failed
            }
            if (outcome == InstallOutcome.Pending) {
                if (installFlow.value !is InstallState.OpeningInstaller || j.confirmationLaunched) return@post
                if (confirmation == null) {
                    abandon(c, j)
                    if (job === j) job = null
                    installFlow.value = InstallRules.installerFailed(installFlow.value, InstallProblem.InstallFailed)
                    clearCache(c)
                    return@post
                }
                installFlow.value = InstallRules.session(installFlow.value, outcome)
                pendingConfirmation = confirmation
                launchPendingConfirmation()
                return@post
            }
            val next = InstallRules.session(installFlow.value, outcome, reason)
            if (outcome != InstallOutcome.Success) abandon(c, j)
            if (job === j) job = null
            installFlow.value = next
            if (outcome == InstallOutcome.Success || outcome == InstallOutcome.Declined || next is InstallState.Failed) clearCache(c)
        }
    }

    /** On a Hex activity's resume, if Android's installer confirmation was launched and the state is still
     * OpeningInstaller (the person left the dialog without an answer), show the Update button again. The session is
     * left alone; the next attempt abandons it. */
    private fun resumeInstall() {
        val j = job ?: return
        val next = InstallRules.resumed(installFlow.value, j.confirmationLaunched)
        if (next !== installFlow.value) {
            j.confirmationLaunched = false
            installFlow.value = next
        }
    }

    /** Launches the installer's confirmation only from an activity that is currently resumed. If none is, it waits
     * for the next resume. */
    private fun launchPendingConfirmation() {
        val confirmation = pendingConfirmation ?: return
        val activity = resumed?.get() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        pendingConfirmation = null
        try {
            activity.startActivity(confirmation)
            job?.confirmationLaunched = true
        } catch (e: ActivityNotFoundException) {
            failConfirmation(InstallProblem.InstallFailed)
        } catch (e: SecurityException) {
            failConfirmation(InstallProblem.Blocked)
        }
    }

    private fun failConfirmation(problem: InstallProblem) {
        val c = appContext ?: return
        job?.let { abandon(c, it) }
        job = null
        installFlow.value = InstallRules.installerFailed(installFlow.value, problem)
        clearCache(c)
    }

    /** Cancels a running download; the worker deletes its partial file. */
    fun cancel() {
        val s = installFlow.value
        val next = InstallRules.cancel(s)
        if (next === s) return
        job?.cancelled = true
        job = null
        installFlow.value = next
        appContext?.let(UpdateJob::cancel)
    }

    /** Download in browser: fallback after an in-app install failure. */
    fun openInBrowser(context: Context) {
        val r = (flow.value as? State.Available)?.release ?: return
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(r.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { context.startActivity(open) } catch (e: ActivityNotFoundException) { }
    }

    @Composable fun HomeCard() {
        val c = LocalContext.current
        val r = (state.collectAsState().value as? State.Available)?.release ?: return
        val current = install.collectAsState().value
        Card {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Label(stringResource(R.string.updates_available, r.version, r.code), weight = FontWeight.SemiBold, lines = 2)
                Label(listOfNotNull(Formatter.formatShortFileSize(c, r.size), date(r.date)).joinToString(" · "), muted = true, size = 14)
                r.notes.forEach { Label(it, size = 14, lines = 4) }
                Spacer(Modifier.height(4.dp))
                when (current) {
                    InstallState.Idle -> {
                        Primary(stringResource(R.string.updates_update)) { update(c) }
                        Label(stringResource(R.string.updates_install_note), muted = true, size = 13, lines = 5)
                    }
                    is InstallState.Downloading -> {
                        Label(stringResource(R.string.updates_downloading, current.percent), weight = FontWeight.SemiBold)
                        Box(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(colorResource(R.color.rule))) {
                            Spacer(Modifier.fillMaxWidth(current.percent.coerceIn(0, 100) / 100f).height(4.dp).background(colorResource(R.color.ink)))
                        }
                        Secondary(stringResource(R.string.updates_cancel)) { cancel() }
                    }
                    InstallState.OpeningInstaller -> {
                        Label(stringResource(R.string.updates_opening_installer), weight = FontWeight.SemiBold)
                    }
                    is InstallState.Failed -> {
                        Label(stringResource(when (current.problem) {
                            InstallProblem.Connection -> R.string.updates_error_connection
                            InstallProblem.BadDownload -> R.string.updates_error_download
                            InstallProblem.InstallFailed -> R.string.updates_error_install
                            InstallProblem.Blocked -> R.string.updates_error_blocked
                        }), size = 14)
                        current.reason?.let { Label(it, muted = true, size = 13, lines = 8) }
                        Primary(stringResource(R.string.updates_retry)) { update(c) }
                        Secondary(stringResource(R.string.updates_browser)) { openInBrowser(c) }
                    }
                }
                // Android closes an open keyboard while it replaces the app; Hex Preview stays the chosen one.
                Label(stringResource(R.string.updates_keyboard_note), muted = true, size = 13, lines = 3)
            }
        }
    }

    @Composable fun SettingsCard() {
        val c = LocalContext.current
        val s = state.collectAsState().value
        var auto by remember { mutableStateOf(automatic(c)) }
        val info = remember { installed(c) }
        Card {
            Toggle(stringResource(R.string.updates_auto), stringResource(R.string.updates_auto_detail), auto) {
                auto = it; prefs(c).edit().putBoolean("automatic", it).apply()
            }
            Rule()
            Entry(stringResource(R.string.updates_check_now), stringResource(R.string.updates_installed, info.versionName.orEmpty().substringBefore("-preview."), info.longVersionCode),
                when (s) {
                    State.Checking -> stringResource(R.string.updates_checking)
                    State.Current -> stringResource(R.string.updates_current)
                    is State.CheckFailed -> stringResource(R.string.updates_check_failed)
                    State.Idle -> ""
                    is State.Available -> stringResource(R.string.updates_ready)
                }, { checkNow(c) })
        }
    }

    private fun date(iso: String) = runCatching {
        LocalDate.parse(iso.take(10)).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }.getOrNull()

    @Composable private fun Primary(text: String, onClick: () -> Unit) {
        Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).background(colorResource(R.color.ink))
            .clickable(role = Role.Button, onClick = onClick), contentAlignment = Alignment.Center) {
            Label(text, inverted = true, weight = FontWeight.SemiBold)
        }
    }

    @Composable private fun Secondary(text: String, onClick: () -> Unit) {
        Box(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center) {
            Label(text, weight = FontWeight.Medium, size = 15)
        }
    }
}
