package com.tom.skykit

import com.tom.sbcore.updater.GitHubModUpdater
import java.nio.file.Path

object AutoUpdater {
    private const val MOD_ID = "skykit"

    private val delegate = GitHubModUpdater(
        modId = MOD_ID,
        githubRepo = "TomVernierFetu/skykit",
        mcTarget = "26.2",
        isBetaChannel = { SkyKitConfig.isBetaChannel() }
    )

    val downloadedVersion: String? get() = delegate.downloadedVersion

    fun checkAsync(onStatus: ((String) -> Unit)? = null) = delegate.checkAsync(onStatus)

    fun consumePendingNotification(): String? = delegate.consumePendingNotification()

    internal fun selectBestTag(tagsJson: String, includeBeta: Boolean): String? =
        GitHubModUpdater.selectBestTag(tagsJson, includeBeta)

    internal fun cleanupOldJars(modsDir: Path, keepJar: Path) =
        GitHubModUpdater.cleanupOldJars(modsDir, keepJar, MOD_ID)

    internal fun compareSemver(a: String, b: String): Int =
        GitHubModUpdater.compareSemver(a, b)
}
