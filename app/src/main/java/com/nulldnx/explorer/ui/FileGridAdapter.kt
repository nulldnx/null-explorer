package com.nulldnx.explorer.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.nulldnx.explorer.R
import com.nulldnx.explorer.cache.RemoteCacheManager
import com.nulldnx.explorer.databinding.ItemFileGridBinding
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import kotlinx.coroutines.Job

class FileGridAdapter(
    private val onItemClick: (StorageItem) -> Unit,
    private val onItemLongClick: (StorageItem) -> Unit,
    private val onSelectionChanged: (selectedCount: Int) -> Unit
) : ListAdapter<StorageItem, FileGridAdapter.FileViewHolder>(FileDiffCallback()) {

    val selectedItems = mutableSetOf<StorageItem>()
    var isSelectionMode: Boolean = false
        private set
    var currentBackend: com.nulldnx.explorer.backend.StorageBackend? = null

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

    override fun onViewRecycled(holder: FileViewHolder) {
        super.onViewRecycled(holder)
        holder.loadJob?.cancel()
        holder.loadJob = null
    }

    inner class FileViewHolder(private val binding: ItemFileGridBinding) :
        RecyclerView.ViewHolder(binding.root) {

        var loadJob: Job? = null

        fun bind(item: StorageItem) {
            loadJob?.cancel()
            loadJob = null

            binding.tvName.text = item.name

            val isSelected = selectedItems.contains(item)
            if (isSelected) {
                binding.cardLayout.setBackgroundResource(R.drawable.bg_grid_card_selected)
                binding.ivSelectedCheck.visibility = View.VISIBLE
            } else {
                binding.cardLayout.setBackgroundResource(R.drawable.bg_grid_card)
                binding.ivSelectedCheck.visibility = if (isSelectionMode) View.INVISIBLE else View.GONE
            }

            // Reset icon scale and video badge
            binding.ivVideoBadge.visibility = View.GONE
            binding.ivIcon.scaleType = ImageView.ScaleType.FIT_CENTER

            if (item.isDirectory) {
                binding.ivIcon.setImageResource(R.drawable.ic_folder)
                binding.tvDetails.text = item.formattedDate()
            } else {
                val defaultIcon = getFileIcon(item.extension)
                binding.ivIcon.setImageResource(defaultIcon)
                val size = item.formattedSize()
                val date = item.formattedDate()
                val isRemote = item.backendType != StorageBackendType.LOCAL
                val isCached = isRemote && RemoteCacheManager.isCached(binding.root.context, item)

                binding.tvDetails.text = when {
                    isCached && size.isNotEmpty() -> "$size • Cached"
                    isCached -> "Cached"
                    size.isNotEmpty() && date.isNotEmpty() -> "$size • $date"
                    else -> size
                }

                if (ThumbnailLoader.isThumbnailSupported(item)) {
                    val cached = ThumbnailLoader.getCachedThumbnail(item)
                    if (cached != null) {
                        applyThumbnail(cached, item)
                    } else {
                        val currentPath = item.path
                        loadJob = ThumbnailLoader.loadThumbnailAsync(binding.root.context, item, currentBackend) { bitmap ->
                            if (item.path == currentPath && bitmap != null) {
                                applyThumbnail(bitmap, item)
                            }
                        }
                    }
                }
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

        private fun applyThumbnail(bitmap: Bitmap, item: StorageItem) {
            val rounded = RoundedBitmapDrawableFactory.create(binding.root.resources, bitmap).apply {
                cornerRadius = 14f
            }
            binding.ivIcon.scaleType = ImageView.ScaleType.CENTER_CROP
            binding.ivIcon.setImageDrawable(rounded)
            if (ThumbnailLoader.isVideo(item.extension.lowercase())) {
                binding.ivVideoBadge.visibility = View.VISIBLE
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
