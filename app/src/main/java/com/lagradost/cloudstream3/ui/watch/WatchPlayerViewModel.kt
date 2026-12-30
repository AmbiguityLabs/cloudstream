package com.lagradost.cloudstream3.ui.watch

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.ui.player.PlayerSubtitleHelper
import com.lagradost.cloudstream3.ui.player.SubtitleData
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.PluginIconHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList

data class WatchPlayableEpisode(
    val label: String,
    val data: String,
)

data class WatchStreamState(
    val isLoading: Boolean = false,
    val links: List<ExtractorLink> = emptyList(),
    val subtitles: List<SubtitleData> = emptyList(),
    val selectedIndex: Int = 0,
    val errorMessage: String? = null,
)

class WatchPlayerViewModel : ViewModel() {

    private val _media = MutableLiveData<LoadResponse?>(null)
    val media: LiveData<LoadResponse?> = _media

    private val _recommendations = MutableLiveData<List<SearchResponse>>(emptyList())
    val recommendations: LiveData<List<SearchResponse>> = _recommendations

    private val _recommendationResult = MutableLiveData<RecommendationResult?>(null)
    val recommendationResult: LiveData<RecommendationResult?> = _recommendationResult

    private val _isLoadingRecommendations = MutableLiveData(false)
    val isLoadingRecommendations: LiveData<Boolean> = _isLoadingRecommendations

    private val _episodes = MutableLiveData<List<WatchPlayableEpisode>>(emptyList())
    val episodes: LiveData<List<WatchPlayableEpisode>> = _episodes

    private val _selectedEpisodeIndex = MutableLiveData(0)
    val selectedEpisodeIndex: LiveData<Int> = _selectedEpisodeIndex

    private val _streamState = MutableLiveData(WatchStreamState())
    val streamState: LiveData<WatchStreamState> = _streamState

    private val _iconsReady = MutableLiveData(false)
    val iconsReady: LiveData<Boolean> = _iconsReady

    private var currentUrl: String = ""
    private var currentApiName: String = ""
    private var currentLoadId = 0
    private var currentLinkId = 0
    private var loadJob: Job? = null
    private var linksJob: Job? = null
    private var recsJob: Job? = null

    fun hasLoadedTarget(url: String, apiName: String): Boolean {
        return currentUrl == url && currentApiName == apiName && _media.value != null
    }

    fun loadItem(
        url: String,
        apiName: String,
        fallbackTitle: String? = null,
        fallbackPoster: String? = null,
        forceReload: Boolean = false,
    ) {
        if (url.isBlank() || apiName.isBlank()) return
        if (!forceReload && hasLoadedTarget(url, apiName)) return

        currentUrl = url
        currentApiName = apiName
        currentLoadId++
        val loadId = currentLoadId

        loadJob?.cancel()
        linksJob?.cancel()
        recsJob?.cancel()

        _media.postValue(null)
        _episodes.postValue(emptyList())
        _selectedEpisodeIndex.postValue(0)
        _streamState.postValue(WatchStreamState(isLoading = true))

        loadJob = viewModelScope.launchSafe {
            withContext(Dispatchers.IO) {
                // Ensure plugin logos are warm-cached for header and recommendations
                PluginIconHelper.warmCache()
                _iconsReady.postValue(true)

                val api = getApiFromNameNull(apiName)
                if (api == null) {
                    if (loadId == currentLoadId) {
                        _streamState.postValue(
                            WatchStreamState(
                                isLoading = false,
                                errorMessage = fallbackTitle ?: apiName
                            )
                        )
                    }
                    return@withContext
                }

                val repo = APIRepository(api)
                val loaded = repo.load(url)
                if (loadId != currentLoadId) return@withContext

                when (loaded) {
                    is Resource.Success -> {
                        val response = loaded.value
                        if (response.posterUrl.isNullOrBlank() && !fallbackPoster.isNullOrBlank()) {
                            response.posterUrl = fallbackPoster
                        }
                        _media.postValue(response)

                        // Show direct plugin recs immediately while smart engine refines/falls back
                        val immediateRecs = response.recommendations
                            ?.filterNot { it.url == response.url && it.apiName == response.apiName }
                            .orEmpty()
                        if (immediateRecs.isNotEmpty()) {
                            _recommendations.postValue(immediateRecs)
                        }
                        fetchSmartRecommendations(
                            response = response,
                            loadId = loadId,
                            forceRefresh = false,
                            preferRandomCategory = false
                        )

                        val playableEpisodes = extractPlayableEpisodes(response)
                        _episodes.postValue(playableEpisodes)
                        _selectedEpisodeIndex.postValue(0)

                        if (playableEpisodes.isNotEmpty()) {
                            loadLinksForData(
                                apiName = response.apiName,
                                data = playableEpisodes[0].data,
                                episodeIndex = 0
                            )
                        } else {
                            _streamState.postValue(
                                WatchStreamState(
                                    isLoading = false,
                                    errorMessage = "No playable stream found"
                                )
                            )
                        }
                    }

                    is Resource.Failure -> {
                        _streamState.postValue(
                            WatchStreamState(
                                isLoading = false,
                                errorMessage = loaded.errorString.ifBlank { "Failed to load media" }
                            )
                        )
                    }

                    is Resource.Loading -> Unit
                }
            }
        }
    }

    fun refreshRecommendations(preferRandomCategory: Boolean = true) {
        val response = _media.value ?: return
        fetchSmartRecommendations(
            response = response,
            loadId = currentLoadId,
            forceRefresh = true,
            preferRandomCategory = preferRandomCategory
        )
    }

    private fun fetchSmartRecommendations(
        response: LoadResponse,
        loadId: Int,
        forceRefresh: Boolean,
        preferRandomCategory: Boolean,
    ) {
        recsJob?.cancel()
        _isLoadingRecommendations.postValue(true)
        recsJob = viewModelScope.launchSafe {
            withContext(Dispatchers.IO) {
                val result = RecommendationEngine.loadRecommendations(
                    response = response,
                    forceRefresh = forceRefresh,
                    preferRandomCategory = preferRandomCategory
                )
                if (loadId != currentLoadId) return@withContext
                _recommendationResult.postValue(result)
                _recommendations.postValue(result.items)
                _isLoadingRecommendations.postValue(false)
            }
        }
    }

    fun selectEpisode(index: Int) {
        val list = _episodes.value ?: return
        val episode = list.getOrNull(index) ?: return
        val apiName = _media.value?.apiName ?: currentApiName
        _selectedEpisodeIndex.value = index
        loadLinksForData(apiName = apiName, data = episode.data, episodeIndex = index)
    }

    fun selectMirror(index: Int) {
        val current = _streamState.value ?: return
        if (index !in current.links.indices) return
        _streamState.value = current.copy(selectedIndex = index)
    }

    fun retryCurrent() {
        val list = _episodes.value.orEmpty()
        val index = _selectedEpisodeIndex.value ?: 0
        val episode = list.getOrNull(index)
        if (episode != null) {
            loadLinksForData(
                apiName = _media.value?.apiName ?: currentApiName,
                data = episode.data,
                episodeIndex = index
            )
        } else {
            loadItem(url = currentUrl, apiName = currentApiName, forceReload = true)
        }
    }

    private fun loadLinksForData(apiName: String, data: String, episodeIndex: Int) {
        currentLinkId++
        val linkId = currentLinkId
        linksJob?.cancel()

        _selectedEpisodeIndex.postValue(episodeIndex)
        _streamState.postValue(WatchStreamState(isLoading = true))

        linksJob = viewModelScope.launchSafe {
            withContext(Dispatchers.IO) {
                val api = getApiFromNameNull(apiName)
                if (api == null) {
                    if (linkId == currentLinkId) {
                        _streamState.postValue(
                            WatchStreamState(isLoading = false, errorMessage = "Provider unavailable")
                        )
                    }
                    return@withContext
                }

                val collectedLinks = CopyOnWriteArrayList<ExtractorLink>()
                val collectedSubs = CopyOnWriteArrayList<SubtitleData>()
                var postedFirstPlayable = false

                val repo = APIRepository(api)
                repo.loadLinks(
                    data = data,
                    isCasting = false,
                    subtitleCallback = { subFile ->
                        val sub = PlayerSubtitleHelper.getSubtitleData(subFile)
                        if (sub.url.isNotBlank() && collectedSubs.none { it.url == sub.url }) {
                            collectedSubs.add(sub)
                        }
                    },
                    callback = { link ->
                        if (linkId != currentLinkId) return@loadLinks
                        if (link.url.isBlank()) return@loadLinks
                        if (link.type == ExtractorLinkType.MAGNET || link.type == ExtractorLinkType.TORRENT) {
                            return@loadLinks
                        }
                        if (collectedLinks.none { it.url == link.url }) {
                            collectedLinks.add(link)
                            // Start inline playback immediately once the first direct stream arrives
                            if (!postedFirstPlayable) {
                                postedFirstPlayable = true
                                _streamState.postValue(
                                    WatchStreamState(
                                        isLoading = false,
                                        links = collectedLinks.toList(),
                                        subtitles = collectedSubs.toList(),
                                        selectedIndex = 0
                                    )
                                )
                            }
                        }
                    }
                )

                if (linkId != currentLinkId) return@withContext

                val sortedLinks = collectedLinks.sortedByDescending { it.quality }
                if (sortedLinks.isEmpty()) {
                    _streamState.postValue(
                        WatchStreamState(
                            isLoading = false,
                            errorMessage = "No playable stream available"
                        )
                    )
                } else {
                    // Keep the already-playing stream selected when updating mirror list
                    val prevSelectedUrl = _streamState.value?.let { state ->
                        state.links.getOrNull(state.selectedIndex)?.url
                    }
                    val nextSelectedIndex = prevSelectedUrl
                        ?.let { url -> sortedLinks.indexOfFirst { it.url == url }.takeIf { it >= 0 } }
                        ?: 0

                    _streamState.postValue(
                        WatchStreamState(
                            isLoading = false,
                            links = sortedLinks,
                            subtitles = collectedSubs.toList(),
                            selectedIndex = nextSelectedIndex
                        )
                    )
                }
            }
        }
    }

    private fun extractPlayableEpisodes(response: LoadResponse): List<WatchPlayableEpisode> {
        return when (response) {
            is MovieLoadResponse -> {
                if (response.dataUrl.isNotBlank()) {
                    listOf(WatchPlayableEpisode(label = response.name, data = response.dataUrl))
                } else emptyList()
            }

            is LiveStreamLoadResponse -> {
                if (response.dataUrl.isNotBlank()) {
                    listOf(WatchPlayableEpisode(label = "Live", data = response.dataUrl))
                } else emptyList()
            }

            is TvSeriesLoadResponse -> {
                response.episodes.mapIndexedNotNull { idx, ep -> formatEpisode(ep, idx) }
            }

            is AnimeLoadResponse -> {
                val episodes = response.episodes.values.firstOrNull().orEmpty()
                episodes.mapIndexedNotNull { idx, ep -> formatEpisode(ep, idx) }
            }

            else -> emptyList()
        }
    }

    private fun formatEpisode(ep: Episode, index: Int): WatchPlayableEpisode? {
        if (ep.data.isBlank()) return null
        val number = ep.episode ?: (index + 1)
        val label = when {
            ep.season != null -> "S${ep.season} E$number"
            !ep.name.isNullOrBlank() && ep.name!!.length <= 16 -> ep.name!!
            else -> "Ep $number"
        }
        return WatchPlayableEpisode(label = label, data = ep.data)
    }
}
