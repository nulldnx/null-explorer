package com.nulldnx.explorer.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.nulldnx.explorer.R
import com.nulldnx.explorer.databinding.ItemFileGridBinding
import com.nulldnx.explorer.model.StorageItem

class FileGridAdapter(
    private val onItemClick: (StorageItem) -> Unit,
    private val onItemLongClick: (StorageItem) -> Unit,
    private val onSelectionChanged: (selectedCount: Int) -> Unit
) : ListAdapter<StorageItem, FileGridAdapter.FileViewHolder>(FileDiffCallback()) {

    val selectedItems = mutableSetOf<StorageItem>()
    var isSelectionMode: Boolean = false
        private set

    fun setSelectionMode(enabled: Boolean) {
        if (isSelectionMode != enabled) {
            isSelectionMode = enabled
            if (!enabled) {
                selectedItems.clear()
            }
            notifyDataSetChanged()
            onSelectionChanged(selectedItems.size)
        }
    }

    fun selectAll() {
        if (!isSelectionMode) {
            isSelectionMode = true
        }
        selectedItems.clear()
        selectedItems.addAll(currentList)
        notifyDataSetChanged()
        onSelectionChanged(selectedItems.size)
    }

    fun clearSelection() {
        selectedItems.clear()
        isSelectionMode = false
        notifyDataSetChanged()
        onSelectionChanged(0)
    }

    fun toggleSelection(item: StorageItem) {
        if (selectedItems.contains(item)) {
            selectedItems.remove(item)
            if (selectedItems.isEmpty()) {
                isSelectionMode = false
            }
        } else {
            selectedItems.add(item)
        }
        notifyDataSetChanged()
        onSelectionChanged(selectedItems.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FileViewHolder {
        val binding = ItemFileGridBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return FileViewHolder(binding)
    }

    override fun onBindViewHolder(holder: FileViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class FileViewHolder(private val binding: ItemFileGridBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: StorageItem) {
            binding.tvName.text = item.name

            val isSelected = selectedItems.contains(item)
            if (isSelected) {
                binding.cardLayout.setBackgroundResource(R.drawable.bg_grid_card_selected)
                binding.ivSelectedCheck.visibility = View.VISIBLE
            } else {
                binding.cardLayout.setBackgroundResource(R.drawable.bg_grid_card)
                binding.ivSelectedCheck.visibility = if (isSelectionMode) View.INVISIBLE else View.GONE
            }

            if (item.isDirectory) {
                binding.ivIcon.setImageResource(R.drawable.ic_folder)
                binding.tvDetails.text = item.formattedDate()
            } else {
                binding.ivIcon.setImageResource(getFileIcon(item.extension))
                val size = item.formattedSize()
                val date = item.formattedDate()
                binding.tvDetails.text = if (size.isNotEmpty() && date.isNotEmpty()) "$size • $date" else size
            }

            binding.root.setOnClickListener {
                if (isSelectionMode) {
                    toggleSelection(item)
                } else {
                    onItemClick(item)
                }
            }

            binding.root.setOnLongClickListener {
                if (!isSelectionMode) {
                    isSelectionMode = true
                    selectedItems.add(item)
                    notifyDataSetChanged()
                    onSelectionChanged(selectedItems.size)
                } else {
                    toggleSelection(item)
                }
                true
            }
        }

        private fun getFileIcon(extension: String): Int {
            return when (extension) {
                "jpg", "jpeg", "png", "webp", "gif", "bmp", "svg" -> R.drawable.ic_image
                "mp4", "mkv", "avi", "mov", "webm", "flv", "3gp" -> R.drawable.ic_video
                "mp3", "flac", "wav", "ogg", "m4a", "aac", "opus" -> R.drawable.ic_audio
                "pdf", "doc", "docx", "txt", "md", "rtf", "odt", "xls", "xlsx", "ppt", "pptx" -> R.drawable.ic_document
                "zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar" -> R.drawable.ic_archive
                "apk" -> R.drawable.ic_apk
                else -> R.drawable.ic_file
            }
        }
    }

    private class FileDiffCallback : DiffUtil.ItemCallback<StorageItem>() {
        override fun areItemsTheSame(oldItem: StorageItem, newItem: StorageItem): Boolean {
            return oldItem.path == newItem.path && oldItem.backendType == newItem.backendType
        }

        override fun areContentsTheSame(oldItem: StorageItem, newItem: StorageItem): Boolean {
            return oldItem == newItem
        }
    }
}
