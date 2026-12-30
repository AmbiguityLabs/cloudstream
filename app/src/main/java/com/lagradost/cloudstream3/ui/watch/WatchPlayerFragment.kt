package com.lagradost.cloudstream3.ui.watch

import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.databinding.FragmentWatchPlayerBinding
import com.lagradost.cloudstream3.databinding.TrailerCustomLayoutBinding
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.mvvm.observe
import com.lagradost.cloudstream3.ui.BaseFragment
import com.lagradost.cloudstream3.ui.player.CS3IPlayer
import com.lagradost.cloudstream3.ui.player.CSPlayerEvent
import com.lagradost.cloudstream3.ui.player.CSPlayerLoading
import com.lagradost.cloudstream3.ui.player.IPlayer
import com.lagradost.cloudstream3.ui.player.PlayerView
import com.lagradost.cloudstream3.ui.result.ResultFragment
import com.lagradost.cloudstream3.ui.tags.TagActionDialog
import com.lagradost.cloudstream3.utils.AppContextUtils.openBrowser
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.attachBackPressedCallback
import com.lagradost.cloudstream3.utils.BackPressedCallbackHelper.detachBackPressedCallback
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ImageLoader.loadImage
import com.lagradost.cloudstream3.utils.PluginIconHelper.loadPluginLogo
import com.lagradost.cloudstream3.utils.SingleSelectionHelper.showBottomDialog
import com.lagradost.cloudstream3.utils.UIHelper.colorFromAttribute
import com.lagradost.cloudstream3.utils.UIHelper.fixSystemBarsPadding
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import com.lagradost.cloudstream3.utils.UIHelper.popCurrentPage
import com.lagradost.cloudstream3.utils.UIHelper.populateChips
import com.lagradost.cloudstream3.utils.getImageFromDrawable
import com.lagradost.cloudstream3.utils.setTextHtml
import com.lagradost.cloudstream3.utils.txt

/**
 * YouTube-style watch screen:
 * - Pinned non-fullscreen 16:9 inline video player at the top (toggleable to fullscreen)
 * - Metadata, plugin logo, actions, episodes, description, and clickable tags right below
 * - Vertical recommendation feed underneath that switches playback in-place on click
 */
class WatchPlayerFragment : BaseFragment<FragmentWatchPlayerBinding>(
    BindingCreator.Inflate(FragmentWatchPlayerBinding::inflate)
), PlayerView.Callbacks {

    private lateinit var viewModel: WatchPlayerViewModel
    private lateinit var recommendationAdapter: WatchRecommendationAdapter
    private lateinit var episodeAdapter: WatchEpisodeChipAdapter
    private var fullscreenRecOverlay: PlayerRecommendationsOverlay? = null

    private val player: IPlayer = CS3IPlayer()
    private var playerHostView: PlayerView? = null
    private var playerBinding: TrailerCustomLayoutBinding? = null

    private var isFullScreenPlayer = false
    private var isControlsShowing = false
    private var isDescriptionExpanded = false

    private var activeUrl: String = ""
    private var activeApiName: String = ""
    private var activeTitle: String = ""
    private var activePoster: String? = null
    private var lastLoadedLinkUrl: String? = null

    override fun fixLayout(view: View) {
        if (!isFullScreenPlayer) {
            fixSystemBarsPadding(view)
        }
    }

    override fun onBindingCreated(binding: FragmentWatchPlayerBinding) {
        viewModel = ViewModelProvider(this)[WatchPlayerViewModel::class.java]

        activeUrl = arguments?.getString(ARG_URL).orEmpty()
        activeApiName = arguments?.getString(ARG_API_NAME).orEmpty()
        activeTitle = arguments?.getString(ARG_NAME).orEmpty()
        activePoster = arguments?.getString(ARG_POSTER_URL)

        setupInlinePlayer(binding)
        setupLists(binding)
        setupHeaderAndActions(binding)
        observeViewModel(binding)

        binding.watchTitle.text = activeTitle
        binding.watchPluginName.text = activeApiName
        binding.watchPluginLogo.loadPluginLogo(activeApiName)
        loadPoster(binding, activePoster, null)

        viewModel.loadItem(
            url = activeUrl,
            apiName = activeApiName,
            fallbackTitle = activeTitle,
            fallbackPoster = activePoster
        )
    }

    private fun setupInlinePlayer(binding: FragmentWatchPlayerBinding) {
        val ctx = context ?: return
        playerHostView = PlayerView(ctx).apply {
            this.player = this@WatchPlayerFragment.player
            this.hasPipModeSupport = false
            this.isFullScreen = false
            this.callbacks = this@WatchPlayerFragment
            this.bindViews(binding.root)
            this.initialize()
        }

        playerBinding = binding.watchPlayerSurface.root
            .findViewById<View?>(R.id.player_holder)
            ?.let { TrailerCustomLayoutBinding.bind(it) }

        playerHostView?.videoOutline = playerBinding?.videoOutline
        playerHostView?.requestUpdateBrightnessOverlayOnNextLayout()

        playerBinding?.apply {
            playerIntroPlay.isGone = true
            playerGoBackHolder.isVisible = false
            playerMute.setOnClickListener {
                player.handleEvent(CSPlayerEvent.ToggleMute)
                playerHostView?.scheduleAutoHide()
            }
            playerFullscreen.setImageResource(R.drawable.baseline_fullscreen_24)
            playerFullscreen.setOnClickListener {
                updateFullscreen(!isFullScreenPlayer)
            }
        }
        updateMuteUI()

        binding.watchInlineBack.setOnClickListener {
            if (isFullScreenPlayer) {
                updateFullscreen(false)
            } else {
                activity?.popCurrentPage()
            }
        }

        binding.watchPlayerRetry.setOnClickListener {
            viewModel.retryCurrent()
        }

        binding.watchPlayerOpenDetailsFallback.setOnClickListener {
            openFullDetailsPage()
        }

        updateControlsVisibility()
    }

    private fun setupLists(binding: FragmentWatchPlayerBinding) {
        episodeAdapter = WatchEpisodeChipAdapter { index ->
            lastLoadedLinkUrl = null
            viewModel.selectEpisode(index)
        }
        binding.watchEpisodesList.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            adapter = episodeAdapter
            itemAnimator = null
        }

        recommendationAdapter = WatchRecommendationAdapter { clickedRec ->
            switchToRecommendation(binding, clickedRec)
        }
        binding.watchRecommendationsList.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.VERTICAL, false)
            adapter = recommendationAdapter
            isNestedScrollingEnabled = false
        }

        fullscreenRecOverlay = PlayerRecommendationsOverlay(
            binding = binding.watchFullscreenRecOverlay,
            onItemClick = { clickedRec ->
                switchToRecommendation(binding, clickedRec)
            },
            onRefreshClick = {
                viewModel.refreshRecommendations(preferRandomCategory = true)
            },
            onVisibilityChanged = { visible ->
                if (visible) {
                    isControlsShowing = false
                    updateControlsVisibility()
                }
            }
        )
        binding.watchFullscreenRecOverlay.root.isVisible = false

        binding.watchRecommendationsRefresh.setOnClickListener {
            viewModel.refreshRecommendations(preferRandomCategory = true)
        }
    }

    private fun setupHeaderAndActions(binding: FragmentWatchPlayerBinding) {
        binding.watchDescription.setOnClickListener {
            isDescriptionExpanded = !isDescriptionExpanded
            binding.watchDescription.maxLines = if (isDescriptionExpanded) Integer.MAX_VALUE else 3
        }

        binding.watchActionSources.setOnClickListener {
            showSourcesDialog()
        }

        binding.watchActionDetails.setOnClickListener {
            openFullDetailsPage()
        }

        binding.watchActionShare.setOnClickListener {
            shareCurrentMedia()
        }

        binding.watchActionBrowser.setOnClickListener {
            val url = viewModel.media.value?.url ?: activeUrl
            if (url.startsWith("http")) {
                context?.openBrowser(url)
            }
        }
    }

    private fun observeViewModel(binding: FragmentWatchPlayerBinding) {
        observe(viewModel.media) { response ->
            if (response != null) {
                bindMediaMetadata(binding, response)
            }
        }

        observe(viewModel.episodes) { episodes ->
            binding.watchEpisodesList.isVisible = episodes.size > 1
            episodeAdapter.submitList(episodes)
            updateEpisodeSubtitle(binding, episodes, viewModel.selectedEpisodeIndex.value ?: 0)
        }

        observe(viewModel.selectedEpisodeIndex) { index ->
            episodeAdapter.selectedIndex = index
            updateEpisodeSubtitle(binding, viewModel.episodes.value.orEmpty(), index)
        }

        observe(viewModel.recommendations) { recs ->
            recommendationAdapter.submitList(recs)
            binding.watchRecommendationsCount.text = recs.size.toString()
            binding.watchRecommendationsEmpty.isVisible = recs.isEmpty()
            binding.watchRecommendationsList.isGone = recs.isEmpty()
        }

        observe(viewModel.recommendationResult) { result ->
            if (result != null) {
                binding.watchRecommendationsSource.isVisible = result.sourceLabel.isNotBlank()
                binding.watchRecommendationsSource.text = when (result.sourceType) {
                    RecommendationSourceType.PLUGIN_DIRECT ->
                        getString(R.string.rec_source_plugin, result.sourceLabel)
                    RecommendationSourceType.TAG_MIX,
                    RecommendationSourceType.HOMEPAGE_CATEGORY -> result.sourceLabel
                }
                fullscreenRecOverlay?.submitResult(result)
            }
        }

        observe(viewModel.isLoadingRecommendations) { loading ->
            fullscreenRecOverlay?.setLoading(loading)
        }

        observe(viewModel.streamState) { state ->
            binding.watchPlayerLoading.isVisible = state.isLoading
            binding.watchPlayerError.isVisible = !state.isLoading && state.errorMessage != null
            state.errorMessage?.let {
                binding.watchPlayerErrorText.text = it
            }

            binding.watchActionSources.isEnabled = state.links.isNotEmpty()
            val selectedLink = state.links.getOrNull(state.selectedIndex)
            if (selectedLink != null) {
                binding.watchQualityBadge.isVisible = true
                binding.watchQualityBadge.text = formatLinkBadge(selectedLink)

                if (selectedLink.url != lastLoadedLinkUrl) {
                    lastLoadedLinkUrl = selectedLink.url
                    binding.watchPlayerPoster.isGone = true
                    startInlinePlayback(selectedLink, state.subtitles.toSet())
                }
            } else {
                binding.watchQualityBadge.isGone = true
            }
        }

        observe(viewModel.iconsReady) { ready ->
            if (ready) {
                binding.watchPluginLogo.loadPluginLogo(viewModel.media.value?.apiName ?: activeApiName)
                recommendationAdapter.notifyDataSetChanged()
                fullscreenRecOverlay?.notifyIconsUpdated()
            }
        }
    }

    private fun bindMediaMetadata(binding: FragmentWatchPlayerBinding, response: LoadResponse) {
        activeUrl = response.url
        activeApiName = response.apiName
        activeTitle = response.name
        activePoster = response.backgroundPosterUrl ?: response.posterUrl

        binding.watchTitle.text = response.name
        binding.watchPluginName.text = response.apiName
        binding.watchPluginLogo.loadPluginLogo(response.apiName)

        if (lastLoadedLinkUrl == null) {
            loadPoster(binding, activePoster, response.posterHeaders)
        }

        val metaParts = buildList {
            response.year?.let { add(it.toString()) }
            response.duration?.let { add("$it min") }
            response.score?.toStringNull(0.01, 10, decimals = 1)?.let { add("★ $it") }
            add(response.type.name)
        }
        binding.watchMeta.text = metaParts.joinToString(" • ")

        val plot = response.plot
        if (plot.isNullOrBlank()) {
            binding.watchDescription.isGone = true
        } else {
            binding.watchDescription.isVisible = true
            binding.watchDescription.setTextHtml(txt(plot))
        }

        val tags = response.tags.orEmpty().filter { it.isNotBlank() }
        binding.watchTags.isVisible = tags.isNotEmpty()
        if (tags.isNotEmpty()) {
            populateChips(
                view = binding.watchTags,
                tags = tags,
                onTagClick = { tag ->
                    TagActionDialog.show(
                        fragmentManager = parentFragmentManager,
                        tag = tag,
                        apiName = response.apiName
                    )
                }
            )
        }
    }

    private fun updateEpisodeSubtitle(
        binding: FragmentWatchPlayerBinding,
        episodes: List<WatchPlayableEpisode>,
        index: Int
    ) {
        val showEpLabel = episodes.size > 1
        binding.watchCurrentEpisodeLabel.isVisible = showEpLabel
        if (showEpLabel) {
            binding.watchCurrentEpisodeLabel.text = episodes.getOrNull(index)?.label.orEmpty()
        }
    }

    private fun switchToRecommendation(
        binding: FragmentWatchPlayerBinding,
        rec: SearchResponse
    ) {
        player.onPause()
        lastLoadedLinkUrl = null
        isDescriptionExpanded = false
        binding.watchDescription.maxLines = 3
        binding.watchPlayerPoster.isVisible = true
        binding.watchPlayerError.isGone = true
        binding.watchPlayerLoading.isVisible = true
        binding.watchQualityBadge.isGone = true

        activeUrl = rec.url
        activeApiName = rec.apiName
        activeTitle = rec.name
        activePoster = rec.posterUrl

        binding.watchTitle.text = rec.name
        binding.watchPluginName.text = rec.apiName
        binding.watchPluginLogo.loadPluginLogo(rec.apiName)
        loadPoster(binding, rec.posterUrl, rec.posterHeaders)

        binding.watchScroll.smoothScrollTo(0, 0)

        viewModel.loadItem(
            url = rec.url,
            apiName = rec.apiName,
            fallbackTitle = rec.name,
            fallbackPoster = rec.posterUrl,
            forceReload = true
        )
    }

    private fun startInlinePlayback(
        link: ExtractorLink,
        subtitles: Set<com.lagradost.cloudstream3.ui.player.SubtitleData>
    ) {
        val ctx = context ?: return
        player.onPause()
        player.loadPlayer(
            context = ctx,
            sameEpisode = false,
            link = link,
            data = null,
            startPosition = 0L,
            subtitles = subtitles,
            subtitle = null,
            autoPlay = true,
            preview = false
        )
        isControlsShowing = false
        updateControlsVisibility()
    }

    private fun showSourcesDialog() {
        val state = viewModel.streamState.value ?: return
        if (state.links.isEmpty()) return
        val labels = state.links.map { link ->
            val quality = if (link.quality > 0) "${link.quality}p" else link.type.name
            "${link.name} ($quality)"
        }
        activity?.showBottomDialog(
            labels,
            state.selectedIndex,
            getString(R.string.watch_action_sources),
            false,
            {}
        ) { chosenIndex ->
            viewModel.selectMirror(chosenIndex)
        }
    }

    private fun openFullDetailsPage() {
        val url = viewModel.media.value?.url ?: activeUrl
        val apiName = viewModel.media.value?.apiName ?: activeApiName
        val name = viewModel.media.value?.name ?: activeTitle
        if (url.isBlank() || apiName.isBlank()) return

        player.onPause()
        activity.navigate(
            R.id.global_to_navigation_results_phone,
            ResultFragment.newInstance(url = url, apiName = apiName, name = name)
        )
    }

    private fun shareCurrentMedia() {
        val url = viewModel.media.value?.url ?: activeUrl
        val title = viewModel.media.value?.name ?: activeTitle
        if (url.isBlank()) return
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, url)
            }
            startActivity(Intent.createChooser(intent, title))
        } catch (t: Throwable) {
            logError(t)
        }
    }

    private fun loadPoster(
        binding: FragmentWatchPlayerBinding,
        url: String?,
        headers: Map<String, String>?
    ) {
        binding.watchPlayerPoster.loadImage(url, headers = headers) {
            error {
                getImageFromDrawable(binding.watchPlayerPoster.context, R.drawable.default_cover)
            }
        }
    }

    private fun formatLinkBadge(link: ExtractorLink): String {
        return if (link.quality > 0) "${link.quality}p" else link.type.name
    }

    private fun updateFullscreen(fullscreen: Boolean) {
        val b = binding ?: return
        isFullScreenPlayer = fullscreen
        playerHostView?.isFullScreen = fullscreen

        playerBinding?.playerFullscreen?.setImageResource(
            if (fullscreen) R.drawable.baseline_fullscreen_exit_24
            else R.drawable.baseline_fullscreen_24
        )

        val surfaceView = b.watchPlayerSurface.playerBackground
        (surfaceView.parent as? ViewGroup)?.removeView(surfaceView)

        if (fullscreen) {
            playerHostView?.enterFullscreen()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ViewCompat.setOnApplyWindowInsetsListener(b.root, null)
                b.root.overlay.clear()
            }
            b.root.setPadding(0, 0, 0, 0)
            b.watchScroll.isVisible = false
            b.watchPlayerHolder.isVisible = false
            b.watchInlineBack.isVisible = false
            b.watchFullscreenHolder.isVisible = true
            b.watchFullscreenHolder.addView(
                surfaceView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            b.watchFullscreenRecOverlay.root.isVisible = true
            fullscreenRecOverlay?.setHandleVisible(true)
            activity?.attachBackPressedCallback(BACK_CALLBACK_KEY) {
                if (fullscreenRecOverlay?.isOpen == true) {
                    fullscreenRecOverlay?.hide()
                } else {
                    updateFullscreen(false)
                }
            }
        } else {
            fullscreenRecOverlay?.hide()
            b.watchFullscreenRecOverlay.root.isVisible = false
            b.watchFullscreenHolder.isVisible = false
            b.watchPlayerHolder.isVisible = true
            b.watchScroll.isVisible = true
            b.watchInlineBack.isVisible = true
            b.watchPlayerHolder.addView(
                surfaceView,
                0,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            playerHostView?.exitFullscreen()
            fixSystemBarsPadding(b.root)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                ViewCompat.requestApplyInsets(b.root)
            }
            activity?.detachBackPressedCallback(BACK_CALLBACK_KEY)
        }

        isControlsShowing = false
        updateControlsVisibility()
    }

    private fun updateControlsVisibility() {
        playerBinding?.apply {
            playerIntroPlay.isGone = true
            playerGoBackHolder.isVisible = false
            playerTopHolder.isVisible = isControlsShowing
            playerVideoHolder.isVisible = isControlsShowing
            shadowOverlay.isVisible = isControlsShowing
            playerPausePlayHolderHolder.isVisible =
                isControlsShowing && playerHostView?.currentPlayerStatus != CSPlayerLoading.IsBuffering
        }
        playerHostView?.gestureHelper?.animateCenterControls(if (isControlsShowing) 1f else 0f)
    }

    // ---- PlayerView.Callbacks ----

    override fun onSingleTap() {
        isControlsShowing = !isControlsShowing
        updateControlsVisibility()
        if (isControlsShowing) {
            playerHostView?.scheduleAutoHide()
        }
    }

    override fun isUIShowing(): Boolean = isControlsShowing

    override fun onAutoHideUI() {
        if (player.getIsPlaying()) {
            isControlsShowing = false
            updateControlsVisibility()
        }
    }

    override fun onHidePlayerUI() {
        isControlsShowing = false
        updateControlsVisibility()
    }

    override fun onHoldSpeedUp(show: Boolean) {
        if (show && isControlsShowing) {
            isControlsShowing = false
            updateControlsVisibility()
        }
    }

    override fun onGestureEnd(hadSwipe: Boolean, wasUiShowing: Boolean) {
        if (!player.getIsPlaying() && hadSwipe && wasUiShowing && !isControlsShowing) {
            isControlsShowing = true
            updateControlsVisibility()
            playerHostView?.scheduleAutoHide()
        } else {
            playerHostView?.scheduleAutoHide()
        }
    }

    override fun onSeekPreviewText(text: String?) {
        playerBinding?.playerTimeText?.apply {
            isVisible = text != null
            if (text != null) this.text = text
        }
    }

    override fun playerDimensionsLoaded(width: Int, height: Int) {
        if (isFullScreenPlayer) {
            activity?.requestedOrientation = playerHostView?.dynamicOrientation() ?: return
        }
    }

    override fun onSwipeOpenRecommendations(): Boolean {
        if (!isFullScreenPlayer) return false
        val overlay = fullscreenRecOverlay ?: return false
        if (overlay.isOpen) return false
        overlay.show()
        return true
    }

    override fun onMuteChanged(isMuted: Boolean) {
        updateMuteUI(isMuted)
    }

    private fun updateMuteUI(isMuted: Boolean = player.isMuted()) {
        playerBinding?.playerMute?.apply {
            setImageResource(
                if (isMuted) R.drawable.ic_baseline_volume_off_24
                else R.drawable.ic_baseline_volume_up_24
            )
            contentDescription = getString(
                if (isMuted) R.string.player_unmute else R.string.player_mute
            )
            val tintColor = if (isMuted) {
                context?.colorFromAttribute(R.attr.colorPrimary) ?: Color.WHITE
            } else {
                Color.WHITE
            }
            imageTintList = ColorStateList.valueOf(tintColor)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        isControlsShowing = false
        updateControlsVisibility()
    }

    override fun onResume() {
        super.onResume()
        context?.let { ctx ->
            playerHostView?.onResume(ctx)
            playerHostView?.setupKeyEventListener()
        }
    }

    override fun onPause() {
        playerHostView?.releaseKeyEventListener()
        player.onPause()
        super.onPause()
    }

    override fun onStop() {
        playerHostView?.onStop()
        super.onStop()
    }

    override fun onDestroyView() {
        if (isFullScreenPlayer) {
            playerHostView?.exitFullscreen()
        }
        activity?.detachBackPressedCallback(BACK_CALLBACK_KEY)
        fullscreenRecOverlay = null
        player.release()
        playerHostView = null
        playerBinding = null
        super.onDestroyView()
    }

    companion object {
        private const val BACK_CALLBACK_KEY = "WatchPlayerFragmentFullscreen"

        const val ARG_URL = "watch_url"
        const val ARG_API_NAME = "watch_api_name"
        const val ARG_NAME = "watch_name"
        const val ARG_POSTER_URL = "watch_poster_url"

        fun newArgs(card: SearchResponse): Bundle = newArgs(
            url = card.url,
            apiName = card.apiName,
            name = card.name,
            posterUrl = card.posterUrl
        )

        fun newArgs(
            url: String,
            apiName: String,
            name: String,
            posterUrl: String? = null
        ): Bundle = Bundle().apply {
            putString(ARG_URL, url)
            putString(ARG_API_NAME, apiName)
            putString(ARG_NAME, name)
            if (!posterUrl.isNullOrBlank()) {
                putString(ARG_POSTER_URL, posterUrl)
            }
        }
    }
}
