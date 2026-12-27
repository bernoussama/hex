package ly.anoma.hex.updates

import java.io.File
import java.security.MessageDigest

/** Where an in-app update is: waiting for a tap, downloading with progress, handing the APK to Android's installer,
 * or stopped with a problem the person can retry. */
internal sealed interface InstallState {
    data object Idle : InstallState
    data class Downloading(val downloaded: Long, val total: Long) : InstallState {
        val percent: Int get() = InstallRules.percent(downloaded, total)
    }
    data object OpeningInstaller : InstallState
    /** [reason] is what Android said when its installer refused, to tell one failure from another. */
    data class Failed(val problem: InstallProblem, val reason: String? = null) : InstallState
}

internal enum class InstallProblem { Connection, BadDownload, InstallFailed, Blocked }

/** The PackageInstaller status receiver's outcomes, reduced to what the UI shows. */
internal enum class InstallOutcome { Pending, Success, Declined, Blocked, Failed }

internal const val INSTALL_STATUS_ACTION = "ly.anoma.hex.updates.STATUS"
internal const val EXTRA_INSTALL_SESSION = "ly.anoma.hex.updates.SESSION"

/** State changes for the in-app updater, kept free of Android types so they can be unit tested. */
internal object InstallRules {
    fun percent(downloaded: Long, total: Long): Int =
        if (total <= 0) 0 else ((downloaded.coerceIn(0, total) * 100) / total).toInt()

    /** Null when a file of [size] bytes with [sha256] matches the release; otherwise BadDownload. */
    fun verify(size: Long, sha256: String, expectedSize: Long, expectedSha256: String): InstallProblem? =
        if (size == expectedSize && sha256.equals(expectedSha256, ignoreCase = true)) null else InstallProblem.BadDownload

    /** A tap starts a download unless one is already running or the installer is opening; null ignores double taps. */
    fun start(state: InstallState, total: Long): InstallState? = when (state) {
        InstallState.Idle, is InstallState.Failed -> InstallState.Downloading(0, total)
        else -> null
    }

    fun progress(state: InstallState, downloaded: Long): InstallState =
        if (state is InstallState.Downloading) state.copy(downloaded = downloaded.coerceIn(0, state.total)) else state

    fun downloaded(state: InstallState): InstallState =
        if (state is InstallState.Downloading) InstallState.OpeningInstaller else state

    fun downloadFailed(state: InstallState, problem: InstallProblem): InstallState =
        if (state is InstallState.Downloading) InstallState.Failed(problem) else state

    fun cancel(state: InstallState): InstallState =
        if (state is InstallState.Downloading) InstallState.Idle else state

    fun startFailed(state: InstallState, problem: InstallProblem): InstallState =
        if (state is InstallState.Idle || state is InstallState.Failed) InstallState.Failed(problem) else state

    fun installerFailed(state: InstallState, problem: InstallProblem, reason: String? = null): InstallState =
        if (state is InstallState.OpeningInstaller) InstallState.Failed(problem, reason) else state

    /** A Hex activity resumed after Android's installer confirmation was launched. If the state never advanced, return
     * to the Update button so another attempt is possible. */
    fun resumed(state: InstallState, confirmationLaunched: Boolean): InstallState =
        if (confirmationLaunched && state is InstallState.OpeningInstaller) InstallState.Idle else state

    fun session(state: InstallState, outcome: InstallOutcome, reason: String? = null): InstallState = when {
        state !is InstallState.OpeningInstaller -> state
        outcome == InstallOutcome.Success || outcome == InstallOutcome.Declined -> InstallState.Idle
        outcome == InstallOutcome.Pending -> state
        outcome == InstallOutcome.Blocked -> InstallState.Failed(InstallProblem.Blocked, reason)
        else -> InstallState.Failed(InstallProblem.InstallFailed, reason)
    }
}

/** SHA-256 of [file] as lowercase hex. */
internal fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}
