package com.vkpdeveloper.ftw.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.agentic.Workflow
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.databinding.FragmentWorkflowListBinding
import com.vkpdeveloper.ftw.databinding.ItemWorkflowBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * List of all configured workflows. Tap a row to edit, toggle the switch
 * to enable/disable, or hit "+ New" to open the editor with a blank
 * workflow. Saves round-trip through [WorkflowRegistry] which persists
 * to `config.json` — JSON edits and UI edits stay in sync.
 */
class WorkflowListFragment : Fragment() {

    private var _binding: FragmentWorkflowListBinding? = null
    private val binding get() = _binding!!

    private val adapter = WorkflowAdapter(
        onClick = { wf -> openEditor(wf.id) },
        onToggle = { wf, enabled -> toggleEnabled(wf, enabled) },
    )

    private val registryListener: () -> Unit = { refreshList() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentWorkflowListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.workflowList.layoutManager = LinearLayoutManager(requireContext())
        binding.workflowList.adapter = adapter
        binding.addWorkflow.setOnClickListener { openEditor(null) }
        WorkflowRegistry.listeners.add(registryListener)
        viewLifecycleOwner.lifecycleScope.launch {
            WorkflowRegistry.reload(requireContext())
            refreshList()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    override fun onDestroyView() {
        WorkflowRegistry.listeners.remove(registryListener)
        _binding = null
        super.onDestroyView()
    }

    private fun refreshList() {
        val items = WorkflowRegistry.snapshot()
        adapter.submit(items)
        if (_binding != null) {
            binding.emptyState.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun openEditor(workflowId: String?) {
        val args = Bundle().apply { workflowId?.let { putString("workflowId", it) } }
        findNavController().navigate(R.id.action_workflowListFragment_to_workflowEditorFragment, args)
    }

    private fun toggleEnabled(wf: Workflow, enabled: Boolean) {
        if (wf.enabled == enabled) return
        val updated = WorkflowRegistry.snapshot().map {
            if (it.id == wf.id) it.copy(enabled = enabled) else it
        }
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                WorkflowRegistry.replaceAll(requireContext(), updated)
            }
        }
    }
}

private class WorkflowAdapter(
    private val onClick: (Workflow) -> Unit,
    private val onToggle: (Workflow, Boolean) -> Unit,
) : RecyclerView.Adapter<WorkflowAdapter.VH>() {

    private var items: List<Workflow> = emptyList()

    fun submit(list: List<Workflow>) {
        items = list
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemWorkflowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    inner class VH(private val binding: ItemWorkflowBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(wf: Workflow) = with(binding) {
            wfName.text = wf.name
            wfTrigger.text = describe(wf)
            wfEnabled.setOnCheckedChangeListener(null)
            wfEnabled.isChecked = wf.enabled
            wfEnabled.setOnCheckedChangeListener { _, checked -> onToggle(wf, checked) }
            root.setOnClickListener { onClick(wf) }
        }

        private fun describe(wf: Workflow): String {
            val triggerLabel = WorkflowEditorViews.triggerLabel(wf.trigger)
            val actionCount = wf.actions.size
            return "$triggerLabel · $actionCount step${if (actionCount == 1) "" else "s"}"
        }
    }
}
