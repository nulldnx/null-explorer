package com.nulldnx.explorer.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.nulldnx.explorer.R
import com.nulldnx.explorer.databinding.ItemAppListBinding
import com.nulldnx.explorer.model.AppItem

class AppListAdapter(
    private val onAppClick: (AppItem) -> Unit,
    private val onAppMoreClick: (AppItem) -> Unit
) : ListAdapter<AppItem, AppListAdapter.AppViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemAppListBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AppViewHolder(private val binding: ItemAppListBinding) :
        RecyclerView.ViewHolder(binding.root) {

        fun bind(item: AppItem) {
            binding.tvAppName.text = item.label
            binding.tvAppPackage.text = item.packageName
            binding.tvAppDetails.text = "v${item.versionName} • ${item.apkSizeFormatted}"

            if (item.isSystemApp) {
                binding.tvSystemBadge.visibility = View.VISIBLE
            } else {
                binding.tvSystemBadge.visibility = View.GONE
            }

            if (item.icon != null) {
                binding.ivAppIcon.setImageDrawable(item.icon)
            } else {
                binding.ivAppIcon.setImageResource(R.drawable.ic_apk)
            }

            binding.root.setOnClickListener {
                onAppClick(item)
            }

            binding.btnMore.setOnClickListener {
                onAppMoreClick(item)
            }
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<AppItem>() {
        override fun areItemsTheSame(oldItem: AppItem, newItem: AppItem): Boolean {
            return oldItem.packageName == newItem.packageName
        }

        override fun areContentsTheSame(oldItem: AppItem, newItem: AppItem): Boolean {
            return oldItem.versionCode == newItem.versionCode &&
                    oldItem.apkSize == newItem.apkSize &&
                    oldItem.label == newItem.label
        }
    }
}
