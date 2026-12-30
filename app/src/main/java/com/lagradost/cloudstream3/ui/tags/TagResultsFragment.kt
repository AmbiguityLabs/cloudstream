package com.lagradost.cloudstream3.ui.tags

import android.os.Bundle
import android.view.View
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.FragmentTagResultsBinding
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.utils.AppContextUtils.filterProviderByPreferredMedia
import com.lagradost.cloudstream3.utils.AppContextUtils.loadSearchResult
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.getSpanCount
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage

/**
 * Dedicated tag results screen.
 * Displays results grouped per plugin WITH each plugin's logo and NO search bar UI.
 */
class TagResultsFragment : BaseFragment<FragmentTagResultsBinding>(
    BindingCreator.Inflate(FragmentTagResultsBinding::inflate)
) {

    private lateinit var viewModel: TagResultsViewModel
    private lateinit var sectionAdapter: TagPluginSectionAdapter
    private lateinit var filterAdapter: TagPluginFilterAdapter

    private var tag: String = ""
    private var providerName: String? = null
    private var latestSections: List<TagPluginSection> = emptyList()
    private var selectedPlugin: String? = null

    override fun fixLayout(view: View) {
        fixSystemBarsPadding(view)
    }

    override fun onBindingCreated(binding: FragmentTagResultsBinding) {
        tag = arguments?.getString(ARG_TAG).orEmpty().trim()
        providerName = arguments?.getString(ARG_PROVIDER_NAME)?.takeIf { it.isNotBlank() }

        viewModel = ViewModelProvider(this)[TagResultsViewModel::class.java]

        val spanCount = (context?.getSpanCount() ?: 3).coerceAtLeast(3)

        filterAdapter = TagPluginFilterAdapter { selected ->
            viewModel.selectPluginFilter(selected)
        }
        binding.tagResultsPluginFilters.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            adapter = filterAdapter
            itemAnimator = null
        }

        sectionAdapter = TagPluginSectionAdapter(
            spanCount = spanCount,
            onItemClick = { card ->
                activity.loadSearchResult(card)
            },
            onLoadMore = { apiName ->
                viewModel.loadMoreForPlugin(apiName)
            }
        )
        binding.tagResultsSectionsList.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
            adapter = sectionAdapter
            itemAnimator = null
        }

        binding.tagResultsTitle.text = tag
        binding.tagResultsBack.setOnClickListener {
            activity?.popCurrentPage()
        }
        binding.tagResultsRefresh.setOnClickListener {
            startLoad(forceReload = true)
        }

        observe(viewModel.sections) { sections ->
            latestSections = sections
            renderState(binding)
        }

        observe(viewModel.selectedPlugin) { selected ->
            selectedPlugin = selected
            renderState(binding)
        }

        observe(viewModel.isLoading) { loading ->
            binding.tagResultsLoadingBar.isVisible = loading
            renderState(binding)
        }

        observe(viewModel.iconsReady) { ready ->
            if (ready) {
                sectionAdapter.notifyDataSetChanged()
                filterAdapter.notifyDataSetChanged()
            }
        }

        startLoad(forceReload = false)
    }

    private fun startLoad(forceReload: Boolean) {
        val preferredProviders = context
            ?.filterProviderByPreferredMedia(hasHomePageIsRequired = false)
            ?.map { it.name }
            ?.toSet()
            ?: emptySet()

        viewModel.loadTag(
            tag = tag,
            singleProviderName = providerName,
            preferredProviderNames = preferredProviders,
            forceReload = forceReload
        )
    }

    private fun renderState(binding: FragmentTagResultsBinding) {
        val isLoading = viewModel.isLoading.value == true
        val visibleSections = if (selectedPlugin == null) {
            latestSections
        } else {
            latestSections.filter { it.apiName == selectedPlugin }
        }

        val totalItems = latestSections.sumOf { it.items.size }
        binding.tagResultsSubtitle.text = when {
            providerName != null -> getString(
                R.string.tag_results_subtitle_single,
                providerName,
                totalItems
            )
            latestSections.isNotEmpty() -> getString(
                R.string.tag_results_subtitle_multi,
                latestSections.size,
                totalItems
            )
            isLoading -> getString(R.string.tag_loading_plugins)
            else -> getString(R.string.tag_no_results)
        }

        val showFilters = providerName == null && latestSections.size > 1
        binding.tagResultsPluginFilters.isVisible = showFilters
        if (showFilters) {
            val filters = buildList {
                add(
                    TagPluginFilterItem(
                        apiName = null,
                        label = getString(R.string.tag_filter_all),
                        count = totalItems,
                        isSelected = selectedPlugin == null
                    )
                )
                latestSections.forEach { section ->
                    add(
                        TagPluginFilterItem(
                            apiName = section.apiName,
                            label = section.apiName,
                            count = section.items.size,
                            isSelected = selectedPlugin == section.apiName
                        )
                    )
                }
            }
            filterAdapter.submitList(filters)
        }

        sectionAdapter.submitList(visibleSections)
        binding.tagResultsEmptyState.isGone = isLoading || visibleSections.isNotEmpty()
    }

    companion object {
        const val ARG_TAG = "tag"
        const val ARG_PROVIDER_NAME = "providerName"

        fun newArgs(tag: String, providerName: String? = null): Bundle = Bundle().apply {
            putString(ARG_TAG, tag)
            if (!providerName.isNullOrBlank()) {
                putString(ARG_PROVIDER_NAME, providerName)
            }
        }
    }
}
