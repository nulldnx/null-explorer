package com.nulldnx.explorer.ui

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.MimeTypeMap
import com.nulldnx.explorer.util.NetworkHelper
import com.nulldnx.explorer.util.IncomingShareHelper
import com.nulldnx.explorer.util.IncomingSharedItem
import com.nulldnx.explorer.cache.RemoteCacheManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.UserRecoverableAuthException
import com.nulldnx.explorer.R
import com.nulldnx.explorer.archive.ArchiveManager
import com.nulldnx.explorer.backend.DriveStorageBackend
import com.nulldnx.explorer.backend.FtpStorageBackend
import com.nulldnx.explorer.backend.LocalStorageBackend
import com.nulldnx.explorer.backend.SmbStorageBackend
import com.nulldnx.explorer.backend.StorageBackend
import com.nulldnx.explorer.backend.smb.SmbScanner
import com.nulldnx.explorer.data.ConnectionRepository
import com.nulldnx.explorer.databinding.ActivityMainBinding
import com.nulldnx.explorer.databinding.ItemDrawerConnectionBinding
import com.nulldnx.explorer.model.DriveConnectionConfig
import com.nulldnx.explorer.model.FtpConnectionConfig
import com.nulldnx.explorer.model.SmbConnectionConfig
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
import com.nulldnx.explorer.server.FtpServer
import com.nulldnx.explorer.server.FtpServerService
import com.nulldnx.explorer.transfer.ClipboardState
import com.nulldnx.explorer.transfer.TransferManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var connectionRepo: ConnectionRepository
    private lateinit var adapter: FileGridAdapter

    private lateinit var currentBackend: StorageBackend
    private var currentPath: String = ""
    private var currentFiles: List<StorageItem> = emptyList()

    private var showHiddenFiles: Boolean = false

    private val prefs by lazy { getSharedPreferences("explorer_prefs", Context.MODE_PRIVATE) }

    private var pendingDriveAccount: String? = null
    private var incomingSharedItems: List<IncomingSharedItem> = emptyList()
    private var isPickerMode: Boolean = false
    private var pickerAllowMultiple: Boolean = false

    private val driveAccountPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val accountName = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
            if (!accountName.isNullOrBlank()) {
                requestDriveToken(accountName)
            }
        }
    }

    private val driveConsentLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val accountName = pendingDriveAccount
            if (!accountName.isNullOrBlank()) {
                requestDriveToken(accountName)
            }
        } else {
            Toast.makeText(this, "Google Drive authorization cancelled", Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val PREF_SHOW_HIDDEN = "pref_show_hidden"
        private const val PERMISSION_REQUEST_CODE = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        connectionRepo = ConnectionRepository(this)
        currentBackend = LocalStorageBackend(this)
        currentPath = currentBackend.rootPath

        showHiddenFiles = prefs.getBoolean(PREF_SHOW_HIDDEN, false)

        setupViews()
        setupDrawer()
        setupBackHandler()

        checkAndRequestStoragePermissions()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun setupViews() {
        adapter = FileGridAdapter(
            onItemClick = { item -> handleItemClick(item) },
            onItemLongClick = { /* Handled in adapter */ },
            onSelectionChanged = { count -> updateActionMode(count) }
        )

        binding.rvFiles.layoutManager = GridLayoutManager(this, 2)
        binding.rvFiles.adapter = adapter
        adapter.currentBackend = currentBackend

        // Drawer Button
        binding.btnDrawer.setOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }

        // Drawer Header Double-Tap to Toggle Dark/Light Mode
        var lastHeaderClickTime = 0L
        binding.layoutDrawerHeader.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - lastHeaderClickTime < 350) {
                lastHeaderClickTime = 0L
                toggleDarkMode()
            } else {
                lastHeaderClickTime = now
            }
        }

        // Header Click (Navigate up) and Long Click (Toggle Hidden Files)
        binding.layoutHeader.setOnClickListener {
            navigateUp()
        }
        binding.layoutHeader.setOnLongClickListener {
            toggleHiddenFiles()
            true
        }

        // Long click on empty grid area to toggle hidden files
        binding.rvFiles.setOnLongClickListener {
            toggleHiddenFiles()
            true
        }

        // Search Button
        binding.btnSearch.setOnClickListener {
            setSearchVisible(binding.searchBar.visibility != View.VISIBLE)
        }

        binding.btnCloseSearch.setOnClickListener {
            setSearchVisible(false)
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim() ?: ""
                filterFiles(query)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        // Swipe to Refresh gesture
        binding.swipeRefreshLayout.setColorSchemeColors(
            ContextCompat.getColor(this, R.color.black)
        )
        binding.swipeRefreshLayout.setOnRefreshListener {
            loadDirectory(currentPath, isPullToRefresh = true)
        }

        // Top Bar Action Buttons
        binding.btnNewFolder.setOnClickListener {
            showNewFolderDialog()
        }

        val toggleSelectAll = {
            if (adapter.currentList.isNotEmpty()) {
                if (adapter.selectedItems.size == adapter.currentList.size) {
                    adapter.clearSelection()
                } else {
                    adapter.selectAll()
                }
            }
        }

        binding.btnSelectAll.setOnClickListener { toggleSelectAll() }
        binding.btnActionSelectAll.setOnClickListener { toggleSelectAll() }

        // Multi-select Action Mode
        binding.btnCancelSelection.setOnClickListener {
            adapter.clearSelection()
        }

        binding.btnActionCopy.setOnClickListener {
            val selected = adapter.selectedItems.toList()
            TransferManager.clipboard = ClipboardState(selected, currentBackend, isCut = false)
            adapter.clearSelection()
            updatePasteBar()
            Toast.makeText(this, "${selected.size} copied", Toast.LENGTH_SHORT).show()
        }

        binding.btnActionDelete.setOnClickListener {
            confirmDeleteSelected()
        }

        binding.btnActionMore.setOnClickListener { v ->
            showSelectionMoreMenu(v)
        }

        // Paste Bar
        binding.btnPaste.setOnClickListener {
            executePaste()
        }

        binding.btnCancelPaste.setOnClickListener {
            TransferManager.clipboard = null
            updatePasteBar()
        }

        // Save Incoming Share / Picker Confirm Bar
        binding.btnSaveIncoming.setOnClickListener {
            if (isPickerMode && adapter.selectedItems.isNotEmpty()) {
                val selectedFiles = adapter.selectedItems.filter { !it.isDirectory }
                if (selectedFiles.isNotEmpty()) {
                    pickStorageItems(selectedFiles)
                } else {
                    Toast.makeText(this, "Select at least one file", Toast.LENGTH_SHORT).show()
                }
            } else {
                executeSaveIncoming()
            }
        }

        binding.btnCancelSaveIncoming.setOnClickListener {
            if (isPickerMode && adapter.isSelectionMode) {
                adapter.clearSelection()
            } else {
                incomingSharedItems = emptyList()
                updateSaveIncomingBar()
            }
        }
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.drawerLayout.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayout.closeDrawer(GravityCompat.START)
                    return
                }
                if (adapter.isSelectionMode) {
                    adapter.clearSelection()
                    return
                }
                if (binding.searchBar.visibility == View.VISIBLE) {
                    setSearchVisible(false)
                    return
                }
                if (incomingSharedItems.isNotEmpty()) {
                    incomingSharedItems = emptyList()
                    updateSaveIncomingBar()
                    return
                }
                if (canNavigateUp()) {
                    navigateUp()
                    return
                }
                finish()
            }
        })
    }

    private fun setSearchVisible(visible: Boolean) {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (visible) {
            binding.searchBar.visibility = View.VISIBLE
            binding.etSearch.post {
                binding.etSearch.requestFocus()
                imm.showSoftInput(binding.etSearch, InputMethodManager.SHOW_IMPLICIT)
            }
        } else {
            imm.hideSoftInputFromWindow(binding.etSearch.windowToken, 0)
            binding.etSearch.clearFocus()
            binding.searchBar.visibility = View.GONE
            binding.etSearch.setText("")
            renderFiles(currentFiles)
        }
    }

    private fun checkAndRequestStoragePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                try {
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } catch (e: Exception) {
                    val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    startActivity(intent)
                }
            } else {
                loadDirectory(currentPath)
            }
        } else {
            val permissions = arrayOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            )
            val needed = permissions.filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
            if (needed.isNotEmpty()) {
                ActivityCompat.requestPermissions(this, needed.toTypedArray(), PERMISSION_REQUEST_CODE)
            } else {
                loadDirectory(currentPath)
            }
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }) {
                loadDirectory(currentPath)
            } else {
                Toast.makeText(this, R.string.permission_required, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            if (currentFiles.isEmpty()) {
                loadDirectory(currentPath)
            }
        }
        updatePasteBar()
        updateSaveIncomingBar()
    }

    private fun toggleHiddenFiles() {
        showHiddenFiles = !showHiddenFiles
        prefs.edit().putBoolean(PREF_SHOW_HIDDEN, showHiddenFiles).apply()

        // Haptic feedback
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(45)
            }
        } catch (e: Exception) {
            // Ignore
        }

        val msg = if (showHiddenFiles) getString(R.string.hidden_files_shown) else getString(R.string.hidden_files_hidden)
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        loadDirectory(currentPath)
    }

    private fun canNavigateUp(): Boolean {
        return currentBackend.getParentPath(currentPath) != null
    }

    private fun navigateUp() {
        val parent = currentBackend.getParentPath(currentPath)
        if (parent == null) {
            binding.drawerLayout.openDrawer(GravityCompat.START)
            return
        }
        loadDirectory(parent)
    }

    private fun loadDirectory(path: String, isPullToRefresh: Boolean = false) {
        currentPath = path
        updateHeaderTitles()

        if (!isPullToRefresh) {
            binding.progressBar.visibility = View.VISIBLE
        }
        binding.tvEmpty.visibility = View.GONE

        lifecycleScope.launch {
            // Instant network pre-check for remote backends
            when (currentBackend.type) {
                StorageBackendType.LOCAL -> { /* Local storage needs no network */ }
                StorageBackendType.DRIVE -> {
                    if (!NetworkHelper.isNetworkAvailable(this@MainActivity)) {
                        val errorMsg = "No internet connection. Please check your network to access Google Drive."
                        binding.progressBar.visibility = View.GONE
                        binding.swipeRefreshLayout.isRefreshing = false
                        currentFiles = emptyList()
                        adapter.submitList(emptyList())
                        binding.tvEmpty.text = errorMsg
                        binding.tvEmpty.visibility = View.VISIBLE
                        Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                }
                StorageBackendType.SMB -> {
                    if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this@MainActivity)) {
                        val errorMsg = "Wi-Fi is turned off. Please connect to Wi-Fi to access Samba."
                        binding.progressBar.visibility = View.GONE
                        binding.swipeRefreshLayout.isRefreshing = false
                        currentFiles = emptyList()
                        adapter.submitList(emptyList())
                        binding.tvEmpty.text = errorMsg
                        binding.tvEmpty.visibility = View.VISIBLE
                        Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                }
                StorageBackendType.FTP -> {
                    if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this@MainActivity)) {
                        val errorMsg = "Wi-Fi is turned off. Please connect to Wi-Fi to access FTP."
                        binding.progressBar.visibility = View.GONE
                        binding.swipeRefreshLayout.isRefreshing = false
                        currentFiles = emptyList()
                        adapter.submitList(emptyList())
                        binding.tvEmpty.text = errorMsg
                        binding.tvEmpty.visibility = View.VISIBLE
                        Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                        return@launch
                    }
                }
            }

            try {
                val items = currentBackend.listFiles(path, showHiddenFiles)
                currentFiles = items
                binding.progressBar.visibility = View.GONE
                binding.swipeRefreshLayout.isRefreshing = false
                binding.tvEmpty.setText(R.string.empty_folder)
                renderFiles(items)
            } catch (e: Exception) {
                binding.progressBar.visibility = View.GONE
                binding.swipeRefreshLayout.isRefreshing = false
                currentFiles = emptyList()
                adapter.submitList(emptyList())
                val errorMsg = resolveHumanReadableError(e, currentBackend)
                Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                binding.tvEmpty.text = errorMsg
                binding.tvEmpty.visibility = View.VISIBLE
            }
        }
    }

    private fun resolveHumanReadableError(e: Throwable, backend: StorageBackend): String {
        var curr: Throwable? = e
        var root: Throwable = e
        val allMessages = StringBuilder()
        while (curr != null) {
            root = curr
            val msg = curr.message
            if (!msg.isNullOrBlank()) {
                allMessages.append(msg).append(" ")
            }
            curr = curr.cause
        }
        val combined = allMessages.toString()

        if (root is java.net.UnknownHostException || combined.contains("UnknownHostException", ignoreCase = true)) {
            return when (backend.type) {
                StorageBackendType.DRIVE -> "Could not reach Google Drive. Check your internet connection."
                StorageBackendType.SMB -> "Samba server not found. Check server address or Wi-Fi connection."
                StorageBackendType.FTP -> "FTP server not found. Check server address or Wi-Fi connection."
                else -> "Server not found. Check your network connection."
            }
        }

        if (root is java.net.SocketTimeoutException || combined.contains("SocketTimeoutException", ignoreCase = true) || combined.contains("timed out", ignoreCase = true)) {
            return "Connection timed out. Check if server is reachable on your Wi-Fi network."
        }

        if (root is java.net.ConnectException || combined.contains("ConnectException", ignoreCase = true)) {
            if (combined.contains("refused", ignoreCase = true)) {
                return "Connection refused. Please ensure the server is active on the target device."
            }
            if (combined.contains("unreachable", ignoreCase = true)) {
                return "Network is unreachable. Please check your Wi-Fi connection."
            }
            return "Could not connect to server. Check IP address and port."
        }

        if (root is java.net.SocketException || combined.contains("SocketException", ignoreCase = true)) {
            if (combined.contains("Connection reset", ignoreCase = true) || combined.contains("Broken pipe", ignoreCase = true)) {
                return "Connection was reset by server. Please try again."
            }
            if (combined.contains("Network is unreachable", ignoreCase = true)) {
                return "Wi-Fi is not connected or network is unreachable."
            }
            return "Network connection dropped. Please try again."
        }

        if (combined.contains("STATUS_BAD_NETWORK_NAME", ignoreCase = true)) {
            return "The shared folder does not exist on the Samba server."
        }
        if (combined.contains("STATUS_LOGON_FAILURE", ignoreCase = true)) {
            return "Invalid username or password on Samba."
        }
        if (combined.contains("STATUS_ACCESS_DENIED", ignoreCase = true)) {
            return "Access denied to Samba resource."
        }

        if (backend.type == StorageBackendType.FTP && (combined.contains("530", ignoreCase = true) || combined.contains("login incorrect", ignoreCase = true))) {
            return "Invalid FTP username or password."
        }

        if (backend.type == StorageBackendType.DRIVE) {
            if (combined.contains("401", ignoreCase = true) || combined.contains("403", ignoreCase = true)) {
                return "Google Drive session expired or access denied."
            }
        }

        val cleanMsg = root.localizedMessage ?: root.message ?: e.localizedMessage ?: e.message ?: "Unknown error"
        val displayMsg = cleanMsg.replace(Regex("^[a-zA-Z0-9_.]+(\\.[a-zA-Z0-9_]+Exception|Error):\\s*"), "").trim()
        return if (displayMsg.isNotBlank()) "Error: $displayMsg" else "An unexpected connection error occurred."
    }

    private fun sortItems(items: List<StorageItem>): List<StorageItem> {
        val folders = items.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        val files = items.filter { !it.isDirectory }.sortedBy { it.name.lowercase() }
        return folders + files
    }

    private fun renderFiles(items: List<StorageItem>) {
        val sorted = sortItems(items)
        adapter.submitList(sorted) {
            binding.tvEmpty.visibility = if (sorted.isEmpty()) View.VISIBLE else View.GONE
        }
    }

    private fun filterFiles(query: String) {
        if (query.isEmpty()) {
            renderFiles(currentFiles)
        } else {
            val filtered = currentFiles.filter { it.name.contains(query, ignoreCase = true) }
            renderFiles(filtered)
        }
    }

    private fun updateHeaderTitles() {
        binding.tvCurrentLocation.text = currentBackend.getDisplayName(currentPath)
        binding.tvPathBreadcrumb.text = currentBackend.getBreadcrumb(currentPath)
    }

    private fun handleItemClick(item: StorageItem) {
        if (item.isDirectory) {
            loadDirectory(item.path)
        } else if (isPickerMode) {
            pickStorageItems(listOf(item))
        } else {
            val ext = item.extension
            if (ext == "zip" || ext == "tar" || ext == "gz" || ext == "tgz") {
                showArchiveDialog(item)
            } else {
                openFile(item)
            }
        }
    }

    private fun openFile(item: StorageItem) {
        if (item.backendType == StorageBackendType.LOCAL) {
            val file = File(item.path)
            if (!file.exists()) return
            launchFileIntent(file)
        } else {
            val cached = RemoteCacheManager.getCachedFile(this, item)
            if (cached != null) {
                launchFileIntent(cached)
            } else {
                downloadAndOpenFile(item)
            }
        }
    }

    private fun launchFileIntent(file: File) {
        if (file.extension.equals("apk", ignoreCase = true)) {
            installApk(file)
            return
        }

        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val mime = getMimeType(file.extension)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }

            // Prefer null-music for audio files if installed
            val audioExts = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")
            if (file.extension.lowercase() in audioExts) {
                try {
                    val musicIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        component = ComponentName("com.nulldnx.music", "com.nulldnx.music.ui.ExternalPlayerActivity")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(musicIntent)
                    return
                } catch (_: Exception) {
                    // Fall back to chooser if null-music is not installed
                }
            }

            startActivity(Intent.createChooser(intent, "Open with"))
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot open file: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun installApk(file: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (!packageManager.canRequestPackageInstalls()) {
                Toast.makeText(this, getString(R.string.install_apk_permission_prompt), Toast.LENGTH_LONG).show()
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
                return
            }
        }

        try {
            val apkUri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Error launching installer: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun downloadAndOpenFile(
        item: StorageItem,
        onDownloaded: (File) -> Unit = { launchFileIntent(it) }
    ) {
        val alreadyCached = RemoteCacheManager.getCachedFile(this, item)
        if (alreadyCached != null) {
            onDownloaded(alreadyCached)
            return
        }

        when (item.backendType) {
            StorageBackendType.LOCAL -> {}
            StorageBackendType.DRIVE -> {
                if (!NetworkHelper.isNetworkAvailable(this)) {
                    Toast.makeText(this, "No internet connection. Cannot download file.", Toast.LENGTH_SHORT).show()
                    return
                }
            }
            StorageBackendType.SMB -> {
                if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this)) {
                    Toast.makeText(this, "Wi-Fi is turned off. Cannot download file from Samba.", Toast.LENGTH_SHORT).show()
                    return
                }
            }
            StorageBackendType.FTP -> {
                if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this)) {
                    Toast.makeText(this, "Wi-Fi is turned off. Cannot download file from FTP.", Toast.LENGTH_SHORT).show()
                    return
                }
            }
        }

        val progressDialog = showProgressDialog(getString(R.string.downloading), item.name)
        lifecycleScope.launch {
            try {
                val cachedFile = RemoteCacheManager.downloadToCache(this@MainActivity, currentBackend, item)
                progressDialog.dismiss()
                if (cachedFile != null) {
                    adapter.notifyDataSetChanged()
                    onDownloaded(cachedFile)
                } else {
                    Toast.makeText(this@MainActivity, R.string.error_downloading, Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                progressDialog.dismiss()
                val errorMsg = resolveHumanReadableError(e, currentBackend)
                Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun getMimeType(ext: String): String {
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "*/*"
    }

    private fun updateActionMode(selectedCount: Int) {
        if (selectedCount > 0) {
            binding.topBar.visibility = View.GONE
            binding.actionModeBar.visibility = View.VISIBLE
            binding.tvSelectedCount.text = "$selectedCount selected"
            if (isPickerMode) {
                val fileCount = adapter.selectedItems.count { !it.isDirectory }
                if (fileCount > 0) {
                    binding.layoutSaveIncoming.visibility = View.VISIBLE
                    binding.layoutPaste.visibility = View.GONE
                    binding.btnSaveIncoming.text = "Select ($fileCount)"
                } else {
                    binding.layoutSaveIncoming.visibility = View.GONE
                }
            }
        } else {
            binding.actionModeBar.visibility = View.GONE
            binding.topBar.visibility = View.VISIBLE
            if (isPickerMode && incomingSharedItems.isEmpty()) {
                binding.layoutSaveIncoming.visibility = View.GONE
            }
        }
    }

    private fun updatePasteBar() {
        if (incomingSharedItems.isNotEmpty()) {
            binding.layoutPaste.visibility = View.GONE
            return
        }
        val state = TransferManager.clipboard
        if (state != null && state.items.isNotEmpty()) {
            binding.layoutPaste.visibility = View.VISIBLE
            val action = if (state.isCut) "Move here" else "Paste here"
            binding.btnPaste.text = "$action (${state.items.size})"
        } else {
            binding.layoutPaste.visibility = View.GONE
        }
    }

    private fun updateSaveIncomingBar() {
        if (incomingSharedItems.isNotEmpty()) {
            binding.layoutSaveIncoming.visibility = View.VISIBLE
            binding.layoutPaste.visibility = View.GONE
            val text = if (incomingSharedItems.size == 1) {
                getString(R.string.save_here_single, incomingSharedItems.first().name)
            } else {
                getString(R.string.save_here_multiple, incomingSharedItems.size)
            }
            binding.btnSaveIncoming.text = text
        } else {
            binding.layoutSaveIncoming.visibility = View.GONE
            updatePasteBar()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val action = intent.action
        if (action == Intent.ACTION_GET_CONTENT || action == Intent.ACTION_PICK) {
            isPickerMode = true
            pickerAllowMultiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
            val msg = if (pickerAllowMultiple) {
                "Tap a file or long-press to select multiple"
            } else {
                "Tap a file to select it"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            return
        }
        handleIncomingShare(intent)
    }

    private fun pickStorageItems(items: List<StorageItem>) {
        if (items.isEmpty()) return
        if (items.size == 1) {
            val item = items.first()
            if (item.backendType == StorageBackendType.LOCAL) {
                val file = File(item.path)
                if (file.exists()) {
                    returnPickedFiles(listOf(file))
                }
            } else {
                downloadAndOpenFile(item) { cached ->
                    returnPickedFiles(listOf(cached))
                }
            }
            return
        }

        val progress = showProgressDialog(getString(R.string.downloading), "Preparing ${items.size} files...")
        lifecycleScope.launch {
            val resolved = mutableListOf<File>()
            for (item in items) {
                if (item.backendType == StorageBackendType.LOCAL) {
                    val f = File(item.path)
                    if (f.exists()) resolved.add(f)
                } else {
                    val cached = RemoteCacheManager.getCachedFile(this@MainActivity, item)
                        ?: RemoteCacheManager.downloadToCache(this@MainActivity, currentBackend, item)
                    if (cached != null) resolved.add(cached)
                }
            }
            progress.dismiss()
            if (resolved.isNotEmpty()) {
                returnPickedFiles(resolved)
            } else {
                Toast.makeText(this@MainActivity, R.string.error_downloading, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun returnPickedFiles(files: List<File>) {
        if (files.isEmpty()) return
        lifecycleScope.launch {
            try {
                val uris = withContext(Dispatchers.IO) {
                    files.map { resolvePickerUri(it) }
                }
                val caller = callingPackage
                if (caller != null) {
                    for (uri in uris) {
                        try {
                            grantUriPermission(caller, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        } catch (_: Exception) {}
                    }
                }
                val resultIntent = Intent().apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    data = uris.first()
                    val clip = ClipData.newUri(contentResolver, "Picked files", uris.first())
                    for (i in 1 until uris.size) {
                        clip.addItem(ClipData.Item(uris[i]))
                    }
                    clipData = clip
                }
                setResult(Activity.RESULT_OK, resultIntent)
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Cannot select file: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun resolvePickerUri(file: File): Uri {
        val mime = getMimeType(file.extension)
        val collection: Uri? = when {
            mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> null
        }

        if (collection != null) {
            try {
                val projection = arrayOf(MediaStore.MediaColumns._ID)
                val selection = "${MediaStore.MediaColumns.DATA} = ?"
                val selectionArgs = arrayOf(file.absolutePath)
                contentResolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        return ContentUris.withAppendedId(collection, id)
                    }
                }
            } catch (_: Exception) {}
        }

        return FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    }

    private fun handleIncomingShare(intent: Intent?) {
        if (intent == null) return
        val items = IncomingShareHelper.parseIncomingIntent(this, intent)
        if (items.isNotEmpty()) {
            incomingSharedItems = items
            updateSaveIncomingBar()
            val msg = if (items.size == 1) {
                "Select destination folder and tap 'Save here' for ${items.first().name}"
            } else {
                "Select destination folder and tap 'Save here' for ${items.size} files"
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun executeSaveIncoming() {
        if (incomingSharedItems.isEmpty()) return

        when (currentBackend.type) {
            StorageBackendType.SMB, StorageBackendType.FTP -> {
                if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this)) {
                    Toast.makeText(this, "Wi-Fi is turned off. Connect to Wi-Fi to save files.", Toast.LENGTH_SHORT).show()
                    return
                }
            }
            StorageBackendType.DRIVE -> {
                if (!NetworkHelper.isNetworkAvailable(this)) {
                    Toast.makeText(this, "No internet connection. Connect to network to save files.", Toast.LENGTH_SHORT).show()
                    return
                }
            }
            else -> {}
        }

        val itemsToSave = incomingSharedItems
        val progress = showProgressDialog(getString(R.string.saving_files), "Preparing...")

        lifecycleScope.launch {
            var successCount = 0
            itemsToSave.forEachIndexed { index, item ->
                withContext(Dispatchers.Main) {
                    progress.findViewById<TextView>(R.id.tvProgressStatus)?.text = "(${index + 1}/${itemsToSave.size}) ${item.name}"
                }
                val targetPath = IncomingShareHelper.resolveUniqueTargetPath(currentBackend, currentPath, item.name)
                val ok = IncomingShareHelper.saveItemToBackend(this@MainActivity, item, currentBackend, targetPath)
                if (ok) {
                    successCount++
                }
            }

            progress.dismiss()
            incomingSharedItems = emptyList()
            updateSaveIncomingBar()
            loadDirectory(currentPath)

            if (successCount == itemsToSave.size) {
                val msg = if (itemsToSave.size == 1) {
                    getString(R.string.file_saved_success)
                } else {
                    getString(R.string.files_saved_success, successCount)
                }
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
            } else if (successCount > 0) {
                Toast.makeText(this@MainActivity, "Saved $successCount of ${itemsToSave.size} files", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this@MainActivity, R.string.error_saving_files, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun executePaste() {
        val clipboard = TransferManager.clipboard ?: return
        val sourceBackend = clipboard.sourceBackend
        val targetBackend = currentBackend

        val sourceNeedsWifi = sourceBackend.type == StorageBackendType.SMB || sourceBackend.type == StorageBackendType.FTP
        val targetNeedsWifi = targetBackend.type == StorageBackendType.SMB || targetBackend.type == StorageBackendType.FTP
        if ((sourceNeedsWifi || targetNeedsWifi) && !NetworkHelper.isWifiOrLocalNetworkAvailable(this)) {
            Toast.makeText(this, "Wi-Fi is turned off. Please connect to Wi-Fi to transfer files.", Toast.LENGTH_SHORT).show()
            return
        }

        val sourceNeedsDrive = sourceBackend.type == StorageBackendType.DRIVE
        val targetNeedsDrive = targetBackend.type == StorageBackendType.DRIVE
        if ((sourceNeedsDrive || targetNeedsDrive) && !NetworkHelper.isNetworkAvailable(this)) {
            Toast.makeText(this, "No internet connection. Please check your network to transfer files.", Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = showProgressDialog("Transferring...", "Preparing...")
        lifecycleScope.launch {
            try {
                val ok = TransferManager.executePaste(
                    targetBackend = currentBackend,
                    targetDirPath = currentPath,
                    onProgress = { file, _, total, index ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            dialog.findViewById<TextView>(R.id.tvProgressStatus)?.text = "($index/$total) $file"
                        }
                    }
                )
                dialog.dismiss()
                updatePasteBar()
                if (ok) {
                    Toast.makeText(this@MainActivity, "Successfully completed", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "Transfer completed with warnings", Toast.LENGTH_SHORT).show()
                }
                loadDirectory(currentPath)
            } catch (e: Exception) {
                dialog.dismiss()
                updatePasteBar()
                val errorMsg = resolveHumanReadableError(e, currentBackend)
                Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                loadDirectory(currentPath)
            }
        }
    }

    private fun showSelectionMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val selected = adapter.selectedItems.toList()

        popup.menu.add(0, 1, 0, "Cut")
        popup.menu.add(0, 2, 0, "Compress")
        if (selected.size == 1) {
            popup.menu.add(0, 3, 0, R.string.action_rename)
            val ext = selected.first().extension
            if (ext == "zip" || ext == "tar" || ext == "gz" || ext == "tgz") {
                popup.menu.add(0, 4, 0, "Extract here")
            }
        }
        popup.menu.add(0, 5, 0, R.string.action_share)

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { // Cut
                    TransferManager.clipboard = ClipboardState(selected, currentBackend, isCut = true)
                    adapter.clearSelection()
                    updatePasteBar()
                    Toast.makeText(this, "${selected.size} cut", Toast.LENGTH_SHORT).show()
                }
                2 -> showCompressDialog(selected)
                3 -> showRenameDialog(selected.first())
                4 -> extractArchive(selected.first())
                5 -> shareSelectedFiles(selected)
            }
            true
        }
        popup.show()
    }

    private fun shareSelectedFiles(items: List<StorageItem>) {
        if (items.isEmpty()) return
        try {
            val uris = ArrayList<Uri>()
            items.forEach {
                if (it.backendType == StorageBackendType.LOCAL) {
                    val file = File(it.path)
                    if (file.exists() && !file.isDirectory) {
                        uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", file))
                    }
                } else {
                    val cached = RemoteCacheManager.getCachedFile(this, it)
                    if (cached != null && cached.exists() && !cached.isDirectory) {
                        uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", cached))
                    }
                }
            }
            if (uris.isEmpty()) {
                Toast.makeText(this, R.string.no_files_to_share, Toast.LENGTH_SHORT).show()
                return
            }
            if (uris.size == 1) {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "*/*"
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Share file"))
            } else {
                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Share files"))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Error sharing: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAndConfigureDialog(dialog: Dialog) {
        dialog.show()
        dialog.window?.let { window ->
            val displayMetrics = resources.displayMetrics
            val targetWidth = (displayMetrics.widthPixels * 0.90).toInt().coerceAtMost(dpToPx(400))
            window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun dpToPx(dp: Int): Int {
        return (dp * resources.displayMetrics.density).toInt()
    }

    private fun checkRemoteNetworkAvailable(): Boolean {
        when (currentBackend.type) {
            StorageBackendType.SMB, StorageBackendType.FTP -> {
                if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this)) {
                    Toast.makeText(this, "Wi-Fi is turned off. Please connect to Wi-Fi.", Toast.LENGTH_SHORT).show()
                    return false
                }
            }
            StorageBackendType.DRIVE -> {
                if (!NetworkHelper.isNetworkAvailable(this)) {
                    Toast.makeText(this, "No internet connection. Please check your network.", Toast.LENGTH_SHORT).show()
                    return false
                }
            }
            else -> {}
        }
        return true
    }

    data class CreationTarget(
        val name: String,
        val isFile: Boolean
    )

    private fun parseCreationTarget(rawInput: String): CreationTarget? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        // Rule 1: Trailing slash explicitly forces FOLDER (Oil.nvim style, e.g. "app.ts/", "app/")
        if (trimmed.endsWith("/")) {
            val folderName = trimmed.trimEnd('/').trim()
            if (folderName.isEmpty()) return null
            return CreationTarget(name = folderName, isFile = false)
        }

        // Rule 2: If no trailing slash, check if it has a file extension
        // e.g. "app.ts", "notes.txt", "data.json" -> File
        // e.g. "app", "documents", "my-folder" -> Folder
        val lastDot = trimmed.lastIndexOf('.')
        val isFile = lastDot >= 0 && lastDot < trimmed.length - 1
        return CreationTarget(name = trimmed, isFile = isFile)
    }

    private fun showNewFolderDialog() {
        if (!checkRemoteNetworkAvailable()) return
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_new_folder)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val et = dialog.findViewById<EditText>(R.id.etFolderName)
        val tvIndicator = dialog.findViewById<TextView>(R.id.tvItemTypeIndicator)
        val btnCancel = dialog.findViewById<Button>(R.id.btnCancel)
        val btnConfirm = dialog.findViewById<Button>(R.id.btnConfirm)

        fun updateTypePreview(rawInput: String) {
            val target = parseCreationTarget(rawInput)
            if (target == null) {
                tvIndicator?.text = "Tip: End with / for folder (app.ts/), with extension for file (app.ts), or none for folder"
                btnConfirm?.text = "Create"
                return
            }
            if (target.isFile) {
                val ext = target.name.substringAfterLast('.', "")
                tvIndicator?.text = "📄 File: ${target.name} (.$ext)"
                btnConfirm?.text = "Create File"
            } else {
                tvIndicator?.text = "📁 Folder: ${target.name}"
                btnConfirm?.text = "Create Folder"
            }
        }

        et.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                updateTypePreview(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        updateTypePreview("")

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnConfirm.setOnClickListener {
            val target = parseCreationTarget(et.text.toString())
            if (target != null && target.name.isNotEmpty()) {
                lifecycleScope.launch {
                    try {
                        val ok = if (target.isFile) {
                            currentBackend.createFile(currentPath, target.name)
                        } else {
                            currentBackend.createFolder(currentPath, target.name)
                        }
                        dialog.dismiss()
                        if (ok) {
                            loadDirectory(currentPath)
                            val successMsg = if (target.isFile) "File created: ${target.name}" else "Folder created: ${target.name}"
                            Toast.makeText(this@MainActivity, successMsg, Toast.LENGTH_SHORT).show()
                        } else {
                            val failMsg = if (target.isFile) "Could not create file" else "Could not create folder"
                            Toast.makeText(this@MainActivity, failMsg, Toast.LENGTH_SHORT).show()
                        }
                    } catch (e: Exception) {
                        dialog.dismiss()
                        val errorMsg = resolveHumanReadableError(e, currentBackend)
                        Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        showAndConfigureDialog(dialog)
    }

    private fun showRenameDialog(item: StorageItem) {
        if (!checkRemoteNetworkAvailable()) return
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_rename)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val et = dialog.findViewById<EditText>(R.id.etNewName)
        et.setText(item.name)
        et.setSelection(item.name.lastIndexOf('.').let { if (it > 0) it else item.name.length })

        val btnCancel = dialog.findViewById<Button>(R.id.btnCancel)
        val btnConfirm = dialog.findViewById<Button>(R.id.btnConfirm)

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnConfirm.setOnClickListener {
            val newName = et.text.toString().trim()
            if (newName.isNotEmpty() && newName != item.name) {
                lifecycleScope.launch {
                    try {
                        val ok = currentBackend.rename(item, newName)
                        dialog.dismiss()
                        adapter.clearSelection()
                        if (ok) {
                            loadDirectory(currentPath)
                        } else {
                            Toast.makeText(this@MainActivity, "Could not rename", Toast.LENGTH_SHORT).show()
                        }
                    } catch (e: Exception) {
                        dialog.dismiss()
                        val errorMsg = resolveHumanReadableError(e, currentBackend)
                        Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        showAndConfigureDialog(dialog)
    }

    private fun confirmDeleteSelected() {
        if (!checkRemoteNetworkAvailable()) return
        val selected = adapter.selectedItems.toList()
        AlertDialog.Builder(this)
            .setTitle(R.string.action_delete)
            .setMessage("Do you want to permanently delete ${selected.size} item(s)?")
            .setPositiveButton(R.string.action_delete) { _, _ ->
                val progress = showProgressDialog("Deleting...", "Deleting files...")
                lifecycleScope.launch {
                    var failedCount = 0
                    try {
                        selected.forEach { item ->
                            val ok = currentBackend.delete(item)
                            if (!ok) {
                                failedCount++
                            }
                        }
                        progress.dismiss()
                        adapter.clearSelection()
                        loadDirectory(currentPath)
                        if (failedCount > 0) {
                            Toast.makeText(
                                this@MainActivity,
                                if (failedCount == selected.size) "Could not delete file or folder"
                                else "Could not delete $failedCount of ${selected.size} items",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } catch (e: Exception) {
                        progress.dismiss()
                        adapter.clearSelection()
                        val errorMsg = resolveHumanReadableError(e, currentBackend)
                        Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                        loadDirectory(currentPath)
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showArchiveDialog(item: StorageItem) {
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setItems(arrayOf("Extract here", "Open with external app")) { _, which ->
                if (which == 0) {
                    extractArchive(item)
                } else {
                    openFile(item)
                }
            }
            .show()
    }

    private fun extractArchive(item: StorageItem) {
        if (currentBackend.type != StorageBackendType.LOCAL) {
            Toast.makeText(this, "To extract remote files, download them locally first.", Toast.LENGTH_LONG).show()
            return
        }
        val file = File(item.path)
        val targetDir = File(file.parentFile, file.nameWithoutExtension)
        val isGzip = file.name.endsWith(".tar.gz", ignoreCase = true) || file.name.endsWith(".tgz", ignoreCase = true)
        val isTar = file.name.endsWith(".tar", ignoreCase = true) || isGzip

        val progress = showProgressDialog("Extracting...", item.name)
        lifecycleScope.launch {
            val ok = if (isTar) {
                ArchiveManager.extractTar(file, targetDir, isGzip) { cur, _ ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        progress.findViewById<TextView>(R.id.tvProgressStatus)?.text = cur
                    }
                }
            } else {
                ArchiveManager.extractZip(file, targetDir) { cur, _ ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        progress.findViewById<TextView>(R.id.tvProgressStatus)?.text = cur
                    }
                }
            }
            progress.dismiss()
            if (ok) {
                Toast.makeText(this@MainActivity, "Extraction completed in ${targetDir.name}", Toast.LENGTH_SHORT).show()
                loadDirectory(currentPath)
            } else {
                Toast.makeText(this@MainActivity, "Error extracting file", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showCompressDialog(items: List<StorageItem>) {
        if (currentBackend.type != StorageBackendType.LOCAL) {
            Toast.makeText(this, "Direct compression is only available for local storage.", Toast.LENGTH_LONG).show()
            return
        }
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_compress)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val et = dialog.findViewById<EditText>(R.id.etArchiveName)
        val defaultName = if (items.size == 1) items.first().name.substringBeforeLast('.') else "compressed_file"
        et.setText(defaultName)

        val rg = dialog.findViewById<RadioGroup>(R.id.rgArchiveFormat)
        val btnCancel = dialog.findViewById<Button>(R.id.btnCancel)
        val btnCompress = dialog.findViewById<Button>(R.id.btnCompress)

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnCompress.setOnClickListener {
            val name = et.text.toString().trim()
            if (name.isEmpty()) return@setOnClickListener

            val (ext, isGzip, isTar) = when (rg.checkedRadioButtonId) {
                R.id.rbTarGz -> Triple(".tar.gz", true, true)
                R.id.rbTar -> Triple(".tar", false, true)
                else -> Triple(".zip", false, false)
            }

            val targetFile = File(currentPath, "$name$ext")
            val sourceFiles = items.map { File(it.path) }

            dialog.dismiss()
            adapter.clearSelection()

            val progress = showProgressDialog("Compressing...", targetFile.name)
            lifecycleScope.launch {
                val ok = if (isTar) {
                    ArchiveManager.createTar(sourceFiles, targetFile, isGzip) { cur, _ ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            progress.findViewById<TextView>(R.id.tvProgressStatus)?.text = cur
                        }
                    }
                } else {
                    ArchiveManager.createZip(sourceFiles, targetFile) { cur, _ ->
                        lifecycleScope.launch(Dispatchers.Main) {
                            progress.findViewById<TextView>(R.id.tvProgressStatus)?.text = cur
                        }
                    }
                }
                progress.dismiss()
                if (ok) {
                    Toast.makeText(this@MainActivity, "Compressed successfully: ${targetFile.name}", Toast.LENGTH_SHORT).show()
                    loadDirectory(currentPath)
                } else {
                    Toast.makeText(this@MainActivity, "Error compressing", Toast.LENGTH_SHORT).show()
                }
            }
        }
        showAndConfigureDialog(dialog)
    }

    private fun showProgressDialog(title: String, initialStatus: String): Dialog {
        val dialog = Dialog(this).apply {
            setContentView(R.layout.dialog_progress)
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            setCancelable(false)
            findViewById<TextView>(R.id.tvProgressTitle).text = title
            findViewById<TextView>(R.id.tvProgressStatus).text = initialStatus
        }
        showAndConfigureDialog(dialog)
        return dialog
    }

    private fun setupDrawer() {
        binding.btnStorageInternal.setOnClickListener {
            switchBackend(LocalStorageBackend(this))
        }

        binding.btnAppsManager.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, AppManagerActivity::class.java))
        }

        binding.btnAddConnection.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showAddConnectionDialog()
        }

        binding.btnNetworkServer.setOnClickListener {
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            showFtpServerDialog()
        }

        lifecycleScope.launch {
            FtpServerService.serverState.collect { state ->
                if (state.isRunning) {
                    binding.tvNetworkServerStatus.text = state.url
                    binding.viewNetworkServerDot.setBackgroundResource(R.drawable.bg_status_dot_active)
                } else {
                    binding.tvNetworkServerStatus.text = "FTP • Stopped"
                    binding.viewNetworkServerDot.setBackgroundResource(R.drawable.bg_status_dot_inactive)
                }
            }
        }

        updateStorageSpaceInfo()
        loadSavedConnectionsInDrawer()
    }

    private fun updateStorageSpaceInfo() {
        try {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            val bytesAvailable = stat.availableBlocksLong * stat.blockSizeLong
            val bytesTotal = stat.blockCountLong * stat.blockSizeLong
            val freeGb = bytesAvailable / (1024 * 1024 * 1024.0)
            val totalGb = bytesTotal / (1024 * 1024 * 1024.0)
            binding.tvStorageInternalSpace.text = String.format("%.1f GB libres de %.1f GB", freeGb, totalGb)
        } catch (e: Exception) {
            binding.tvStorageInternalSpace.text = "Almacenamiento listo"
        }
    }

    private fun loadSavedConnectionsInDrawer() {
        binding.layoutSavedConnections.removeAllViews()

        // SMB Connections
        val smbList = connectionRepo.getSmbConnections()
        smbList.forEach { config ->
            val itemView = ItemDrawerConnectionBinding.inflate(LayoutInflater.from(this), binding.layoutSavedConnections, false)
            itemView.ivIcon.setImageResource(R.drawable.ic_network)
            val smbTitle = when {
                config.name.isNotBlank() && !config.name.contains('/') -> config.name
                config.user.isNotBlank() -> config.user.lowercase()
                else -> config.host
            }
            itemView.tvTitle.text = smbTitle
            itemView.tvSubtitle.text = "${config.host}/${config.share}"

            itemView.root.setOnClickListener {
                switchBackend(SmbStorageBackend(config))
            }
            itemView.root.setOnLongClickListener {
                showAddSmbDialog(config)
                true
            }
            binding.layoutSavedConnections.addView(itemView.root)
        }

        // FTP Connections
        val ftpList = connectionRepo.getFtpConnections()
        ftpList.forEach { config ->
            val itemView = ItemDrawerConnectionBinding.inflate(LayoutInflater.from(this), binding.layoutSavedConnections, false)
            itemView.ivIcon.setImageResource(R.drawable.ic_storage)
            itemView.tvTitle.text = config.name
            itemView.tvSubtitle.text = "${config.host}:${config.port}"

            itemView.root.setOnClickListener {
                switchBackend(FtpStorageBackend(config))
            }
            itemView.root.setOnLongClickListener {
                showAddFtpDialog(config)
                true
            }
            binding.layoutSavedConnections.addView(itemView.root)
        }

        // Google Drive Connections
        val driveList = connectionRepo.getDriveConnections()
        driveList.forEach { config ->
            val itemView = ItemDrawerConnectionBinding.inflate(LayoutInflater.from(this), binding.layoutSavedConnections, false)
            itemView.ivIcon.setImageResource(R.drawable.ic_cloud)
            val username = config.accountEmail.substringBefore('@').lowercase().ifBlank { "drive" }
            val displayName = if (config.name.isNotBlank()) config.name else username
            itemView.tvTitle.text = displayName
            itemView.tvSubtitle.text = "Google Drive"

            itemView.root.setOnClickListener {
                switchBackend(DriveStorageBackend(config, this@MainActivity))
            }
            itemView.root.setOnLongClickListener {
                showManageDriveDialog(config)
                true
            }
            binding.layoutSavedConnections.addView(itemView.root)
        }
    }

    private fun showManageDriveDialog(config: DriveConnectionConfig) {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_manage_drive)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val username = config.accountEmail.substringBefore('@').lowercase().ifBlank { "drive" }
        val displayName = if (config.name.isNotBlank()) config.name else username

        val tvAccount = dialog.findViewById<TextView>(R.id.tvDriveAccount)
        val etName = dialog.findViewById<EditText>(R.id.etDriveName)
        val btnChangeAccount = dialog.findViewById<Button>(R.id.btnDriveChangeAccount)
        val btnDelete = dialog.findViewById<Button>(R.id.btnDeleteConnection)
        val btnCancel = dialog.findViewById<Button>(R.id.btnCancel)
        val btnSave = dialog.findViewById<Button>(R.id.btnSave)

        tvAccount?.text = "Cuenta vinculada: ${config.accountEmail}"
        etName?.setText(displayName)

        btnChangeAccount?.setOnClickListener {
            dialog.dismiss()
            startDriveAccountPicker()
        }

        btnDelete?.setOnClickListener {
            dialog.dismiss()
            deleteSavedConnection("Drive", config.id, displayName)
        }

        btnCancel?.setOnClickListener { dialog.dismiss() }

        btnSave?.setOnClickListener {
            val newName = etName?.text?.toString()?.trim() ?: ""
            val updated = config.copy(name = newName)
            connectionRepo.saveDriveConnection(updated)
            dialog.dismiss()
            loadSavedConnectionsInDrawer()
            if (currentBackend is DriveStorageBackend) {
                switchBackend(DriveStorageBackend(updated, this@MainActivity))
            }
        }

        showAndConfigureDialog(dialog)
    }

    private fun toggleDarkMode() {
        val prefs = getSharedPreferences("explorer_prefs", Context.MODE_PRIVATE)
        val isCurrentlyDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val newMode = !isCurrentlyDark
        prefs.edit().putBoolean("dark_mode", newMode).apply()
        AppCompatDelegate.setDefaultNightMode(
            if (newMode) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
        )
        val msg = if (newMode) "Dark mode enabled" else "Light mode enabled"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun deleteSavedConnection(type: String, id: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle("Delete connection")
            .setMessage("Do you want to delete connection '$name'?")
            .setPositiveButton("Delete") { _, _ ->
                when (type) {
                    "SMB" -> connectionRepo.deleteSmbConnection(id)
                    "FTP" -> connectionRepo.deleteFtpConnection(id)
                    "Drive" -> connectionRepo.deleteDriveConnection(id)
                }
                loadSavedConnectionsInDrawer()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun switchBackend(newBackend: StorageBackend) {
        lifecycleScope.launch {
            currentBackend.disconnect()
            currentBackend = newBackend
            adapter.currentBackend = newBackend
            currentPath = newBackend.rootPath
            binding.drawerLayout.closeDrawer(GravityCompat.START)
            loadDirectory(currentPath)
        }
    }

    private fun showAddConnectionDialog() {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_add_connection_type)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        dialog.findViewById<View>(R.id.btnOptionSmb).setOnClickListener {
            dialog.dismiss()
            showAddSmbDialog()
        }
        dialog.findViewById<View>(R.id.btnOptionFtp).setOnClickListener {
            dialog.dismiss()
            showAddFtpDialog()
        }
        dialog.findViewById<View>(R.id.btnOptionDrive).setOnClickListener {
            dialog.dismiss()
            startDriveAccountPicker()
        }
        showAndConfigureDialog(dialog)
    }

    private fun showAddFtpDialog(existingConfig: FtpConnectionConfig? = null) {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_add_ftp)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val tvTitle = dialog.findViewById<TextView>(R.id.tvFtpDialogTitle)
        val etName = dialog.findViewById<EditText>(R.id.etFtpName)
        val etHost = dialog.findViewById<EditText>(R.id.etFtpHost)
        val etPort = dialog.findViewById<EditText>(R.id.etFtpPort)
        val etUser = dialog.findViewById<EditText>(R.id.etFtpUser)
        val etPass = dialog.findViewById<EditText>(R.id.etFtpPassword)
        val cbPassive = dialog.findViewById<CheckBox>(R.id.cbFtpPassive)
        val btnConnect = dialog.findViewById<Button>(R.id.btnConnect)
        val btnDeleteConnection = dialog.findViewById<Button>(R.id.btnDeleteConnection)

        if (existingConfig != null) {
            tvTitle?.text = "Editar conexión FTP"
            etName.setText(existingConfig.name)
            etHost.setText(existingConfig.host)
            etPort.setText(existingConfig.port.toString())
            etUser.setText(existingConfig.user)
            etPass.setText(existingConfig.password)
            cbPassive?.isChecked = existingConfig.isPassive
            btnConnect.text = "Guardar"
            btnDeleteConnection?.visibility = View.VISIBLE
            btnDeleteConnection?.setOnClickListener {
                dialog.dismiss()
                deleteSavedConnection("FTP", existingConfig.id, existingConfig.name.ifBlank { existingConfig.host })
            }
        } else {
            tvTitle?.text = "Conectar a Servidor FTP"
            btnConnect.text = "Conectar"
            btnDeleteConnection?.visibility = View.GONE
        }

        dialog.findViewById<Button>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }
        btnConnect.setOnClickListener {
            if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this)) {
                Toast.makeText(this, "Wi-Fi is turned off. Please connect to Wi-Fi to connect to FTP.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val host = etHost.text.toString().trim()
            if (host.isEmpty()) {
                etHost.error = "Ingresa la dirección IP o servidor"
                return@setOnClickListener
            }
            val port = etPort.text.toString().toIntOrNull() ?: 21
            val config = FtpConnectionConfig(
                id = existingConfig?.id ?: UUID.randomUUID().toString(),
                name = etName.text.toString().trim().ifBlank { host },
                host = host,
                port = port,
                user = etUser.text.toString().trim(),
                password = etPass.text.toString().trim(),
                isPassive = cbPassive?.isChecked ?: true
            )
            connectionRepo.saveFtpConnection(config)
            dialog.dismiss()
            loadSavedConnectionsInDrawer()
            switchBackend(FtpStorageBackend(config))
        }
        showAndConfigureDialog(dialog)
    }

    private fun showAddSmbDialog(existingConfig: SmbConnectionConfig? = null) {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_add_smb)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val tvTitle = dialog.findViewById<TextView>(R.id.tvSmbDialogTitle)
        val etHost = dialog.findViewById<EditText>(R.id.etSmbHost)
        val etShare = dialog.findViewById<EditText>(R.id.etSmbShare)
        val etName = dialog.findViewById<EditText>(R.id.etSmbName)
        val etDomain = dialog.findViewById<EditText>(R.id.etSmbDomain)
        val etUser = dialog.findViewById<EditText>(R.id.etSmbUser)
        val etPass = dialog.findViewById<EditText>(R.id.etSmbPassword)
        val cbGuest = dialog.findViewById<CheckBox>(R.id.cbSmbGuest)
        val btnScan = dialog.findViewById<Button>(R.id.btnScanLan)
        val btnConnect = dialog.findViewById<Button>(R.id.btnConnect)
        val btnDeleteConnection = dialog.findViewById<Button>(R.id.btnDeleteConnection)

        if (existingConfig != null) {
            tvTitle?.text = "Editar conexión Samba (SMB)"
            etName.setText(existingConfig.name)
            etHost.setText(existingConfig.host)
            etShare.setText(existingConfig.share)
            etDomain.setText(existingConfig.domain)
            etUser.setText(existingConfig.user)
            etPass.setText(existingConfig.password)
            cbGuest.isChecked = existingConfig.isGuest
            btnConnect.text = "Guardar"
            btnDeleteConnection?.visibility = View.VISIBLE
            btnDeleteConnection?.setOnClickListener {
                dialog.dismiss()
                val displayName = existingConfig.name.ifBlank {
                    if (existingConfig.user.isNotBlank()) existingConfig.user.lowercase() else existingConfig.host
                }
                deleteSavedConnection("SMB", existingConfig.id, displayName)
            }
        } else {
            tvTitle?.text = "Conectar a Samba (SMB)"
            btnConnect.text = "Conectar"
            btnDeleteConnection?.visibility = View.GONE
        }

        cbGuest.setOnCheckedChangeListener { _, isChecked ->
            etUser.isEnabled = !isChecked
            etPass.isEnabled = !isChecked
        }

        btnScan.setOnClickListener {
            if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this@MainActivity)) {
                Toast.makeText(this@MainActivity, "Wi-Fi is turned off. Connect to Wi-Fi to scan local network.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val progress = showProgressDialog("Scanning local network...", "Searching Samba servers...")
            lifecycleScope.launch {
                val hosts = SmbScanner.scanLocalNetwork()
                progress.dismiss()
                if (hosts.isEmpty()) {
                    Toast.makeText(this@MainActivity, "No active Samba servers found on local network", Toast.LENGTH_SHORT).show()
                } else {
                    val names = hosts.map { host ->
                        if (host.hostname != host.ip) "${host.hostname} (${host.ip})" else host.ip
                    }.toTypedArray()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Discovered servers")
                        .setItems(names) { _, which ->
                            val selected = hosts[which]
                            etHost.setText(selected.ip)
                            etName.setText(if (selected.hostname != selected.ip) selected.hostname else "")
                        }
                        .show()
                }
            }
        }

        dialog.findViewById<Button>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }
        btnConnect.setOnClickListener {
            if (!NetworkHelper.isWifiOrLocalNetworkAvailable(this@MainActivity)) {
                Toast.makeText(this@MainActivity, "Wi-Fi is turned off. Connect to Wi-Fi to connect to Samba.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            var host = etHost.text.toString().trim()
            var share = etShare.text.toString().trim()
            if (host.isEmpty()) {
                etHost.error = "Enter server host or IP"
                return@setOnClickListener
            }
            if (share.isEmpty() && host.contains('/')) {
                val parts = host.split('/', limit = 2)
                host = parts[0]
                share = parts[1]
            } else if (share.isEmpty() && host.contains('\\')) {
                val parts = host.replace('\\', '/').trim('/').split('/', limit = 2)
                host = parts[0]
                share = parts[1]
            }
            if (share.isEmpty()) {
                etShare.error = "Enter shared resource name (e.g. back, storage)"
                return@setOnClickListener
            }
            val defaultName = when {
                etName.text.isNotBlank() -> etName.text.toString().trim()
                etUser.text.isNotBlank() -> etUser.text.toString().trim().lowercase()
                else -> host
            }
            val config = SmbConnectionConfig(
                id = existingConfig?.id ?: UUID.randomUUID().toString(),
                name = defaultName,
                host = host,
                share = share,
                domain = etDomain.text.toString().trim(),
                user = etUser.text.toString().trim(),
                password = etPass.text.toString().trim(),
                isGuest = cbGuest.isChecked
            )

            val progress = showProgressDialog("Checking connection...", "Connecting to Samba server...")
            lifecycleScope.launch {
                val backend = SmbStorageBackend(config)
                try {
                    backend.listFiles("", showHidden = false) // Test listing
                    progress.dismiss()
                    connectionRepo.saveSmbConnection(config)
                    dialog.dismiss()
                    loadSavedConnectionsInDrawer()
                    switchBackend(backend)
                } catch (e: Exception) {
                    progress.dismiss()
                    val errorMsg = resolveHumanReadableError(e, backend)
                    val msg = e.message ?: ""
                    when {
                        msg.contains("STATUS_BAD_NETWORK_NAME", ignoreCase = true) -> {
                            etShare.error = "Resource not found. On your PC it is named 'back' or 'storage'"
                        }
                        msg.contains("STATUS_LOGON_FAILURE", ignoreCase = true) -> {
                            etPass.error = "Incorrect username or password"
                        }
                    }
                    Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_LONG).show()
                }
            }
        }
        showAndConfigureDialog(dialog)
    }

    private fun showFtpServerDialog() {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_ftp_server)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val layoutRunning = dialog.findViewById<View>(R.id.layoutServerRunning)
        val layoutStopped = dialog.findViewById<View>(R.id.layoutServerStopped)
        val tvUrl = dialog.findViewById<TextView>(R.id.tvFtpUrl)
        val tvUser = dialog.findViewById<TextView>(R.id.tvFtpUser)
        val tvPass = dialog.findViewById<TextView>(R.id.tvFtpPassword)
        val tvWifi = dialog.findViewById<TextView>(R.id.tvWifiInfo)
        val btnCopy = dialog.findViewById<Button>(R.id.btnCopyUrl)
        val btnToggle = dialog.findViewById<Button>(R.id.btnToggleServer)
        val btnClose = dialog.findViewById<Button>(R.id.btnCloseDialog)
        val statusDot = dialog.findViewById<View>(R.id.dialogStatusDot)

        val cbAnonymous = dialog.findViewById<CheckBox>(R.id.cbAnonymous)
        val cbRandom = dialog.findViewById<CheckBox>(R.id.cbRandomPassword)
        val layoutCredentials = dialog.findViewById<View>(R.id.layoutCredentialsConfig)
        val layoutCustom = dialog.findViewById<View>(R.id.layoutCustomPassword)
        val etCustomUser = dialog.findViewById<EditText>(R.id.etCustomUser)
        val etCustomPass = dialog.findViewById<EditText>(R.id.etCustomPass)

        cbAnonymous.setOnCheckedChangeListener { _, isChecked ->
            layoutCredentials.visibility = if (isChecked) View.GONE else View.VISIBLE
        }
        cbRandom.setOnCheckedChangeListener { _, isChecked ->
            layoutCustom.visibility = if (isChecked) View.GONE else View.VISIBLE
        }

        fun updateUi(state: FtpServerService.ServerState) {
            if (state.isRunning) {
                layoutRunning.visibility = View.VISIBLE
                layoutStopped.visibility = View.GONE
                tvUrl.text = state.url
                tvUser.text = if (state.isAnonymous) "(Anonymous)" else state.user
                tvPass.text = if (state.isAnonymous) "(No password)" else state.password
                btnToggle.text = "Stop service"
                statusDot.setBackgroundResource(R.drawable.bg_status_dot_active)
            } else {
                layoutRunning.visibility = View.GONE
                layoutStopped.visibility = View.VISIBLE
                val ip = FtpServer.getLocalIpAddress()
                tvWifi.text = if (ip != null) "Local IP detected: $ip (Port: 2121)"
                              else "Not connected to Wi-Fi (enable Wi-Fi or portable hotspot)"
                btnToggle.text = "Start service"
                statusDot.setBackgroundResource(R.drawable.bg_status_dot_inactive)
            }
        }

        updateUi(FtpServerService.serverState.value)

        btnCopy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("FTP URL", tvUrl.text.toString()))
            Toast.makeText(this, "Address copied: ${tvUrl.text}", Toast.LENGTH_SHORT).show()
        }

        btnToggle.setOnClickListener {
            if (FtpServerService.serverState.value.isRunning) {
                FtpServerService.stop(this)
            } else {
                val ip = FtpServer.getLocalIpAddress()
                if (ip == null) {
                    Toast.makeText(this, "Please connect to a Wi-Fi network or enable Hotspot", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val isAnon = cbAnonymous.isChecked
                val user = if (isAnon) "anonymous"
                           else if (cbRandom.isChecked) "pc"
                           else etCustomUser.text.toString().trim().ifBlank { "pc" }
                val pass = if (isAnon) ""
                           else if (cbRandom.isChecked) (100000..999999).random().toString()
                           else etCustomPass.text.toString().trim()
                FtpServerService.start(this, port = 2121, user = user, pass = pass, isAnonymous = isAnon)
            }
        }

        val job = lifecycleScope.launch {
            FtpServerService.serverState.collect {
                updateUi(it)
            }
        }
        dialog.setOnDismissListener {
            job.cancel()
        }

        btnClose.setOnClickListener { dialog.dismiss() }
        showAndConfigureDialog(dialog)
    }

    private fun startDriveAccountPicker() {
        if (!NetworkHelper.isNetworkAvailable(this)) {
            Toast.makeText(this, "No internet connection. Please check your network to connect Google Drive.", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val intent = AccountManager.newChooseAccountIntent(
                null,
                null,
                arrayOf("com.google"),
                false,
                null,
                null,
                null,
                null
            )
            driveAccountPickerLauncher.launch(intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Could not open Google account picker", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestDriveToken(accountName: String) {
        if (!NetworkHelper.isNetworkAvailable(this)) {
            Toast.makeText(this, "No internet connection. Please check your network.", Toast.LENGTH_SHORT).show()
            return
        }
        val scope = "oauth2:https://www.googleapis.com/auth/drive"
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val token = GoogleAuthUtil.getToken(
                    this@MainActivity,
                    Account(accountName, "com.google"),
                    scope
                )
                withContext(Dispatchers.Main) {
                    binding.progressBar.visibility = View.GONE
                    val config = DriveConnectionConfig(
                        id = UUID.randomUUID().toString(),
                        accountEmail = accountName,
                        accessToken = token
                    )
                    connectionRepo.saveDriveConnection(config)
                    loadSavedConnectionsInDrawer()
                    switchBackend(DriveStorageBackend(config, this@MainActivity))
                    val username = accountName.substringBefore('@').lowercase().ifBlank { accountName }
                    Toast.makeText(this@MainActivity, "Google Drive connected: $username", Toast.LENGTH_SHORT).show()
                }
            } catch (recoverable: UserRecoverableAuthException) {
                withContext(Dispatchers.Main) {
                    binding.progressBar.visibility = View.GONE
                    pendingDriveAccount = accountName
                    driveConsentLauncher.launch(recoverable.intent)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.progressBar.visibility = View.GONE
                    val errorMsg = resolveHumanReadableError(e, DriveStorageBackend(DriveConnectionConfig("", accountName, ""), this@MainActivity))
                    Toast.makeText(this@MainActivity, "Google Drive: $errorMsg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
