package com.lagradost.cloudstream3.ui.watch

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.ItemPlayerRecOverlayBinding
import com.lagradost.cloudstream3.databinding.OverlayPlayerRecommendationsBinding
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.PluginIconHelper.loadPluginLogo
import com.lagradost.cloudstream3.utils.getImageFromDrawable
import kotlin.math.abs

/**
 * Reusable controller for the YouTube-style right-side swipe-over recommendations overlay.
 * Works identically inside fullscreen [GeneratorPlayer] and fullscreen [WatchPlayerFragment].
 */
class PlayerRecommendationsOverlay(
    private val binding: OverlayPlayerRecommendationsBinding,
    private val onItemClick: (SearchResponse) -> Unit,
    private val onRefreshClick: () -> Unit,
    private val onVisibilityChanged: (Boolean) -> Unit = {},
) {
    private val adapter = OverlayRecAdapter { item ->
        hide()
        onItemClick(item)
    }

    var isOpen: Boolean = false
        private set

    private var dragStartX = 0f
    private var dragStartY = 0f
    private var isDraggingPanel = false

    init {
        binding.playerRecList.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
            adapter = this@PlayerRecommendationsOverlay.adapter
            itemAnimator = null
        }

        binding.playerRecEdgeHandle.setOnClickListener { show() }
        binding.playerRecScrim.setOnClickListener { hide() }
        binding.playerRecClose.setOnClickListener { hide() }
        binding.playerRecRefresh.setOnClickListener { onRefreshClick() }
        binding.playerRecRetry.setOnClickListener { onRefreshClick() }

        attachSwipeGestures()
    }

    fun setHandleVisible(visible: Boolean) {
        binding.playerRecEdgeHandle.isVisible = visible && !isOpen
    }

    fun setLoading(loading: Boolean) {
        binding.playerRecLoading.isVisible = loading
        if (loading) {
            binding.playerRecEmpty.isGone = true
        }
    }

    fun submitResult(result: RecommendationResult) {
        binding.playerRecLoading.isGone = true
        adapter.submitList(result.items)

        val isEmpty = result.items.isEmpty()
        binding.playerRecEmpty.isVisible = isEmpty
        binding.playerRecList.isGone = isEmpty

        val ctx = binding.root.context
        when (result.sourceType) {
            RecommendationSourceType.PLUGIN_DIRECT -> {
                binding.playerRecSourceIcon.setImageResource(R.drawable.ic_baseline_extension_24)
                binding.playerRecSourceLabel.text = ctx.getString(R.string.rec_source_plugin, result.sourceLabel)
            }
            RecommendationSourceType.TAG_MIX -> {
                binding.playerRecSourceIcon.setImageResource(R.drawable.label_24px)
                binding.playerRecSourceLabel.text = result.sourceLabel
            }
            RecommendationSourceType.HOMEPAGE_CATEGORY -> {
                binding.playerRecSourceIcon.setImageResource(R.drawable.ic_baseline_public_24)
                binding.playerRecSourceLabel.text = result.sourceLabel
            }
        }
    }

    fun notifyIconsUpdated() {
        adapter.notifyDataSetChanged()
    }

    fun show() {
        if (isOpen) return
        isOpen = true
        onVisibilityChanged(true)

        binding.playerRecEdgeHandle.isVisible = false
        binding.playerRecScrim.apply {
            isVisible = true
            alpha = 0f
            animate()
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        binding.playerRecPanel.apply {
            isVisible = true
            post {
                val panelWidth = width.takeIf { it > 0 }?.toFloat() ?: 900f
                translationX = panelWidth
                animate()
                    .translationX(0f)
                    .setDuration(260L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        onVisibilityChanged(false)

        binding.playerRecScrim.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                binding.playerRecScrim.isGone = true
            }
            .start()

        val panel = binding.playerRecPanel
        val targetX = panel.width.takeIf { it > 0 }?.toFloat() ?: 900f
        panel.animate()
            .translationX(targetX)
            .setDuration(210L)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                panel.isGone = true
                panel.translationX = 0f
                binding.playerRecEdgeHandle.isVisible = true
            }
            .start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachSwipeGestures() {
        // Right-edge pill supports both tap AND smooth left drag to open
        binding.playerRecEdgeHandle.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = dragStartX - event.rawX
                    val dy = abs(dragStartY - event.rawY)
                    if (dx > 28f && dx > dy) {
                        show()
                        true
                    } else false
                }
                else -> {
                    if (event.actionMasked == MotionEvent.ACTION_UP && abs(dragStartX - event.rawX) < 16f) {
                        v.performClick()
                    }
                    false
                }
            }
        }

        // Swipe right on the panel to dismiss smoothly back off-screen
        binding.playerRecPanel.setOnTouchListener { panel, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStartX = event.rawX
                    dragStartY = event.rawY
                    isDraggingPanel = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - dragStartX
                    val dy = abs(event.rawY - dragStartY)
                    if (!isDraggingPanel && dx > 24f && dx > dy) {
                        isDraggingPanel = true
                    }
                    if (isDraggingPanel && dx > 0f) {
                        panel.translationX = dx
                        val progress = (dx / panel.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        binding.playerRecScrim.alpha = 1f - progress
                    }
                    isDraggingPanel
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (isDraggingPanel) {
                        isDraggingPanel = false
                        val threshold = panel.width * 0.30f
                        if (panel.translationX > threshold) {
                            hide()
                        } else {
                            panel.animate().translationX(0f).setDuration(160L).start()
                            binding.playerRecScrim.animate().alpha(1f).setDuration(160L).start()
                        }
                        true
                    } else false
                }
                else -> false
            }
        }
    }

    private class OverlayRecAdapter(
        private val onClick: (SearchResponse) -> Unit
    ) : ListAdapter<SearchResponse, OverlayRecAdapter.ViewHolder>(DIFF) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemPlayerRecOverlayBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(getItem(position))
        }

        inner class ViewHolder(
            private val binding: ItemPlayerRecOverlayBinding
        ) : RecyclerView.ViewHolder(binding.root) {

            fun bind(item: SearchResponse) {
                binding.overlayRecTitle.text = item.name
                binding.overlayRecPluginName.text = item.apiName
                binding.overlayRecPluginLogo.loadPluginLogo(item.apiName)

                val qualityText = item.quality?.name?.replace("_", " ")
                binding.overlayRecQuality.isGone = qualityText.isNullOrBlank()
                binding.overlayRecQuality.text = qualityText

                val metaParts = buildList {
                    item.type?.name?.takeIf { it.isNotBlank() }?.let { add(it) }
                    item.score?.toStringNull(0.01, 10, decimals = 1)?.let { add("★ $it") }
                }
                val meta = metaParts.joinToString(" • ")
                binding.overlayRecMeta.isGone = meta.isBlank()
                binding.overlayRecMeta.text = meta

                binding.overlayRecThumb.loadImage(item.posterUrl, headers = item.posterHeaders) {
                    error {
                        getImageFromDrawable(binding.overlayRecThumb.context, R.drawable.default_cover)
                    }
                }

                binding.root.setOnClickListener { onClick(item) }
            }
        }

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<SearchResponse>() {
                override fun areItemsTheSame(oldItem: SearchResponse, newItem: SearchResponse) =
                    oldItem.apiName == newItem.apiName && oldItem.url == newItem.url

                override fun areContentsTheSame(oldItem: SearchResponse, newItem: SearchResponse) =
                    oldItem.name == newItem.name &&
                        oldItem.posterUrl == newItem.posterUrl &&
                        oldItem.quality == newItem.quality &&
                        oldItem.score == newItem.score
            }
        }
    }
}
