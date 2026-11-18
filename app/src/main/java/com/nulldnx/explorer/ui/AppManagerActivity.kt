package com.nulldnx.explorer.ui

import android.app.Dialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.nulldnx.explorer.R
import com.nulldnx.explorer.data.AppManager
import com.nulldnx.explorer.databinding.ActivityAppManagerBinding
import com.nulldnx.explorer.databinding.DialogAppActionsBinding
import com.nulldnx.explorer.model.AppItem
import kotlinx.coroutines.launch

class AppManagerActivity : AppCompatActivity() {

    private enum class AppFilter {
        USER, SYSTEM, ALL
    }

    private lateinit var binding: ActivityAppManagerBinding
    private lateinit var adapter: AppListAdapter

    private var allApps: List<AppItem> = emptyList()
    private var currentFilter: AppFilter = AppFilter.USER
    private var searchQuery: String = ""
    private var sortByDescendingSize: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAppManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupRecyclerView()
        setupListeners()
        loadApps(isInitial = true)
    }

    override fun onResume() {
        super.onResume()
        // Refresh silently when returning from uninstaller / settings
        if (allApps.isNotEmpty()) {
            loadApps(isInitial = false)
        }
    }

    private fun setupRecyclerView() {
        adapter = AppListAdapter(
            onAppClick = { app -> showAppActionsDialog(app) },
            onAppMoreClick = { app -> showAppActionsDialog(app) }
        )
        binding.rvApps.layoutManager = LinearLayoutManager(this)
        binding.rvApps.adapter = adapter
        binding.rvApps.setHasFixedSize(true)
    }

    private fun setupListeners() {
        binding.btnBack.setOnClickListener {
            finish()
        }

        binding.btnSearch.setOnClickListener {
            toggleSearchBox()
        }

        binding.btnClearSearch.setOnClickListener {
            binding.etSearchApp.setText("")
        }

        binding.etSearchApp.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                searchQuery = s?.toString()?.trim() ?: ""
                applyFilterAndSearch()
            }
        })

        binding.btnSort.setOnClickListener { view ->
            showSortMenu(view)
        }

        binding.chipGroupFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when {
                checkedIds.contains(R.id.chipUser) -> AppFilter.USER
                checkedIds.contains(R.id.chipSystem) -> AppFilter.SYSTEM
                checkedIds.contains(R.id.chipAll) -> AppFilter.ALL
                else -> AppFilter.USER
            }
            applyFilterAndSearch()
        }

        binding.swipeRefresh.setOnRefreshListener {
            loadApps(isInitial = false)
        }
    }

    private fun toggleSearchBox() {
        if (binding.layoutSearchBox.visibility == View.VISIBLE) {
            binding.layoutSearchBox.visibility = View.GONE
            binding.etSearchApp.setText("")
            hideKeyboard()
        } else {
            binding.layoutSearchBox.visibility = View.VISIBLE
            binding.etSearchApp.requestFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.etSearchApp, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etSearchApp.windowToken, 0)
    }

    private fun showSortMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.sort_by_name)
        popup.menu.add(0, 2, 1, R.string.sort_by_size)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    sortByDescendingSize = false
                    applyFilterAndSearch()
                    true
                }
                2 -> {
                    sortByDescendingSize = true
                    applyFilterAndSearch()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun loadApps(isInitial: Boolean) {
        if (isInitial) {
            binding.progressBar.visibility = View.VISIBLE
        }

        lifecycleScope.launch {
            val apps = AppManager.getInstalledApps(this@AppManagerActivity)
            allApps = apps

            val userCount = apps.count { !it.isSystemApp }
            val systemCount = apps.count { it.isSystemApp }
            val allCount = apps.size

            binding.chipUser.text = getString(R.string.tab_user_apps, userCount)
            binding.chipSystem.text = getString(R.string.tab_system_apps, systemCount)
            binding.chipAll.text = getString(R.string.tab_all_apps, allCount)

            binding.progressBar.visibility = View.GONE
            binding.swipeRefresh.isRefreshing = false

            applyFilterAndSearch()
        }
    }

    private fun applyFilterAndSearch() {
        var filtered = when (currentFilter) {
            AppFilter.USER -> allApps.filter { !it.isSystemApp }
            AppFilter.SYSTEM -> allApps.filter { it.isSystemApp }
            AppFilter.ALL -> allApps
        }

        if (searchQuery.isNotEmpty()) {
            filtered = filtered.filter {
                it.label.contains(searchQuery, ignoreCase = true) ||
                        it.packageName.contains(searchQuery, ignoreCase = true)
            }
        }

        filtered = if (sortByDescendingSize) {
            filtered.sortedByDescending { it.apkSize }
        } else {
            filtered.sortedBy { it.label.lowercase() }
        }

        adapter.submitList(filtered)
        binding.layoutEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showAppActionsDialog(app: AppItem) {
        val dialog = Dialog(this)
        val dialogBinding = DialogAppActionsBinding.inflate(layoutInflater)
        dialog.setContentView(dialogBinding.root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialogBinding.tvDialogAppName.text = app.label
        dialogBinding.tvDialogAppPackage.text = app.packageName
        dialogBinding.tvDialogAppDetails.text = "v${app.versionName} • ${app.apkSizeFormatted}"

        if (app.icon != null) {
            dialogBinding.ivDialogAppIcon.setImageDrawable(app.icon)
        } else {
            dialogBinding.ivDialogAppIcon.setImageResource(R.drawable.ic_apk)
        }

        if (app.isLaunchable) {
            dialogBinding.btnActionOpen.visibility = View.VISIBLE
            dialogBinding.btnActionOpen.setOnClickListener {
                dialog.dismiss()
                AppManager.openApp(this, app.packageName)
            }
        } else {
            dialogBinding.btnActionOpen.visibility = View.GONE
        }

        dialogBinding.btnActionInfo.setOnClickListener {
            dialog.dismiss()
            AppManager.openAppDetails(this, app.packageName)
        }

        dialogBinding.btnActionExtract.setOnClickListener {
            dialog.dismiss()
            lifecycleScope.launch {
                Toast.makeText(this@AppManagerActivity, "Extracting ${app.label}...", Toast.LENGTH_SHORT).show()
                val target = AppManager.extractApk(app)
                if (target != null) {
                    Toast.makeText(
                        this@AppManagerActivity,
                        getString(R.string.apk_extracted_success, target.name),
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(
                        this@AppManagerActivity,
                        R.string.apk_extract_failed,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        dialogBinding.btnActionShare.setOnClickListener {
            dialog.dismiss()
            AppManager.shareApk(this, app)
        }

        if (!app.isSystemApp) {
            dialogBinding.btnActionUninstall.visibility = View.VISIBLE
            dialogBinding.btnActionUninstall.setOnClickListener {
                dialog.dismiss()
                AppManager.uninstallApp(this, app.packageName)
            }
        } else {
            dialogBinding.btnActionUninstall.visibility = View.GONE
        }

        dialog.show()
    }
}
