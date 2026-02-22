package com.vkpdeveloper.ftw.ui

import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.Task
import com.vkpdeveloper.ftw.databinding.FragmentTodayBinding
import com.vkpdeveloper.ftw.listener.OnSwipeTouchListener
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TodayFragment : Fragment() {

    private var _binding: FragmentTodayBinding? = null
    private val binding get() = _binding!!

    private lateinit var prefs: Prefs
    private lateinit var adapter: TodayAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentTodayBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        prefs = Prefs(requireContext())

        setupAlignment()
        setupRecyclerView()
        setupClickListeners()

        populateDate()
        loadTasks()
    }

    override fun onResume() {
        super.onResume()
        clearTasksIfNewDay()
    }

    private fun setupAlignment() {
        val alignment = when (prefs.homeAlignment) {
            Gravity.START -> Gravity.START
            Gravity.END -> Gravity.END
            else -> Gravity.END
        }
        binding.tvDate.gravity = alignment
    }

    private fun setupRecyclerView() {
        adapter = TodayAdapter(
            prefs = prefs,
            onTaskChecked = { task -> toggleTask(task) },
            onTaskLongClick = { task -> deleteTask(task) }
        )
        binding.rvTasks.layoutManager = LinearLayoutManager(requireContext())
        binding.rvTasks.adapter = adapter
    }

    private fun setupClickListeners() {
        binding.todayLayout.setOnTouchListener(object : OnSwipeTouchListener(requireContext()) {
            override fun onSwipeRight() {
                super.onSwipeRight()
                findNavController().popBackStack()
            }
        })
    }

    private fun populateDate() {
        val dateFormat = SimpleDateFormat("EEE, d MMM", Locale.getDefault())
        binding.tvDate.text = dateFormat.format(Date())
    }

    private fun loadTasks() {
        val tasks = parseTasksFromPrefs()
        adapter.submitList(tasks)
    }

    private fun parseTasksFromPrefs(): List<Task> {
        return try {
            val jsonArray = JSONArray(prefs.todayTasksJson)
            (0 until jsonArray.length()).map { i ->
                Task.fromJson(jsonArray.getJSONObject(i))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveTasksToPrefs(tasks: List<Task>) {
        val jsonArray = JSONArray()
        tasks.forEach { task ->
            jsonArray.put(task.toJson())
        }
        prefs.todayTasksJson = jsonArray.toString()
    }

    private fun clearTasksIfNewDay() {
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())
        if (prefs.todayTasksDate != today) {
            prefs.todayTasksJson = "[]"
            prefs.todayTasksDate = today
            loadTasks()
        }
    }

    private fun toggleTask(task: Task) {
        val tasks = parseTasksFromPrefs().toMutableList()
        val index = tasks.indexOfFirst { it.id == task.id }
        if (index != -1) {
            tasks[index] = task.copy(isCompleted = !task.isCompleted)
            saveTasksToPrefs(tasks)
            loadTasks()
        }
    }

    private fun deleteTask(task: Task) {
        val tasks = parseTasksFromPrefs().toMutableList()
        tasks.removeAll { it.id == task.id }
        saveTasksToPrefs(tasks)
        loadTasks()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
