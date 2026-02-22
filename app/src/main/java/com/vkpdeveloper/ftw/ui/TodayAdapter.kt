package com.vkpdeveloper.ftw.ui

import android.graphics.Paint
import android.view.Gravity
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.vkpdeveloper.ftw.R
import com.vkpdeveloper.ftw.data.Prefs
import com.vkpdeveloper.ftw.data.Task
import com.vkpdeveloper.ftw.databinding.ItemTaskBinding

class TodayAdapter(
    private val prefs: Prefs,
    private val onTaskChecked: (Task) -> Unit,
    private val onTaskLongClick: (Task) -> Unit
) : ListAdapter<Task, TodayAdapter.TaskViewHolder>(TaskDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TaskViewHolder {
        val binding = ItemTaskBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return TaskViewHolder(binding)
    }

    override fun onBindViewHolder(holder: TaskViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class TaskViewHolder(
        private val binding: ItemTaskBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(task: Task) {
            binding.tvTask.text = task.text
            binding.cbTask.isChecked = task.isCompleted

            if (task.isCompleted) {
                binding.tvTask.paintFlags = binding.tvTask.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG
                binding.tvTask.alpha = 0.5f
            } else {
                binding.tvTask.paintFlags = binding.tvTask.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                binding.tvTask.alpha = 1.0f
            }

            val alignment = when (prefs.appLabelAlignment) {
                android.view.Gravity.START -> android.view.Gravity.START
                android.view.Gravity.END -> android.view.Gravity.END
                else -> android.view.Gravity.END
            }
            binding.root.gravity = alignment or android.view.Gravity.CENTER_VERTICAL

            binding.cbTask.setOnClickListener {
                onTaskChecked(task)
            }

            binding.root.setOnLongClickListener {
                onTaskLongClick(task)
                true
            }
        }
    }

    private class TaskDiffCallback : DiffUtil.ItemCallback<Task>() {
        override fun areItemsTheSame(oldItem: Task, newItem: Task): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: Task, newItem: Task): Boolean {
            return oldItem == newItem
        }
    }
}
