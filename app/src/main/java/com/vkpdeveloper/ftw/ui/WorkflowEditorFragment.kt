package com.vkpdeveloper.ftw.ui

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.agentic.Workflow
import com.vkpdeveloper.ftw.agentic.WorkflowAction
import com.vkpdeveloper.ftw.agentic.WorkflowRegistry
import com.vkpdeveloper.ftw.agentic.WorkflowTrigger
import com.vkpdeveloper.ftw.databinding.FragmentWorkflowEditorBinding
import com.vkpdeveloper.ftw.databinding.ItemWorkflowActionBinding
import com.vkpdeveloper.ftw.helper.showToast
import com.vkpdeveloper.ftw.ui.compose.screens.WorkflowEditorScreen
import com.vkpdeveloper.ftw.ui.compose.theme.FtwTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Edit a single workflow. The form's value is reconstructed from the views
 * on every Save (rather than wiring change listeners) — simpler and matches
 * the form's lifetime, which is one screen.
 *
 * Hosted in a ComposeView; the form itself uses the legacy XML inflated
 * inside an AndroidView (dynamic spinners + conditional sub-forms make
 * a full Compose rewrite a separate, larger task).
 */
class WorkflowEditorFragment : Fragment() {

    private var _binding: FragmentWorkflowEditorBinding? = null
    private val binding get() = _binding!!

    private var workflowId: String? = null
    private val actionRows = mutableListOf<ActionRow>()
    private var triggerType: String = "manual"
    private var triggerExtras: TriggerExtras? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(requireContext()).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        setContent {
            FtwTheme {
                WorkflowEditorScreen(
                    onBindView = { b ->
                        if (_binding == null) {
                            _binding = b
                            initView()
                        }
                    },
                )
            }
        }
    }

    private fun initView() {
        workflowId = arguments?.getString("workflowId")
        val existing = workflowId?.let { id -> WorkflowRegistry.snapshot().firstOrNull { it.id == id } }

        binding.wfNameField.setText(existing?.name.orEmpty())
        binding.wfEnabledSwitch.isChecked = existing?.enabled ?: true

        setupTriggerSpinner(existing?.trigger)
        setupActions(existing?.actions ?: listOf(WorkflowAction.Toast("hello")))

        binding.addAction.setOnClickListener { addActionRow(WorkflowAction.Toast("")) }
        binding.saveWorkflow.setOnClickListener { save() }
        binding.deleteWorkflow.visibility = if (existing != null) View.VISIBLE else View.GONE
        binding.deleteWorkflow.setOnClickListener { delete() }
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun setupTriggerSpinner(initial: WorkflowTrigger?) {
        val types = WorkflowTrigger.ALL_TYPES
        val labels = types.map { WorkflowEditorViews.triggerLabelForType(it) }
        binding.triggerType.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, labels
        )
        val initialType = initial?.let { typeKey(it) } ?: "manual"
        triggerType = initialType
        binding.triggerType.setSelection(types.indexOf(initialType).coerceAtLeast(0))
        renderTriggerExtras(initial)
        binding.triggerType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                triggerType = types[pos]
                renderTriggerExtras(null)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun renderTriggerExtras(initial: WorkflowTrigger?) {
        binding.triggerExtras.removeAllViews()
        triggerExtras = when (triggerType) {
            "time" -> {
                val tod = initial as? WorkflowTrigger.TimeOfDay
                val timeField = makeEditText("HH:MM (24h, e.g. 08:30)").also {
                    it.setText(tod?.let { t -> "%02d:%02d".format(t.minuteOfDay / 60, t.minuteOfDay % 60) } ?: "")
                }
                val daysField = makeEditText("Days mask (0=daily, Mon=1+Tue=2+…, Sun=64)").also {
                    it.setText((tod?.daysMask ?: 0).toString())
                    it.inputType = InputType.TYPE_CLASS_NUMBER
                }
                binding.triggerExtras.addView(timeField)
                binding.triggerExtras.addView(daysField)
                TriggerExtras.Time(timeField, daysField)
            }
            "bluetoothConnected", "bluetoothDisconnected" -> {
                val addr = (initial as? WorkflowTrigger.BluetoothConnected)?.deviceAddress
                    ?: (initial as? WorkflowTrigger.BluetoothDisconnected)?.deviceAddress.orEmpty()
                val field = makeEditText("Device MAC (blank = any)").also { it.setText(addr) }
                binding.triggerExtras.addView(field)
                TriggerExtras.Address(field)
            }
            "appLaunched", "appClosed" -> {
                val pkg = (initial as? WorkflowTrigger.AppLaunched)?.packageName
                    ?: (initial as? WorkflowTrigger.AppClosed)?.packageName.orEmpty()
                val field = makeEditText("App package (e.g. com.spotify.music)").also { it.setText(pkg) }
                binding.triggerExtras.addView(field)
                TriggerExtras.PackageName(field)
            }
            else -> null
        }
    }

    private fun setupActions(initial: List<WorkflowAction>) {
        binding.actionList.removeAllViews()
        actionRows.clear()
        initial.forEach { addActionRow(it) }
    }

    private fun addActionRow(action: WorkflowAction) {
        val row = ItemWorkflowActionBinding.inflate(layoutInflater, binding.actionList, false)
        val types = WorkflowAction.ALL_TYPES
        val labels = types.map { WorkflowEditorViews.actionLabelForType(it) }
        row.actionType.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, labels
        )
        val initialType = typeKey(action)
        row.actionType.setSelection(types.indexOf(initialType).coerceAtLeast(0))
        row.actionParam.hint = WorkflowEditorViews.actionParamHint(initialType)
        row.actionParam.setText(WorkflowEditorViews.actionParamValue(action))

        row.actionType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, pos: Int, id: Long) {
                row.actionParam.hint = WorkflowEditorViews.actionParamHint(types[pos])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        row.actionRemove.setOnClickListener {
            binding.actionList.removeView(row.root)
            actionRows.removeAll { it.spinner === row.actionType }
        }
        binding.actionList.addView(row.root)
        actionRows.add(ActionRow(row.actionType, row.actionParam))
    }

    private fun save() {
        val name = binding.wfNameField.text.toString().trim()
        if (name.isBlank()) {
            requireContext().showToast("Name required")
            return
        }
        val trigger = buildTrigger() ?: run {
            requireContext().showToast("Trigger params invalid")
            return
        }
        val actions = actionRows.mapNotNull { buildAction(it) }
        if (actions.isEmpty()) {
            requireContext().showToast("Add at least one action")
            return
        }
        val id = workflowId ?: UUID.randomUUID().toString()
        val wf = Workflow(
            id = id,
            name = name,
            enabled = binding.wfEnabledSwitch.isChecked,
            trigger = trigger,
            actions = actions,
        )
        val current = WorkflowRegistry.snapshot()
        val next = if (current.any { it.id == id }) {
            current.map { if (it.id == id) wf else it }
        } else {
            current + wf
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                WorkflowRegistry.replaceAll(requireContext(), next)
            }
            if (ok) {
                findNavController().popBackStack()
            } else {
                requireContext().showToast("Save failed — set FTW Root in Settings first")
            }
        }
    }

    private fun delete() {
        val id = workflowId ?: return
        val next = WorkflowRegistry.snapshot().filterNot { it.id == id }
        viewLifecycleOwner.lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                WorkflowRegistry.replaceAll(requireContext(), next)
            }
            findNavController().popBackStack()
        }
    }

    private fun buildTrigger(): WorkflowTrigger? {
        return when (triggerType) {
            "manual" -> WorkflowTrigger.Manual
            "time" -> buildTimeTrigger()
            else -> buildSimpleTrigger()
        }
    }

    private fun buildTimeTrigger(): WorkflowTrigger? {
        val ex = triggerExtras as? TriggerExtras.Time ?: return null
        val parts = ex.time.text.toString().trim().split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        val mask = ex.days.text.toString().trim().toIntOrNull() ?: 0
        return WorkflowTrigger.TimeOfDay(h * 60 + m, mask)
    }

    private fun buildSimpleTrigger(): WorkflowTrigger? = when (triggerType) {
        "chargerConnected" -> WorkflowTrigger.ChargerConnected
        "chargerDisconnected" -> WorkflowTrigger.ChargerDisconnected
        "headsetPluggedIn" -> WorkflowTrigger.HeadsetPluggedIn
        "headsetUnplugged" -> WorkflowTrigger.HeadsetUnplugged
        "bluetoothConnected" -> WorkflowTrigger.BluetoothConnected(
            (triggerExtras as? TriggerExtras.Address)?.address?.text?.toString().orEmpty()
        )
        "bluetoothDisconnected" -> WorkflowTrigger.BluetoothDisconnected(
            (triggerExtras as? TriggerExtras.Address)?.address?.text?.toString().orEmpty()
        )
        "screenOn" -> WorkflowTrigger.ScreenOn
        "screenOff" -> WorkflowTrigger.ScreenOff
        "deviceUnlocked" -> WorkflowTrigger.DeviceUnlocked
        "bootCompleted" -> WorkflowTrigger.BootCompleted
        "appLaunched" -> (triggerExtras as? TriggerExtras.PackageName)?.pkg?.text?.toString()
            ?.takeIf { it.isNotBlank() }?.let { WorkflowTrigger.AppLaunched(it) }
        "appClosed" -> (triggerExtras as? TriggerExtras.PackageName)?.pkg?.text?.toString()
            ?.takeIf { it.isNotBlank() }?.let { WorkflowTrigger.AppClosed(it) }
        else -> null
    }

    private fun buildAction(row: ActionRow): WorkflowAction? {
        val type = WorkflowAction.ALL_TYPES[row.spinner.selectedItemPosition]
        val param = row.param.text.toString()
        return when (type) {
            "launchApp" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.LaunchApp(it) }
            "openUrl" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.OpenUrl(it) }
            "systemCommand" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.SystemCommand(it) }
            "delay" -> WorkflowAction.Delay(param.toLongOrNull()?.coerceAtLeast(0L) ?: 0L)
            "runWorkflow" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.RunWorkflow(it) }
            "dial" -> param.takeIf { it.isNotBlank() }?.let { WorkflowAction.Dial(it) }
            "sms" -> {
                // param: "phone|body"
                val pipe = param.indexOf('|')
                val phone = if (pipe >= 0) param.substring(0, pipe) else param
                val body = if (pipe >= 0) param.substring(pipe + 1) else ""
                phone.takeIf { it.isNotBlank() }?.let { WorkflowAction.Sms(it, body) }
            }
            "toast" -> WorkflowAction.Toast(param)
            else -> null
        }
    }

    private fun typeKey(trigger: WorkflowTrigger): String = when (trigger) {
        WorkflowTrigger.Manual -> "manual"
        is WorkflowTrigger.TimeOfDay -> "time"
        WorkflowTrigger.ChargerConnected -> "chargerConnected"
        WorkflowTrigger.ChargerDisconnected -> "chargerDisconnected"
        WorkflowTrigger.HeadsetPluggedIn -> "headsetPluggedIn"
        WorkflowTrigger.HeadsetUnplugged -> "headsetUnplugged"
        is WorkflowTrigger.BluetoothConnected -> "bluetoothConnected"
        is WorkflowTrigger.BluetoothDisconnected -> "bluetoothDisconnected"
        WorkflowTrigger.ScreenOn -> "screenOn"
        WorkflowTrigger.ScreenOff -> "screenOff"
        WorkflowTrigger.DeviceUnlocked -> "deviceUnlocked"
        WorkflowTrigger.BootCompleted -> "bootCompleted"
        is WorkflowTrigger.AppLaunched -> "appLaunched"
        is WorkflowTrigger.AppClosed -> "appClosed"
    }

    private fun typeKey(action: WorkflowAction): String = when (action) {
        is WorkflowAction.LaunchApp -> "launchApp"
        is WorkflowAction.OpenUrl -> "openUrl"
        is WorkflowAction.SystemCommand -> "systemCommand"
        is WorkflowAction.Delay -> "delay"
        is WorkflowAction.RunWorkflow -> "runWorkflow"
        is WorkflowAction.Dial -> "dial"
        is WorkflowAction.Sms -> "sms"
        is WorkflowAction.Toast -> "toast"
    }

    private fun makeEditText(hint: String): EditText {
        return EditText(requireContext()).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_TEXT
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.bottomMargin = 8 }
        }
    }

    private data class ActionRow(val spinner: Spinner, val param: EditText)

    private sealed class TriggerExtras {
        data class Time(val time: EditText, val days: EditText) : TriggerExtras()
        data class Address(val address: EditText) : TriggerExtras()
        data class PackageName(val pkg: EditText) : TriggerExtras()
    }
}
