package com.lagradost.cloudstream3.ui.tags

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.core.view.isGone
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.lifecycleScope
import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.databinding.DialogTagActionBinding
import com.lagradost.cloudstream3.utils.PluginIconHelper
import com.lagradost.cloudstream3.utils.PluginIconHelper.loadPluginLogo
import com.lagradost.cloudstream3.utils.UIHelper.navigate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Material 3 modal dialog shown when tapping a tag chip on a result/watch screen.
 * Navigates directly to [TagResultsFragment] — never opens the Search tab or search bar.
 */
class TagActionDialog : DialogFragment() {

    private var _binding: DialogTagActionBinding? = null
    private val binding get() = _binding

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        dialog?.window?.apply {
            requestFeature(Window.FEATURE_NO_TITLE)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        val b = DialogTagActionBinding.inflate(inflater, container, false)
        _binding = b
        return b.root
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val b = binding ?: return

        val tag = arguments?.getString(ARG_TAG).orEmpty().trim()
        val apiName = arguments?.getString(ARG_API_NAME).orEmpty().trim()

        if (tag.isBlank()) {
            dismissAllowingStateLoss()
            return
        }

        b.tagDialogTitle.text = tag
        b.tagDialogClose.setOnClickListener { dismissAllowingStateLoss() }

        val hasPlugin = apiName.isNotBlank()
        b.tagDialogBtnCurrentPlugin.isGone = !hasPlugin
        if (hasPlugin) {
            b.tagDialogCurrentPluginText.text = getString(R.string.tag_browse_on_plugin, apiName)
            b.tagDialogCurrentPluginLogo.loadPluginLogo(apiName)
            lifecycleScope.launch {
                withContext(Dispatchers.IO) { PluginIconHelper.warmCache() }
                binding?.tagDialogCurrentPluginLogo?.loadPluginLogo(apiName)
            }
            b.tagDialogBtnCurrentPlugin.setOnClickListener {
                val act = activity
                dismissAllowingStateLoss()
                act.navigate(
                    R.id.global_to_navigation_tag_results,
                    TagResultsFragment.newArgs(tag = tag, providerName = apiName)
                )
            }
        }

        b.tagDialogBtnEverywhere.setOnClickListener {
            val act = activity
            dismissAllowingStateLoss()
            act.navigate(
                R.id.global_to_navigation_tag_results,
                TagResultsFragment.newArgs(tag = tag, providerName = null)
            )
        }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    companion object {
        private const val DIALOG_TAG = "TagActionDialog"
        private const val ARG_TAG = "arg_tag"
        private const val ARG_API_NAME = "arg_api_name"

        fun show(
            fragmentManager: FragmentManager,
            tag: String,
            apiName: String?
        ) {
            if (tag.isBlank()) return
            // Prevent duplicate dialogs on rapid taps
            if (fragmentManager.findFragmentByTag(DIALOG_TAG) != null) return
            TagActionDialog().apply {
                arguments = Bundle().apply {
                    putString(ARG_TAG, tag.trim())
                    if (!apiName.isNullOrBlank()) {
                        putString(ARG_API_NAME, apiName.trim())
                    }
                }
            }.show(fragmentManager, DIALOG_TAG)
        }
    }
}
