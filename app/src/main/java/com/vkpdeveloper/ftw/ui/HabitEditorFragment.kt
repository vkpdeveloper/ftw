package com.vkpdeveloper.ftw.ui

import android.app.DatePickerDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.databinding.FragmentHabitEditorBinding
import com.vkpdeveloper.ftw.habits.HabitDay
import com.vkpdeveloper.ftw.habits.HabitDefinition
import com.vkpdeveloper.ftw.habits.HabitsRegistry
import com.vkpdeveloper.ftw.helper.showToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Edit a single habit. Validates:
 *  - name: lowercase, single word, ≤24 chars
 *  - startDate: today or later (4 AM rollover boundary)
 *  - enabled toggle: blocked if it would push us past 5 active habits
 *
 * Save round-trips through [HabitsRegistry.replaceAll] which writes
 * `config.json`.
 */
class HabitEditorFragment : Fragment() {

    private var _binding: FragmentHabitEditorBinding? = null
    private val binding get() = _binding!!

    private var habitId: String? = null
    private var startDate: String = HabitDay.today()

    private val isoFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getDefault()
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentHabitEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        habitId = arguments?.getString("habitId")
        val existing = habitId?.let { id -> HabitsRegistry.snapshot().firstOrNull { it.id == id } }

        binding.habitNameField.setText(existing?.name.orEmpty())
        binding.habitEnabledSwitch.isChecked = existing?.enabled ?: true
        startDate = existing?.startDate?.takeIf { it.isNotBlank() } ?: HabitDay.today()
        // For an existing habit whose start date already passed, lock the
        // displayed value at whatever was set (we never edit history).
        binding.habitStartDate.text = startDate
        binding.habitStartDate.setOnClickListener { showDatePicker(existing != null) }
        binding.saveHabit.setOnClickListener { save() }

        binding.deleteHabit.visibility = if (existing != null) View.VISIBLE else View.GONE
        binding.deleteHabit.setOnClickListener { delete() }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun showDatePicker(isExisting: Boolean) {
        // Existing habits whose start date is in the past should be left alone
        // (history is sacred). Only allow editing if the start date is still
        // in the future.
        val today = HabitDay.today()
        val canEdit = !isExisting || startDate >= today
        if (!canEdit) {
            requireContext().showToast("Start date can't be changed once it has passed")
            return
        }

        val cal = Calendar.getInstance().apply {
            time = isoFmt.parse(startDate) ?: time
        }
        val dlg = DatePickerDialog(
            requireContext(),
            { _, year, month, day ->
                cal.set(Calendar.YEAR, year)
                cal.set(Calendar.MONTH, month)
                cal.set(Calendar.DAY_OF_MONTH, day)
                val picked = isoFmt.format(cal.time)
                if (picked < today) {
                    requireContext().showToast("Start date must be today or later")
                    return@DatePickerDialog
                }
                startDate = picked
                binding.habitStartDate.text = picked
            },
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH),
            cal.get(Calendar.DAY_OF_MONTH),
        )
        // Floor at today. Picker can't go earlier.
        val todayCal = Calendar.getInstance().apply {
            time = isoFmt.parse(today) ?: time
        }
        dlg.datePicker.minDate = todayCal.timeInMillis
        dlg.show()
    }

    private fun save() {
        val raw = binding.habitNameField.text?.toString().orEmpty().trim()
        val name = raw.lowercase(Locale.US)
        if (!HabitDefinition.isValidName(name)) {
            showMessage("name must be a single lowercase word")
            return
        }
        if (!HabitDefinition.isValidDate(startDate)) {
            showMessage("pick a start date")
            return
        }
        val current = HabitsRegistry.snapshot()
        val existing = habitId?.let { id -> current.firstOrNull { it.id == id } }
        // Reject duplicate names (case-insensitive) for distinct habits.
        if (current.any { it.id != existing?.id && it.name.equals(name, ignoreCase = true) }) {
            showMessage("a habit named \"$name\" already exists")
            return
        }
        val wantEnabled = binding.habitEnabledSwitch.isChecked
        if (wantEnabled) {
            val others = current.count { it.id != existing?.id && it.enabled }
            if (others >= HabitDefinition.MAX_ENABLED) {
                showMessage("max ${HabitDefinition.MAX_ENABLED} active. disable one first.")
                binding.habitEnabledSwitch.isChecked = existing?.enabled ?: false
                return
            }
        }

        val id = existing?.id ?: UUID.randomUUID().toString()
        val order = existing?.order ?: current.size
        val next = HabitDefinition(
            id = id,
            name = name,
            startDate = startDate,
            enabled = wantEnabled,
            order = order,
        )
        val nextList = if (existing != null) {
            current.map { if (it.id == id) next else it }
        } else {
            current + next
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                HabitsRegistry.replaceAll(requireContext(), nextList)
            }
            if (ok) {
                findNavController().popBackStack()
            } else {
                showMessage("save failed — set FTW Root in Settings first")
            }
        }
    }

    private fun delete() {
        val id = habitId ?: return
        val next = HabitsRegistry.snapshot().filterNot { it.id == id }
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                HabitsRegistry.replaceAll(requireContext(), next)
            }
            findNavController().popBackStack()
        }
    }

    private fun showMessage(msg: String) {
        binding.habitEditorMessage.text = msg
        binding.habitEditorMessage.visibility = View.VISIBLE
    }
}
