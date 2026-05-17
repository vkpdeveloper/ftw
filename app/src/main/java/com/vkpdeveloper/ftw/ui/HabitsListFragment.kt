package com.vkpdeveloper.ftw.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.databinding.FragmentHabitsListBinding
import com.vkpdeveloper.ftw.databinding.ItemHabitBinding
import com.vkpdeveloper.ftw.habits.HabitDefinition
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings page for managing the user's habits — modeled on
 * [WorkflowListFragment]. Tap a row to edit, toggle the switch to
 * enable/disable, drag the handle to reorder. The order persisted via
 * [HabitsRegistry.replaceAll] is the order shown in the home day-sentence.
 */
class HabitsListFragment : Fragment() {

    private var _binding: FragmentHabitsListBinding? = null
    private val binding get() = _binding!!

    private val adapter = HabitsAdapter(
        onClick = { h -> openEditor(h.id) },
        onToggle = { h, enabled -> toggleEnabled(h, enabled) },
        onDragStart = { vh -> dragHelper?.startDrag(vh) },
    )

    private var dragHelper: ItemTouchHelper? = null

    private val registryListener: () -> Unit = { refreshList() }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentHabitsListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.habitsList.layoutManager = LinearLayoutManager(requireContext())
        binding.habitsList.adapter = adapter
        binding.addHabit.setOnClickListener { openEditor(null) }

        dragHelper = ItemTouchHelper(DragCallback(adapter, ::commitOrder)).also {
            it.attachToRecyclerView(binding.habitsList)
        }

        HabitsRegistry.listeners.add(registryListener)
        viewLifecycleOwner.lifecycleScope.launch {
            HabitsRegistry.reload(requireContext())
            refreshList()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshList()
    }

    override fun onDestroyView() {
        HabitsRegistry.listeners.remove(registryListener)
        _binding = null
        super.onDestroyView()
    }

    private fun refreshList() {
        val items = HabitsRegistry.snapshot()
        adapter.submit(items)
        if (_binding != null) {
            binding.habitsEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            updateInlineNote(items)
        }
    }

    private fun updateInlineNote(items: List<HabitDefinition>) {
        val enabled = items.count { it.enabled }
        binding.habitsInlineNote.visibility =
            if (enabled >= HabitDefinition.MAX_ENABLED) View.VISIBLE else View.GONE
    }

    private fun openEditor(habitId: String?) {
        val args = Bundle().apply { habitId?.let { putString("habitId", it) } }
        findNavController().navigate(R.id.action_habitsListFragment_to_habitEditorFragment, args)
    }

    private fun toggleEnabled(habit: HabitDefinition, enabled: Boolean) {
        if (habit.enabled == enabled) return
        val current = HabitsRegistry.snapshot()
        if (enabled) {
            val activeCount = current.count { it.id != habit.id && it.enabled }
            if (activeCount >= HabitDefinition.MAX_ENABLED) {
                // Surface the inline note and revert the switch.
                binding.habitsInlineNote.visibility = View.VISIBLE
                refreshList()
                return
            }
        }
        val next = current.map {
            if (it.id == habit.id) it.copy(enabled = enabled) else it
        }
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                HabitsRegistry.replaceAll(requireContext(), next)
            }
        }
    }

    private fun commitOrder(reordered: List<HabitDefinition>) {
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                HabitsRegistry.replaceAll(requireContext(), reordered)
            }
        }
    }
}

private class HabitsAdapter(
    private val onClick: (HabitDefinition) -> Unit,
    private val onToggle: (HabitDefinition, Boolean) -> Unit,
    private val onDragStart: (RecyclerView.ViewHolder) -> Unit,
) : RecyclerView.Adapter<HabitsAdapter.VH>() {

    private val items = mutableListOf<HabitDefinition>()

    fun submit(list: List<HabitDefinition>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun current(): List<HabitDefinition> = items.toList()

    fun move(from: Int, to: Int) {
        if (from == to) return
        val moved = items.removeAt(from)
        items.add(to, moved)
        notifyItemMoved(from, to)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemHabitBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(items[position])

    override fun getItemCount(): Int = items.size

    inner class VH(private val binding: ItemHabitBinding) : RecyclerView.ViewHolder(binding.root) {
        fun bind(habit: HabitDefinition) = with(binding) {
            habitName.text = habit.name
            habitMeta.text = describe(habit)
            habitEnabled.setOnCheckedChangeListener(null)
            habitEnabled.isChecked = habit.enabled
            habitEnabled.setOnCheckedChangeListener { _, checked -> onToggle(habit, checked) }
            root.setOnClickListener { onClick(habit) }
            habitDragHandle.setOnLongClickListener {
                onDragStart(this@VH)
                true
            }
        }

        private fun describe(habit: HabitDefinition): String {
            val enabledLabel = if (habit.enabled) "active" else "off"
            return "$enabledLabel · starts ${habit.startDate}"
        }
    }
}

/**
 * Drag-to-reorder. Commits the new order to the registry on drop, never on
 * every move (avoids a write storm during the drag).
 */
private class DragCallback(
    private val adapter: HabitsAdapter,
    private val onDrop: (List<HabitDefinition>) -> Unit,
) : ItemTouchHelper.Callback() {

    override fun isLongPressDragEnabled(): Boolean = false

    override fun isItemViewSwipeEnabled(): Boolean = false

    override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
        makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0)

    override fun onMove(
        rv: RecyclerView,
        from: RecyclerView.ViewHolder,
        to: RecyclerView.ViewHolder,
    ): Boolean {
        adapter.move(from.bindingAdapterPosition, to.bindingAdapterPosition)
        return true
    }

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

    override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
        super.clearView(rv, vh)
        onDrop(adapter.current())
    }
}
