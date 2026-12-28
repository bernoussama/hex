package ly.anoma.hex.updates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class InstallRulesTest {
    @Test fun verificationRequiresExactSizeAndSha256() {
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertNull(InstallRules.verify(3, digest, 3, digest))
        assertNull(InstallRules.verify(3, digest.uppercase(), 3, digest))
        assertEquals(InstallProblem.BadDownload, InstallRules.verify(2, digest, 3, digest))
        assertEquals(InstallProblem.BadDownload, InstallRules.verify(3, "00".repeat(32), 3, digest))
    }

    @Test fun sha256MatchesKnownVectorAndDetectsAChange() {
        val file = File.createTempFile("hex-update", ".apk")
        try {
            file.writeText("abc")
            val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            assertEquals(digest, sha256(file))
            assertNull(InstallRules.verify(file.length(), sha256(file), 3, digest))
            file.writeText("abd")
            assertEquals(InstallProblem.BadDownload, InstallRules.verify(file.length(), sha256(file), 3, digest))
        } finally {
            file.delete()
        }
    }

    @Test fun aTapStartsOneDownloadAndDoubleTapsAreIgnored() {
        val start = InstallRules.start(InstallState.Idle, 1000)!!
        assertEquals(InstallState.Downloading(0, 1000), start)
        assertNull(InstallRules.start(start, 1000))
        assertEquals(InstallState.Downloading(400, 1000), InstallRules.progress(start, 400))
        assertEquals(InstallState.OpeningInstaller, InstallRules.downloaded(InstallRules.progress(start, 400)))
        assertNull(InstallRules.start(InstallState.OpeningInstaller, 1000))
        assertEquals(InstallState.Downloading(0, 1000), InstallRules.start(InstallState.Failed(InstallProblem.Connection), 1000))
    }

    @Test fun progressStaysWithinTheReleaseSize() {
        assertEquals(42, InstallRules.percent(425, 1000))
        assertEquals(100, InstallRules.percent(1200, 1000))
        assertEquals(0, InstallRules.percent(-5, 1000))
        assertEquals(0, InstallRules.percent(10, 0))
        val downloading = InstallState.Downloading(0, 1000)
        assertEquals(InstallState.Downloading(1000, 1000), InstallRules.progress(downloading, 2000))
        assertEquals(InstallState.OpeningInstaller, InstallRules.progress(InstallState.OpeningInstaller, 10))
    }

    @Test fun cancelAndDownloadFailureOnlyLeaveADownload() {
        val downloading = InstallState.Downloading(10, 100)
        assertEquals(InstallState.Idle, InstallRules.cancel(downloading))
        assertEquals(InstallState.OpeningInstaller, InstallRules.cancel(InstallState.OpeningInstaller))
        assertEquals(InstallState.Failed(InstallProblem.Connection), InstallRules.downloadFailed(downloading, InstallProblem.Connection))
        assertEquals(InstallState.Failed(InstallProblem.BadDownload), InstallRules.downloadFailed(downloading, InstallProblem.BadDownload))
        assertEquals(InstallState.OpeningInstaller, InstallRules.downloadFailed(InstallState.OpeningInstaller, InstallProblem.Connection))
    }

    @Test fun installerOutcomesReturnToTheUpdateButtonOrAnError() {
        val opening = InstallState.OpeningInstaller
        assertEquals(opening, InstallRules.session(opening, InstallOutcome.Pending))
        assertEquals(InstallState.Idle, InstallRules.session(opening, InstallOutcome.Success))
        assertEquals(InstallState.Idle, InstallRules.session(opening, InstallOutcome.Declined))
        assertEquals(InstallState.Failed(InstallProblem.Blocked), InstallRules.session(opening, InstallOutcome.Blocked))
        assertEquals(InstallState.Failed(InstallProblem.InstallFailed), InstallRules.session(opening, InstallOutcome.Failed))
        assertEquals(InstallState.Idle, InstallRules.session(InstallState.Idle, InstallOutcome.Failed))
        assertEquals(InstallState.Failed(InstallProblem.Blocked), InstallRules.startFailed(InstallState.Idle, InstallProblem.Blocked))
        assertEquals(InstallState.Failed(InstallProblem.InstallFailed), InstallRules.installerFailed(opening, InstallProblem.InstallFailed))
    }

    @Test fun leavingTheInstallerConfirmationReturnsToDownloadUpdate() {
        assertEquals(InstallState.Idle, InstallRules.resumed(InstallState.OpeningInstaller, confirmationLaunched = true))
        assertEquals(InstallState.OpeningInstaller, InstallRules.resumed(InstallState.OpeningInstaller, confirmationLaunched = false))
        assertEquals(InstallState.Idle, InstallRules.resumed(InstallState.Idle, confirmationLaunched = true))
        val downloading = InstallState.Downloading(10, 100)
        assertEquals(downloading, InstallRules.resumed(downloading, confirmationLaunched = true))
        val failed = InstallState.Failed(InstallProblem.Connection)
        assertEquals(failed, InstallRules.resumed(failed, confirmationLaunched = true))
    }

    @Test fun aRefusedInstallKeepsWhatAndroidSaid() {
        assertEquals(InstallState.Failed(InstallProblem.InstallFailed, "status 1: INSTALL_FAILED_X"),
            InstallRules.session(InstallState.OpeningInstaller, InstallOutcome.Failed, "status 1: INSTALL_FAILED_X"))
    }
}
