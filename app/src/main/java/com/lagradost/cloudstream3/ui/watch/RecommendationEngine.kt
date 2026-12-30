package com.lagradost.cloudstream3.ui.watch

import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.PluginIconHelper
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

enum class RecommendationSourceType {
    PLUGIN_DIRECT,
    TAG_MIX,
    HOMEPAGE_CATEGORY,
}

data class RecommendationResult(
    val items: List<SearchResponse>,
    val sourceType: RecommendationSourceType,
    val sourceLabel: String,
    val matchedTags: List<String> = emptyList(),
)

/**
 * Multi-tier recommendation resolver shared by WatchPlayerFragment and fullscreen
 * player swipe-over overlays so both stay perfectly synced:
 *
 * 1. Direct plugin recommendations (`LoadResponse.recommendations`).
 * 2. Optimized mixed-tag search queries (e.g., Action + Horror + Thrilling ->
 *    combined mixed query + parallel single-tag queries, scored & ranked by overlap).
 * 3. Homepage random/tag-matched category fallback (`APIRepository.getMainPage`).
 */
object RecommendationEngine {

    private const val CACHE_TTL_MS = 15 * 60 * 1000L // 15 minutes
    private const val MAX_RECOMMENDATIONS = 24
    private const val MIN_GOOD_COUNT = 6

    private data class CacheEntry(
        val result: RecommendationResult,
        val timestampMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    private fun cacheKey(apiName: String, url: String): String = "$apiName|$url"

    fun getCached(apiName: String?, url: String?): RecommendationResult? {
        if (apiName.isNullOrBlank() || url.isNullOrBlank()) return null
        val entry = cache[cacheKey(apiName, url)] ?: return null
        if (System.currentTimeMillis() - entry.timestampMs > CACHE_TTL_MS) {
            cache.remove(cacheKey(apiName, url))
            return null
        }
        return entry.result
    }

    suspend fun loadRecommendations(
        response: LoadResponse,
        forceRefresh: Boolean = false,
        preferRandomCategory: Boolean = false,
    ): RecommendationResult {
        val key = cacheKey(response.apiName, response.url)
        if (!forceRefresh && !preferRandomCategory) {
            getCached(response.apiName, response.url)?.let { return it }
        }

        // Warm plugin icon metadata so every card shows its plugin logo
        PluginIconHelper.warmCache()

        val excludedKey = "${response.apiName}|${response.url}"
        val api = getApiFromNameNull(response.apiName)
        val repo = api?.let { APIRepository(it) }

        val topTags = selectBestTags(response.tags)

        // Tier 1: Direct plugin recommendations
        val directRecs = response.recommendations
            .orEmpty()
            .filterNot { isSameItem(it, excludedKey) }
            .distinctBy { "${it.apiName}|${it.url}" }

        if (!preferRandomCategory && directRecs.size >= MIN_GOOD_COUNT) {
            return RecommendationResult(
                items = directRecs.take(MAX_RECOMMENDATIONS),
                sourceType = RecommendationSourceType.PLUGIN_DIRECT,
                sourceLabel = response.apiName,
            ).also { cache[key] = CacheEntry(it, System.currentTimeMillis()) }
        }

        // Tier 2: Optimized mixed-tag queries (combined + parallel single-tag scored blend)
        if (!preferRandomCategory && repo != null && topTags.isNotEmpty()) {
            val tagCandidates = queryByOptimizedTags(
                repo = repo,
                tags = topTags,
                excludedKey = excludedKey,
                preferredApiName = response.apiName,
            )

            val merged = (directRecs + tagCandidates)
                .distinctBy { "${it.apiName}|${it.url}" }
                .take(MAX_RECOMMENDATIONS)

            if (merged.size >= 4 || (directRecs.isEmpty() && tagCandidates.isNotEmpty())) {
                return RecommendationResult(
                    items = merged,
                    sourceType = if (directRecs.size >= tagCandidates.size && directRecs.isNotEmpty()) {
                        RecommendationSourceType.PLUGIN_DIRECT
                    } else {
                        RecommendationSourceType.TAG_MIX
                    },
                    sourceLabel = topTags.joinToString(" • "),
                    matchedTags = topTags,
                ).also { cache[key] = CacheEntry(it, System.currentTimeMillis()) }
            }
        }

        // Tier 3: Homepage random / tag-matched category fallback
        if (repo != null && repo.hasMainPage) {
            val homepageResult = loadFromHomepageCategory(
                repo = repo,
                tags = topTags,
                excludedKey = excludedKey,
                randomize = preferRandomCategory,
            )
            if (homepageResult != null && homepageResult.items.isNotEmpty()) {
                val merged = (directRecs + homepageResult.items)
                    .distinctBy { "${it.apiName}|${it.url}" }
                    .take(MAX_RECOMMENDATIONS)
                return homepageResult.copy(items = merged)
                    .also { cache[key] = CacheEntry(it, System.currentTimeMillis()) }
            }
        }

        return RecommendationResult(
            items = directRecs.take(MAX_RECOMMENDATIONS),
            sourceType = if (directRecs.isNotEmpty()) {
                RecommendationSourceType.PLUGIN_DIRECT
            } else {
                RecommendationSourceType.HOMEPAGE_CATEGORY
            },
            sourceLabel = if (topTags.isNotEmpty()) topTags.joinToString(" • ") else response.apiName,
            matchedTags = topTags,
        )
    }

    /**
     * Selects up to 3 clean, distinct, meaningful tags to form the optimal mixed query.
     */
    private fun selectBestTags(rawTags: List<String>?): List<String> {
        if (rawTags.isNullOrEmpty()) return emptyList()
        val seen = mutableSetOf<String>()
        return rawTags.mapNotNull { raw ->
            val cleaned = raw.trim()
                .replace(Regex("[♀♂•|/]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val normalized = cleaned.lowercase()
            if (cleaned.length < 2 || cleaned.length > 28) return@mapNotNull null
            if (!seen.add(normalized)) return@mapNotNull null
            cleaned
        }.take(3)
    }

    /**
     * Builds an optimized query batch from [tags]:
     * - One combined query joining top 2 tags (e.g. "Action Horror")
     * - Parallel individual tag queries (up to 3 tags)
     * Scores candidates by multi-tag overlap, mixed-query match, title keyword match,
     * same-provider preference, and poster availability.
     */
    private suspend fun queryByOptimizedTags(
        repo: APIRepository,
        tags: List<String>,
        excludedKey: String,
        preferredApiName: String,
    ): List<SearchResponse> {
        data class TaggedQuery(val query: String, val isMixed: Boolean, val weight: Double)

        val queries = buildList {
            if (tags.size >= 2) {
                add(TaggedQuery(query = "${tags[0]} ${tags[1]}", isMixed = true, weight = 5.0))
            }
            tags.forEach { tag ->
                add(TaggedQuery(query = tag, isMixed = false, weight = 2.5))
            }
        }

        val queryResults = queries.amap { tq ->
            val res = repo.search(tq.query, 1)
            if (res is Resource.Success) tq to res.value.items else tq to emptyList()
        }

        val lowerTags = tags.map { it.lowercase() }
        val scoreMap = LinkedHashMap<String, Double>()
        val itemMap = LinkedHashMap<String, SearchResponse>()
        val hitCountMap = LinkedHashMap<String, Int>()

        for ((tq, items) in queryResults) {
            items.forEachIndexed { idx, item ->
                if (isSameItem(item, excludedKey)) return@forEachIndexed
                val itemKey = "${item.apiName}|${item.url}"
                itemMap.putIfAbsent(itemKey, item)

                val rankBonus = ((20 - idx).coerceAtLeast(0)) * 0.08
                var delta = tq.weight + rankBonus

                // Reward items appearing across multiple distinct tag queries
                val prevHits = hitCountMap.getOrDefault(itemKey, 0)
                hitCountMap[itemKey] = prevHits + 1
                if (prevHits >= 1 && !tq.isMixed) {
                    delta += 3.0
                }

                if (prevHits == 0) {
                    val lowerTitle = item.name.lowercase()
                    lowerTags.forEach { tagToken ->
                        if (lowerTitle.contains(tagToken)) delta += 2.0
                    }
                    if (item.apiName == preferredApiName) delta += 1.0
                    if (!item.posterUrl.isNullOrBlank()) delta += 0.8
                    if (item.quality != null) delta += 0.4
                }

                scoreMap[itemKey] = (scoreMap[itemKey] ?: 0.0) + delta
            }
        }

        return scoreMap.entries
            .sortedByDescending { it.value }
            .mapNotNull { itemMap[it.key] }
    }

    /**
     * Fetches a single fast homepage category instead of loading all tabs.
     * Prefers a category whose title matches the current video's tags; otherwise picks
     * a random category from the provider's homepage.
     */
    private suspend fun loadFromHomepageCategory(
        repo: APIRepository,
        tags: List<String>,
        excludedKey: String,
        randomize: Boolean,
    ): RecommendationResult? {
        val mainPageDefs = repo.mainPage
        val targetIndex = if (mainPageDefs.isNotEmpty()) {
            val lowerTags = tags.map { it.lowercase() }
            val tagMatchIndex = if (!randomize && lowerTags.isNotEmpty()) {
                mainPageDefs.indexOfFirst { def ->
                    val nameLower = def.name.lowercase()
                    lowerTags.any { token -> nameLower.contains(token) }
                }
            } else -1

            if (tagMatchIndex >= 0) tagMatchIndex
            else Random.nextInt(mainPageDefs.size)
        } else null

        val response = repo.getMainPage(page = 1, nameIndex = targetIndex)
        val categories = (response as? Resource.Success)
            ?.value
            ?.filterNotNull()
            ?.flatMap { it.items }
            ?.filter { it.list.isNotEmpty() }
            .orEmpty()

        if (categories.isEmpty()) return null

        val chosen: HomePageList = selectBestCategory(categories, tags, randomize)
        val filtered = chosen.list
            .filterNot { isSameItem(it, excludedKey) }
            .distinctBy { "${it.apiName}|${it.url}" }
            .let { if (randomize) it.shuffled() else it }

        if (filtered.isEmpty()) return null

        return RecommendationResult(
            items = filtered.take(MAX_RECOMMENDATIONS),
            sourceType = RecommendationSourceType.HOMEPAGE_CATEGORY,
            sourceLabel = chosen.name.ifBlank { repo.name },
            matchedTags = tags,
        )
    }

    private fun selectBestCategory(
        categories: List<HomePageList>,
        tags: List<String>,
        randomize: Boolean,
    ): HomePageList {
        if (!randomize && tags.isNotEmpty()) {
            val lowerTags = tags.map { it.lowercase() }
            val match = categories.firstOrNull { cat ->
                val name = cat.name.lowercase()
                lowerTags.any { token -> name.contains(token) }
            }
            if (match != null) return match
        }
        return categories.random()
    }

    private fun isSameItem(item: SearchResponse, excludedKey: String): Boolean {
        return "${item.apiName}|${item.url}" == excludedKey
    }
}
