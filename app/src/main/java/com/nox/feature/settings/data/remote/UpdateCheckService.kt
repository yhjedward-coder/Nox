package com.nox.feature.settings.data.remote

import android.content.Context
import android.os.Build
import android.util.Xml
import com.nox.R
import com.nox.feature.settings.data.repository.UpdateChannel
import com.nox.feature.settings.presentation.component.compareVersions
import com.nox.feature.settings.presentation.component.parseVersionTag
import com.google.gson.JsonParser
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser

/** Release 里的一个更新包资产。 */
data class UpdateAsset(
    val name: String,
    val url: String,
    val size: Long,
    /**
     * GitHub API 的 `digest` 字段（形如 `sha256:...`）。较早的 release 可能没有该字段，
     * 缺失时不阻断下载，只跳过摘要校验（签名校验才是安全锚，见 [ApkVerifier]）。
     */
    val sha256: String?
)

/** 单个版本的更新日志与更新包。 */
data class VersionUpdate(
    val tag: String,
    val changelog: String,
    val asset: UpdateAsset? = null
)

/** 拉取到的更新信息：最新版本号 + 从当前版本到最新的更新日志。 */
data class UpdateInfo(
    val latestTag: String,
    val changelog: String,
    val updates: List<VersionUpdate>
) {
    /** 最新版本的更新包（应用内下载用）；该 Release 没挂 APK 资产时为 null。 */
    val latestAsset: UpdateAsset? get() = updates.firstOrNull()?.asset
}

/** 检查更新结果。 */
sealed interface UpdateCheckResult {
    data object UpToDate : UpdateCheckResult
    data class NewVersion(val info: UpdateInfo) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

/**
 * 从 GitHub Releases 拉取版本信息并生成更新日志。
 *
 * 稳定版通道过滤预发布（RC），最新版通道包含预发布；只统计严格高于当前版本的 release，
 * 更新日志按版本从高到低拼接（版本号 + 正文，轻量清理 markdown 标题/粗体）。
 * 结果不落盘，由调用方按需展示。
 */
@Singleton
class UpdateCheckService @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    suspend fun checkForUpdate(currentVersion: String, channel: UpdateChannel): UpdateCheckResult =
        withContext(Dispatchers.IO) {
            try {
                buildResult(fetchReleases(), currentVersion, channel)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateCheckResult.Error(e.message ?: context.getString(R.string.about_network_error))
            }
        }

    private fun buildResult(
        releases: List<ReleaseInfo>,
        currentVersion: String,
        channel: UpdateChannel
    ): UpdateCheckResult {
        val updates = releases
            .filter { if (channel == UpdateChannel.STABLE) !it.prerelease else true }
            .filter { compareVersions(it.version, currentVersion) > 0 }
            .sortedWith { a, b -> compareVersions(b.version, a.version) }

        if (updates.isEmpty()) return UpdateCheckResult.UpToDate
        val versionUpdates = updates.map { toVersionUpdate(it) }
        return UpdateCheckResult.NewVersion(
            UpdateInfo(
                latestTag = versionUpdates.first().tag,
                changelog = versionUpdates.joinToString("\n\n") { "${it.tag}\n${it.changelog}" },
                updates = versionUpdates
            )
        )
    }

    /**
     * GitHub REST API 未认证时限制 60 次/小时，共享出口 IP 很容易收到 403；
     * 此时回退到 releases.atom（不受该限流影响，但没有资产信息）。
     */
    private fun fetchReleases(): List<ReleaseInfo> = fetchFromApi() ?: fetchFromAtom()

    /** 返回 null 表示 403/429（限流），交由 [fetchFromAtom] 兜底；其它非 2xx 直接抛错。 */
    private fun fetchFromApi(): List<ReleaseInfo>? {
        val req = okhttp3.Request.Builder()
            .url("$GITHUB_RELEASES_API?per_page=50")
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", USER_AGENT)
            .build()
        SHARED_CLIENT.newCall(req).execute().use { resp ->
            if (resp.code == 403 || resp.code == 429) return null
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            val array = runCatching { JsonParser.parseString(body).asJsonArray }.getOrNull()
                ?: throw IOException(context.getString(R.string.about_parse_version_failed))
            return array.mapNotNull { el ->
                runCatching { el.asJsonObject }.getOrNull()?.let { parseRelease(it) }
            }
        }
    }

    private fun parseRelease(obj: com.google.gson.JsonObject): ReleaseInfo? {
        val tag = obj.get("tag_name")?.asString ?: return null
        val version = parseVersionTag(tag) ?: return null
        return ReleaseInfo(
            version = version,
            rawTag = tag,
            notes = obj.get("body")?.asString.orEmpty(),
            prerelease = obj.get("prerelease")?.asBoolean ?: false,
            assets = parseAssets(obj)
        )
    }

    /** Atom feed 兜底：只有标题与正文，没有 Release 资产，因此只能引导到网页下载。 */
    private fun fetchFromAtom(): List<ReleaseInfo> {
        val req = okhttp3.Request.Builder()
            .url(RELEASES_ATOM_URL)
            .header("User-Agent", USER_AGENT)
            .build()
        SHARED_CLIENT.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(resp.body?.byteStream(), null)
            val releases = mutableListOf<ReleaseInfo>()
            var inEntry = false
            var title = ""
            var content = ""
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "entry" -> {
                            inEntry = true
                            title = ""
                            content = ""
                        }
                        "title" -> if (inEntry) title = parser.nextText()
                        "content" -> if (inEntry) content = parser.nextText()
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "entry" && inEntry) {
                        inEntry = false
                        val rawTag = title.trim()
                        val version = parseVersionTag(rawTag)
                        if (version != null) {
                            releases += ReleaseInfo(
                                version = version,
                                rawTag = rawTag,
                                notes = htmlToPlainText(content),
                                prerelease = PRERELEASE_TAG.containsMatchIn(rawTag),
                                assets = emptyList()
                            )
                        }
                    }
                }
                event = parser.next()
            }
            return releases
        }
    }

    private fun htmlToPlainText(html: String): String = html
        .replace(Regex("(?i)<br\\s*/?>"), "\n")
        .replace(Regex("(?i)</p\\s*>"), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .trim()

    private fun toVersionUpdate(release: ReleaseInfo): VersionUpdate {
        val notes = release.notes.trim()
        return VersionUpdate(
            tag = release.rawTag,
            changelog = if (notes.isEmpty()) {
                context.getString(R.string.about_no_changelog)
            } else {
                cleanMarkdown(notes)
            },
            asset = selectUpdateAsset(release.assets, release.rawTag, preferredAbiToken(Build.SUPPORTED_ABIS.toList()))
        )
    }

    /** 轻量清理 markdown：去掉行首标题符与粗体标记，并删除 GitHub 自动生成的标题/链接行，保留纯文本便于直接阅读。 */
    private fun cleanMarkdown(text: String): String = text
        .lines()
        .map { it.trimEnd().replace("**", "") }
        .map { it.replace(Regex("^#{1,6}\\s+"), "") }
        .filterNot { line ->
            val t = line.trim()
            t.startsWith("What's Changed") ||
                t.startsWith("What's New") ||
                t.startsWith("Full Changelog:")
        }
        .joinToString("\n")

    private data class ReleaseInfo(
        val version: String,
        val rawTag: String,
        val notes: String,
        val prerelease: Boolean,
        val assets: List<UpdateAsset>
    )

    /** 解析 Release 的资产列表；`digest` 只认 sha256，其它算法（或缺失）一律置 null。 */
    private fun parseAssets(obj: com.google.gson.JsonObject): List<UpdateAsset> =
        obj.getAsJsonArray("assets")?.mapNotNull { el ->
            val asset = runCatching { el.asJsonObject }.getOrNull() ?: return@mapNotNull null
            val name = asset.get("name")?.asString ?: return@mapNotNull null
            val url = asset.get("browser_download_url")?.asString ?: return@mapNotNull null
            UpdateAsset(
                name = name,
                url = url,
                size = asset.get("size")?.asLong ?: 0L,
                sha256 = asset.get("digest")?.asString
                    ?.takeIf { it.startsWith(SHA256_PREFIX, ignoreCase = true) }
                    ?.substring(SHA256_PREFIX.length)
                    ?.takeIf { it.isNotBlank() }
            )
        } ?: emptyList()

    private companion object {
        // 检查更新指向自己的仓库，不跟随上游作者仓库
        const val GITHUB_RELEASES_API = "https://api.github.com/repos/yhjedward-coder/Nox/releases"
        const val RELEASES_ATOM_URL = "https://github.com/yhjedward-coder/Nox/releases.atom"
        const val USER_AGENT = "Nox-UpdateChecker/1.0"
        const val SHA256_PREFIX = "sha256:"
        val PRERELEASE_TAG = Regex("-(?:rc|alpha|beta|dev)", RegexOption.IGNORE_CASE)
        val SHARED_CLIENT by lazy {
            okhttp3.OkHttpClient.Builder()
                .proxyAuthenticator(com.nox.core.net.AppProxy.okHttpAuthenticator)
                .build()
        }
    }
}

/**
 * 设备主 ABI 对应的资产名架构段：按 [supportedAbis] 的优先顺序取第一个支持的架构
 * （`arm64-v8a` → `arm64`，`x86_64` → `x86_64`）。都不支持时返回 null，调用方退回 universal 包。
 */
internal fun preferredAbiToken(supportedAbis: List<String>): String? =
    supportedAbis.firstNotNullOfOrNull { abi ->
        when (abi.lowercase()) {
            "arm64-v8a" -> "arm64"
            "x86_64" -> "x86_64"
            else -> null
        }
    }

/**
 * 从 Release 资产里挑出更新包。
 *
 * 资产命名由 CI 决定（`nox-<架构>-<版本>.apk`，见 `.github/workflows/android-release.yml`）。
 * 同一 Release 里还混着 `mapping.txt.gz`，所以只认 `.apk` 结尾；精确名没命中时依次退让为
 * 「含架构段」→ `universal`，都不命中返回 null（该版本没有可用安装包，只能去浏览器下载）。
 * 一律按 API 返回的资产名匹配，不自己拼下载 URL——CI 曾因段序拼错导致资产匹配不上。
 */
internal fun selectUpdateAsset(assets: List<UpdateAsset>, rawTag: String, abiToken: String?): UpdateAsset? {
    val apks = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
    if (abiToken != null) {
        apks.firstOrNull { it.name.equals("nox-$abiToken-$rawTag.apk", ignoreCase = true) }?.let { return it }
        apks.firstOrNull { it.name.startsWith("nox-$abiToken-", ignoreCase = true) }?.let { return it }
    }
    return apks.firstOrNull { it.name.startsWith("nox-universal-", ignoreCase = true) }
}
