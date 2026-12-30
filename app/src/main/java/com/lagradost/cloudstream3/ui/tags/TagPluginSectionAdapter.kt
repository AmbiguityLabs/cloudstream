package com.lagradost.cloudstream3.ui.tags

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.ItemTagPluginFilterChipBinding
import com.lagradost.cloudstream3.databinding.ItemTagPluginSectionBinding
import com.lagradost.cloudstream3.databinding.ItemTagResultCardBinding
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.PluginIconHelper.loadPluginLogo
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.getImageFromDrawable

data class TagPluginFilterItem(
    val apiName: String?, // null = "All"
    val label: String,
    val count: Int,
    val isSelected: Boolean,
)

class TagPluginFilterAdapter(
    private val onFilterSelected: (String?) -> Unit
) : ListAdapter<TagPluginFilterItem, TagPluginFilterAdapter.FilterViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FilterViewHolder {
        val binding = ItemTagPluginFilterChipBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return FilterViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FilterViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class FilterViewHolder(
        private val binding: ItemTagPluginFilterChipBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: TagPluginFilterItem) {
            val ctx = binding.root.context
            binding.pluginFilterChipLabel.text = "${item.label} (${item.count})"

            if (item.apiName == null) {
                binding.pluginFilterChipLogo.setImageResource(R.drawable.ic_baseline_public_24)
            } else {
                binding.pluginFilterChipLogo.loadPluginLogo(item.apiName)
            }

            if (item.isSelected) {
                val primary = ctx.colorFromAttribute(R.attr.colorPrimary)
                binding.pluginFilterChipCard.setCardBackgroundColor(primary)
                binding.pluginFilterChipCard.strokeColor = primary
                binding.pluginFilterChipLabel.setTextColor(Color.BLACK)
            } else {
                binding.pluginFilterChipCard.setCardBackgroundColor(Color.parseColor("#232D36"))
                binding.pluginFilterChipCard.strokeColor = Color.parseColor("#34424E")
                binding.pluginFilterChipLabel.setTextColor(Color.WHITE)
            }

            binding.pluginFilterChipCard.setOnClickListener {
                onFilterSelected(item.apiName)
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<TagPluginFilterItem>() {
            override fun areItemsTheSame(
                oldItem: TagPluginFilterItem,
                newItem: TagPluginFilterItem
            ) = oldItem.apiName == newItem.apiName

            override fun areContentsTheSame(
                oldItem: TagPluginFilterItem,
                newItem: TagPluginFilterItem
            ) = oldItem == newItem
        }
    }
}

class TagPluginSectionAdapter(
    private val spanCount: Int,
    private val onItemClick: (SearchResponse) -> Unit,
    private val onLoadMore: (String) -> Unit,
) : ListAdapter<TagPluginSection, TagPluginSectionAdapter.SectionViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SectionViewHolder {
        val binding = ItemTagPluginSectionBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return SectionViewHolder(binding)
    }

    override fun onBindViewHolder(holder: SectionViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class SectionViewHolder(
        private val binding: ItemTagPluginSectionBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private val cardsAdapter = TagResultCardAdapter(onItemClick)

        init {
            binding.pluginSectionItems.apply {
                layoutManager = GridLayoutManager(context, spanCount.coerceAtLeast(2))
                adapter = cardsAdapter
                isNestedScrollingEnabled = false
            }
        }

        fun bind(section: TagPluginSection) {
            binding.pluginSectionLogo.loadPluginLogo(section.apiName)
            binding.pluginSectionName.text = section.apiName
            binding.pluginSectionCount.text = section.items.size.toString()

            binding.pluginSectionLoading.isVisible = section.isLoadingMore
            binding.pluginSectionLoadMore.isGone = !section.hasNext || section.isLoadingMore
            binding.pluginSectionLoadMore.setOnClickListener {
                onLoadMore(section.apiName)
            }

            cardsAdapter.submitList(section.items)
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<TagPluginSection>() {
            override fun areItemsTheSame(
                oldItem: TagPluginSection,
                newItem: TagPluginSection
            ) = oldItem.apiName == newItem.apiName

            override fun areContentsTheSame(
                oldItem: TagPluginSection,
                newItem: TagPluginSection
            ) = oldItem == newItem
        }
    }
}

class TagResultCardAdapter(
    private val onItemClick: (SearchResponse) -> Unit
) : ListAdapter<SearchResponse, TagResultCardAdapter.CardViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CardViewHolder {
        val binding = ItemTagResultCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return CardViewHolder(binding)
    }

    override fun onBindViewHolder(holder: CardViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class CardViewHolder(
        private val binding: ItemTagResultCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SearchResponse) {
            binding.tagCardTitle.text = item.name
            val qualityText = item.quality?.name?.replace("_", " ")
            binding.tagCardQuality.isGone = qualityText.isNullOrBlank()
            binding.tagCardQuality.text = qualityText

            binding.tagCardPoster.loadImage(item.posterUrl, headers = item.posterHeaders) {
                error {
                    getImageFromDrawable(
                        binding.tagCardPoster.context,
                        R.drawable.default_cover
                    )
                }
            }

            binding.root.setOnClickListener {
                onItemClick(item)
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<SearchResponse>() {
            override fun areItemsTheSame(
                oldItem: SearchResponse,
                newItem: SearchResponse
            ) = oldItem.apiName == newItem.apiName && oldItem.url == newItem.url

            override fun areContentsTheSame(
                oldItem: SearchResponse,
                newItem: SearchResponse
            ) = oldItem.name == newItem.name &&
                oldItem.posterUrl == newItem.posterUrl &&
                oldItem.quality == newItem.quality
        }
    }
}
