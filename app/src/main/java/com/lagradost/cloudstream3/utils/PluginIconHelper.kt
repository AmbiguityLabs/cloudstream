package com.lagradost.cloudstream3.utils

import android.net.Uri
import android.widget.ImageView
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKey
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.plugins.PluginManager
import com.lagradost.cloudstream3.plugins.RepositoryManager
import com.lagradost.cloudstream3.plugins.RepositoryManager.PREBUILT_REPOSITORIES
import com.lagradost.cloudstream3.ui.settings.extensions.REPOSITORIES_KEY
import com.lagradost.cloudstream3.ui.settings.extensions.RepositoryData
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves plugin logos (icons) for a given provider [apiName].
 *
 * Lookup order:
 * 1. In-memory cache populated from installed plugin repository metadata (`SitePlugin.iconUrl`)
 * 2. Fallback favicon URL built from the provider's `mainUrl`
 * 3. Bundled drawable `R.drawable.ic_baseline_extension_24`
 */
object PluginIconHelper {
    private const val DEFAULT_ICON_SIZE = 128

    private val iconCache = ConcurrentHashMap<String, String>()
    private val refreshMutex = Mutex()
    @Volatile
    private var hasAttemptedRepoLoad = false

    fun formatIconUrl(rawUrl: String?, size: Int = DEFAULT_ICON_SIZE): String? {
        if (rawUrl.isNullOrBlank()) return null
        return rawUrl
            .replace("%size%", size.toString())
            .replace("%exact_size%", size.toString())
    }

    fun getFaviconUrl(mainUrl: String?): String? {
        if (mainUrl.isNullOrBlank() || mainUrl == "NONE") return null
        val host = runCatching { Uri.parse(mainUrl).host }.getOrNull()
        if (host.isNullOrBlank()) return null
        return "https://www.google.com/s2/favicons?sz=$DEFAULT_ICON_SIZE&domain=$host"
    }

    /**
     * Returns the best icon URL available synchronously (repo metadata cache first,
     * then domain favicon from `MainAPI.mainUrl`).
     */
    fun getIconUrl(apiName: String?): String? {
        if (apiName.isNullOrBlank()) return null
        val normalizedKey = normalizeKey(apiName)

        iconCache[apiName]?.let { return it }
        iconCache[normalizedKey]?.let { return it }

        val api = getApiFromNameNull(apiName)
        val sourceFileName = api?.sourcePlugin?.let { runCatching { File(it).nameWithoutExtension }.getOrNull() }
        if (!sourceFileName.isNullOrBlank()) {
            iconCache[normalizeKey(sourceFileName)]?.let { return it }
        }

        return getFaviconUrl(api?.mainUrl)
    }

    /**
     * Warm-loads `SitePlugin.iconUrl` entries from configured repositories (cached by
     * `RepositoryManager` for 15 minutes). Safe to call from IO coroutines.
     */
    suspend fun warmCache(force: Boolean = false) {
        if (hasAttemptedRepoLoad && !force) return
        refreshMutex.withLock {
            if (hasAttemptedRepoLoad && !force) return
            hasAttemptedRepoLoad = true
            runCatching {
                val repos = ((getKey<Array<RepositoryData>>(REPOSITORIES_KEY) ?: emptyArray()) +
                    PREBUILT_REPOSITORIES).distinctBy { it.url }

                val installedOnline = PluginManager.getPluginsOnline().associateBy {
                    normalizeKey(it.internalName)
                }

                for (repo in repos) {
                    val plugins = RepositoryManager.getRepoPlugins(repo) ?: continue
                    for (wrapper in plugins) {
                        val icon = formatIconUrl(wrapper.plugin.iconUrl) ?: continue
                        val nameKey = normalizeKey(wrapper.plugin.name)
                        val internalKey = normalizeKey(wrapper.plugin.internalName)
                        iconCache[wrapper.plugin.name] = icon
                        iconCache[nameKey] = icon
                        iconCache[internalKey] = icon

                        // Also index by local plugin filename without extension when installed
                        installedOnline[internalKey]?.filePath?.let { path ->
                            val fileBase = runCatching { File(path).nameWithoutExtension }.getOrNull()
                            if (!fileBase.isNullOrBlank()) {
                                iconCache[normalizeKey(fileBase)] = icon
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Loads the plugin logo into [imageView] with safe error fallback.
     */
    fun ImageView.loadPluginLogo(apiName: String?) {
        val url = getIconUrl(apiName)
        if (url.isNullOrBlank()) {
            setImageResource(R.drawable.ic_baseline_extension_24)
            return
        }
        loadImage(url) {
            error {
                getImageFromDrawable(context ?: return@error null, R.drawable.ic_baseline_extension_24)
            }
        }
    }

    private fun normalizeKey(raw: String): String {
        return raw.trim()
            .removeSuffix("Provider")
            .removeSuffix("provider")
            .lowercase()
            .replace("[^a-z0-9]".toRegex(), "")
    }
}
