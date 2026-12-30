package com.lagradost.cloudstream3.ui.watch

import android.graphics.Color
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isGone
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.ItemWatchEpisodeChipBinding
import com.lagradost.cloudstream3.databinding.ItemWatchRecommendationBinding
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.PluginIconHelper.loadPluginLogo
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.getImageFromDrawable

class WatchRecommendationAdapter(
    private val onClick: (SearchResponse) -> Unit
) : ListAdapter<SearchResponse, WatchRecommendationAdapter.RecViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecViewHolder {
        val binding = ItemWatchRecommendationBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return RecViewHolder(binding)
    }

    override fun onBindViewHolder(holder: RecViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RecViewHolder(
        private val binding: ItemWatchRecommendationBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: SearchResponse) {
            binding.watchRecTitle.text = item.name
            binding.watchRecPluginName.text = item.apiName
            binding.watchRecPluginLogo.loadPluginLogo(item.apiName)

            val qualityText = item.quality?.name?.replace("_", " ")
            binding.watchRecQuality.isGone = qualityText.isNullOrBlank()
            binding.watchRecQuality.text = qualityText

            val metaParts = buildList {
                item.type?.name?.takeIf { it.isNotBlank() }?.let { add(it) }
                item.score?.toStringNull(0.01, 10, decimals = 1)?.let { add("★ $it") }
            }
            val metaText = metaParts.joinToString(" • ")
            binding.watchRecMeta.isGone = metaText.isBlank()
            binding.watchRecMeta.text = metaText

            binding.watchRecThumb.loadImage(item.posterUrl, headers = item.posterHeaders) {
                error {
                    getImageFromDrawable(
                        binding.watchRecThumb.context,
                        R.drawable.default_cover
                    )
                }
            }

            binding.root.setOnClickListener {
                onClick(item)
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
                oldItem.quality == newItem.quality &&
                oldItem.score == newItem.score
        }
    }
}

class WatchEpisodeChipAdapter(
    private val onEpisodeSelected: (Int) -> Unit
) : ListAdapter<WatchPlayableEpisode, WatchEpisodeChipAdapter.EpisodeViewHolder>(DIFF) {

    var selectedIndex: Int = 0
        set(value) {
            val prev = field
            field = value
            if (prev != value) {
                notifyItemChanged(prev)
                notifyItemChanged(value)
            }
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EpisodeViewHolder {
        val binding = ItemWatchEpisodeChipBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return EpisodeViewHolder(binding)
    }

    override fun onBindViewHolder(holder: EpisodeViewHolder, position: Int) {
        holder.bind(getItem(position), position)
    }

    inner class EpisodeViewHolder(
        private val binding: ItemWatchEpisodeChipBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: WatchPlayableEpisode, position: Int) {
            val ctx = binding.root.context
            binding.watchEpisodeChipText.text = item.label
            val isSelected = position == selectedIndex

            if (isSelected) {
                val primary = ctx.colorFromAttribute(R.attr.colorPrimary)
                binding.watchEpisodeChipCard.setCardBackgroundColor(primary)
                binding.watchEpisodeChipCard.strokeColor = primary
                binding.watchEpisodeChipText.setTextColor(Color.BLACK)
            } else {
                binding.watchEpisodeChipCard.setCardBackgroundColor(Color.parseColor("#232D36"))
                binding.watchEpisodeChipCard.strokeColor = Color.parseColor("#34424E")
                binding.watchEpisodeChipText.setTextColor(Color.WHITE)
            }

            binding.watchEpisodeChipCard.setOnClickListener {
                onEpisodeSelected(position)
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<WatchPlayableEpisode>() {
            override fun areItemsTheSame(
                oldItem: WatchPlayableEpisode,
                newItem: WatchPlayableEpisode
            ) = oldItem.data == newItem.data

            override fun areContentsTheSame(
                oldItem: WatchPlayableEpisode,
                newItem: WatchPlayableEpisode
            ) = oldItem == newItem
        }
    }
}
