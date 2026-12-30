package com.lagradost.cloudstream3.ui.tags

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lagradost.cloudstream3.APIHolder.apis
import com.lagradost.cloudstream3.APIHolder.getApiFromNameNull
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.amap
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.mvvm.launchSafe
import com.lagradost.cloudstream3.ui.APIRepository
import com.lagradost.cloudstream3.utils.PluginIconHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

data class TagPluginSection(
    val apiName: String,
    val items: List<SearchResponse>,
    val currentPage: Int = 1,
    val hasNext: Boolean = false,
    val isLoadingMore: Boolean = false,
)

class TagResultsViewModel : ViewModel() {

    private val _sections = MutableLiveData<List<TagPluginSection>>(emptyList())
    val sections: LiveData<List<TagPluginSection>> = _sections

    private val _isLoading = MutableLiveData(false)
    val isLoading: LiveData<Boolean> = _isLoading

    private val _selectedPlugin = MutableLiveData<String?>(null)
    val selectedPlugin: LiveData<String?> = _selectedPlugin

    private val _iconsReady = MutableLiveData(false)
    val iconsReady: LiveData<Boolean> = _iconsReady

    private val sectionMap = LinkedHashMap<String, TagPluginSection>()
    private val loadingMoreSet = mutableSetOf<String>()

    private var activeTag: String = ""
    private var activeProviders: Set<String>? = null
    private var currentRequestId = 0
    private var loadJob: Job? = null

    fun selectPluginFilter(apiName: String?) {
        _selectedPlugin.value = apiName
    }

    fun loadTag(
        tag: String,
        singleProviderName: String?,
        preferredProviderNames: Set<String>,
        forceReload: Boolean = false
    ) {
        val cleanedTag = tag.trim()
        if (cleanedTag.isBlank()) return

        if (!forceReload && activeTag == cleanedTag && sectionMap.isNotEmpty()) {
            return
        }

        activeTag = cleanedTag
        val targetProviders = if (!singleProviderName.isNullOrBlank()) {
            setOf(singleProviderName)
        } else {
            preferredProviderNames
        }
        activeProviders = targetProviders

        currentRequestId++
        val requestId = currentRequestId
        loadJob?.cancel()

        synchronized(sectionMap) {
            sectionMap.clear()
        }
        loadingMoreSet.clear()
        _selectedPlugin.postValue(null)
        _sections.postValue(emptyList())
        _isLoading.postValue(true)

        loadJob = viewModelScope.launchSafe {
            withContext(Dispatchers.IO) {
                // Warm repo plugin iconUrl cache in parallel with initial lookup
                PluginIconHelper.warmCache()
                _iconsReady.postValue(true)

                val repos = if (!singleProviderName.isNullOrBlank()) {
                    val api = getApiFromNameNull(singleProviderName)
                    if (api != null) listOf(APIRepository(api)) else emptyList()
                } else {
                    apis.withLock {
                        apis.filter { api ->
                            targetProviders.isEmpty() || targetProviders.contains(api.name)
                        }.map { APIRepository(it) }
                    }
                }

                if (repos.isEmpty() || requestId != currentRequestId) {
                    _isLoading.postValue(false)
                    return@withContext
                }

                repos.amap { repo ->
                    val response = repo.search(cleanedTag, 1)
                    if (requestId != currentRequestId) return@amap

                    if (response is Resource.Success && response.value.items.isNotEmpty()) {
                        val section = TagPluginSection(
                            apiName = repo.name,
                            items = response.value.items.distinctBy { it.url },
                            currentPage = 1,
                            hasNext = response.value.hasNext,
                            isLoadingMore = false
                        )
                        val snapshot = synchronized(sectionMap) {
                            sectionMap[repo.name] = section
                            sectionMap.values.toList()
                        }
                        _sections.postValue(snapshot)
                    }
                }

                if (requestId == currentRequestId) {
                    _isLoading.postValue(false)
                }
            }
        }
    }

    fun loadMoreForPlugin(apiName: String) {
        val current = synchronized(sectionMap) { sectionMap[apiName] } ?: return
        if (!current.hasNext || !loadingMoreSet.add(apiName)) return

        val requestId = currentRequestId
        val nextPage = current.currentPage + 1

        synchronized(sectionMap) {
            sectionMap[apiName] = current.copy(isLoadingMore = true)
            _sections.postValue(sectionMap.values.toList())
        }

        viewModelScope.launchSafe {
            withContext(Dispatchers.IO) {
                try {
                    val api = getApiFromNameNull(apiName) ?: return@withContext
                    val res = APIRepository(api).search(activeTag, nextPage)
                    if (requestId != currentRequestId) return@withContext

                    synchronized(sectionMap) {
                        val latest = sectionMap[apiName] ?: return@synchronized
                        if (res is Resource.Success && res.value.items.isNotEmpty()) {
                            sectionMap[apiName] = latest.copy(
                                items = (latest.items + res.value.items).distinctBy { it.url },
                                currentPage = nextPage,
                                hasNext = res.value.hasNext,
                                isLoadingMore = false
                            )
                        } else {
                            sectionMap[apiName] = latest.copy(
                                hasNext = false,
                                isLoadingMore = false
                            )
                        }
                        _sections.postValue(sectionMap.values.toList())
                    }
                } finally {
                    loadingMoreSet.remove(apiName)
                }
            }
        }
    }
}
