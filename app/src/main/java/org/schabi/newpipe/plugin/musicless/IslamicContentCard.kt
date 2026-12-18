package org.schabi.newpipe.plugin.musicless

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.xwray.groupie.GroupieViewHolder
import com.xwray.groupie.Item
import com.xwray.groupie.Section
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.schabi.newpipe.R
import org.schabi.newpipe.databinding.ItemIslamicContentBinding
import org.schabi.newpipe.util.NavigationHelper

internal class IslamicContentCard(private val fragment: Fragment) : Item<GroupieViewHolder>() {
    val section = Section()
    private val model by lazy { ViewModelProvider(fragment)[IslamicContentModel::class.java] }
    private val confirmedEmpty = MutableStateFlow(false)
    private val browsing = MutableStateFlow(true)

    fun attach() {
        confirmedEmpty.value = false
        section.update(emptyList())
        val owner = fragment.viewLifecycleOwner
        owner.lifecycleScope.launch {
            owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                combine(confirmedEmpty, browsing, model.state) { empty, isBrowsing, state ->
                    (empty && isBrowsing) to state
                }.collect { (empty, state) ->
                    val visible = model.shouldShow(empty)
                    if (visible && section.itemCount == 0) {
                        section.update(listOf(this@IslamicContentCard))
                        model.load()
                    } else if (!visible && section.itemCount != 0) {
                        section.update(emptyList())
                    } else if (visible) {
                        notifyChanged()
                    }
                    if (state.result != null && !fragment.childFragmentManager.isStateSaved) {
                        model.takeResult()?.let { result ->
                            IslamicContentResultDialog.create(result).showNow(fragment.childFragmentManager, "islamic_content_result")
                        }
                    }
                }
            }
        }
    }

    fun setEmpty(empty: Boolean) {
        confirmedEmpty.value = empty
    }

    fun setBrowsing(value: Boolean) {
        browsing.value = value
    }

    override fun getLayout(): Int = R.layout.item_islamic_content
    override fun getSpanSize(spanCount: Int, position: Int): Int = spanCount

    override fun bind(viewHolder: GroupieViewHolder, position: Int) {
        val binding = ItemIslamicContentBinding.bind(viewHolder.itemView)
        val context = binding.root.context
        val state = model.state.value
        val progress = state.progress
        ViewCompat.setAccessibilityHeading(binding.islamicContentTitle, true)
        binding.islamicContentStatus.text = when {
            progress != null -> context.getString(R.string.islamic_content_progress, progress.current, progress.total)
            state.loading -> context.getString(R.string.islamic_content_loading)
            state.options == null -> context.getString(R.string.islamic_content_load_failed)
            else -> ""
        }
        binding.islamicContentStatus.isVisible = binding.islamicContentStatus.text.isNotEmpty()
        binding.islamicContentRetry.isVisible = state.options == null && !state.loading
        binding.islamicContentRetry.setOnClickListener { model.load() }
        binding.islamicContentInstall.isVisible = state.options != null
        binding.islamicContentInstall.isEnabled = progress == null && model.hasSelection
        binding.islamicContentInstall.setOnClickListener { model.installSelected() }
        binding.islamicContentDismiss.isEnabled = progress == null
        binding.islamicContentDismiss.setOnClickListener { model.dismiss() }
        binding.islamicContentOptions.removeAllViews()
        for (choice in state.options.orEmpty()) {
            val id = choice.entry.pluginId
            binding.islamicContentOptions.addView(
                MaterialCheckBox(context).apply {
                    setText(choice.label)
                    minHeight = (48 * resources.displayMetrics.density).toInt()
                    isChecked = model.isSelected(id)
                    isEnabled = progress == null
                    setOnCheckedChangeListener { _, checked ->
                        model.select(id, checked)
                        binding.islamicContentInstall.isEnabled = model.hasSelection
                    }
                }
            )
        }
    }
}

class IslamicContentResultDialog : AppCompatDialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val installed = args.getInt("installed")
        val failed = args.getStringArrayList("failed").orEmpty()
        val message = buildList {
            if (installed > 0) add(resources.getQuantityString(R.plurals.islamic_content_installed, installed, installed))
            if (failed.isNotEmpty()) add(getString(R.string.islamic_content_failed, failed.joinToString("\n")))
            if (installed > 0) add(getString(R.string.plugin_restart_required))
        }.joinToString("\n\n")
        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.islamic_content_title)
            .setMessage(message)
            .apply {
                if (installed > 0) {
                    setNegativeButton(R.string.islamic_content_later, null)
                    setPositiveButton(R.string.plugin_restart) { _, _ -> NavigationHelper.restartApp(requireActivity()) }
                } else {
                    setPositiveButton(android.R.string.ok, null)
                }
            }
            .create()
    }

    internal companion object {
        fun create(result: IslamicContentModel.BatchResult) = IslamicContentResultDialog().apply {
            arguments = Bundle().apply {
                putInt("installed", result.installed)
                putStringArrayList("failed", ArrayList(result.failed))
            }
        }
    }
}
