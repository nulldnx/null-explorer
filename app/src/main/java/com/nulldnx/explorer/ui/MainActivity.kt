package com.nulldnx.explorer.ui

import android.Manifest
import android.accounts.Account
import android.accounts.AccountManager
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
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
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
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
            Toast.makeText(this, "Autorización de Google Drive cancelada", Toast.LENGTH_SHORT).show()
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
            if (binding.searchBar.visibility == View.VISIBLE) {
                binding.searchBar.visibility = View.GONE
                binding.etSearch.setText("")
                renderFiles(currentFiles)
            } else {
                binding.searchBar.visibility = View.VISIBLE
                binding.etSearch.requestFocus()
            }
        }

        binding.btnCloseSearch.setOnClickListener {
            binding.searchBar.visibility = View.GONE
            binding.etSearch.setText("")
            renderFiles(currentFiles)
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
            Toast.makeText(this, "${selected.size} copiado(s)", Toast.LENGTH_SHORT).show()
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
                    binding.searchBar.visibility = View.GONE
                    binding.etSearch.setText("")
                    renderFiles(currentFiles)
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
                val msg = e.message ?: ""
                val errorMsg = when {
                    msg.contains("STATUS_BAD_NETWORK_NAME", ignoreCase = true) ->
                        "El recurso compartido no existe en el servidor Samba."
                    msg.contains("STATUS_LOGON_FAILURE", ignoreCase = true) ->
                        "Error de usuario o contraseña en Samba."
                    msg.contains("STATUS_ACCESS_DENIED", ignoreCase = true) ->
                        "Acceso denegado al recurso Samba."
                    else -> "Error al listar: ${e.localizedMessage ?: e.message}"
                }
                Toast.makeText(this@MainActivity, errorMsg, Toast.LENGTH_SHORT).show()
                binding.tvEmpty.text = errorMsg
                binding.tvEmpty.visibility = View.VISIBLE
            }
        }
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
                }
                startActivity(Intent.createChooser(intent, "Abrir con"))
            } catch (e: Exception) {
                Toast.makeText(this, "No se puede abrir el archivo: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } else {
            // Download remote file to cache and open
            downloadAndOpenFile(item)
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
            Toast.makeText(this, "Error al iniciar instalador: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun downloadAndOpenFile(item: StorageItem) {
        val progressDialog = showProgressDialog("Descargando...", item.name)
        lifecycleScope.launch {
            val cacheFile = File(cacheDir, item.name)
            val inStream = currentBackend.openInputStream(item.path)
            if (inStream != null) {
                withContext(Dispatchers.IO) {
                    FileOutputStream(cacheFile).use { outStream ->
                        inStream.use { it.copyTo(outStream) }
                    }
                }
                progressDialog.dismiss()
                if (cacheFile.extension.equals("apk", ignoreCase = true)) {
                    installApk(cacheFile)
                } else {
                    val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", cacheFile)
                    val mime = getMimeType(cacheFile.extension)
                    val intent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mime)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(intent, "Abrir con"))
                }
            } else {
                progressDialog.dismiss()
                Toast.makeText(this@MainActivity, "Error al descargar archivo", Toast.LENGTH_SHORT).show()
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
            binding.tvSelectedCount.text = "$selectedCount seleccionado(s)"
        } else {
            binding.actionModeBar.visibility = View.GONE
            binding.topBar.visibility = View.VISIBLE
        }
    }

    private fun updatePasteBar() {
        val state = TransferManager.clipboard
        if (state != null && state.items.isNotEmpty()) {
            binding.layoutPaste.visibility = View.VISIBLE
            val action = if (state.isCut) "Mover aquí" else "Pegar aquí"
            binding.btnPaste.text = "$action (${state.items.size})"
        } else {
            binding.layoutPaste.visibility = View.GONE
        }
    }

    private fun executePaste() {
        val dialog = showProgressDialog("Transfiriendo...", "Preparando...")
        lifecycleScope.launch {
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
                Toast.makeText(this@MainActivity, "Completado con éxito", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@MainActivity, "Transferencia finalizada con advertencias", Toast.LENGTH_SHORT).show()
            }
            loadDirectory(currentPath)
        }
    }

    private fun showSelectionMoreMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val selected = adapter.selectedItems.toList()

        popup.menu.add(0, 1, 0, "Cortar")
        popup.menu.add(0, 2, 0, "Comprimir")
        if (selected.size == 1) {
            popup.menu.add(0, 3, 0, R.string.action_rename)
            val ext = selected.first().extension
            if (ext == "zip" || ext == "tar" || ext == "gz" || ext == "tgz") {
                popup.menu.add(0, 4, 0, "Extraer aquí")
            }
        }
        popup.menu.add(0, 5, 0, R.string.action_share)

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> { // Cut
                    TransferManager.clipboard = ClipboardState(selected, currentBackend, isCut = true)
                    adapter.clearSelection()
                    updatePasteBar()
                    Toast.makeText(this, "${selected.size} cortado(s)", Toast.LENGTH_SHORT).show()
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
                }
            }
            if (uris.isEmpty()) {
                Toast.makeText(this, "Solo se pueden compartir archivos locales descargados", Toast.LENGTH_SHORT).show()
                return
            }
            if (uris.size == 1) {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "*/*"
                    putExtra(Intent.EXTRA_STREAM, uris.first())
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Compartir archivo"))
            } else {
                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Compartir archivos"))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Error al compartir: ${e.message}", Toast.LENGTH_SHORT).show()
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

    private fun showNewFolderDialog() {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_new_folder)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val et = dialog.findViewById<EditText>(R.id.etFolderName)
        val btnCancel = dialog.findViewById<Button>(R.id.btnCancel)
        val btnConfirm = dialog.findViewById<Button>(R.id.btnConfirm)

        btnCancel.setOnClickListener { dialog.dismiss() }
        btnConfirm.setOnClickListener {
            val name = et.text.toString().trim()
            if (name.isNotEmpty()) {
                lifecycleScope.launch {
                    val ok = currentBackend.createFolder(currentPath, name)
                    dialog.dismiss()
                    if (ok) {
                        loadDirectory(currentPath)
                    } else {
                        Toast.makeText(this@MainActivity, "No se pudo crear la carpeta", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        showAndConfigureDialog(dialog)
    }

    private fun showRenameDialog(item: StorageItem) {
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
                    val ok = currentBackend.rename(item, newName)
                    dialog.dismiss()
                    adapter.clearSelection()
                    if (ok) {
                        loadDirectory(currentPath)
                    } else {
                        Toast.makeText(this@MainActivity, "No se pudo renombrar", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        showAndConfigureDialog(dialog)
    }

    private fun confirmDeleteSelected() {
        val selected = adapter.selectedItems.toList()
        AlertDialog.Builder(this)
            .setTitle(R.string.action_delete)
            .setMessage("¿Deseas eliminar definitivamente ${selected.size} elemento(s)?")
            .setPositiveButton(R.string.action_delete) { _, _ ->
                val progress = showProgressDialog("Eliminando...", "Borrando archivos...")
                lifecycleScope.launch {
                    var failedCount = 0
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
                            if (failedCount == selected.size) "No se pudo eliminar el archivo o carpeta"
                            else "No se pudieron eliminar $failedCount de ${selected.size} elementos",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showArchiveDialog(item: StorageItem) {
        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setItems(arrayOf("Extraer aquí", "Abrir con aplicación externa")) { _, which ->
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
            Toast.makeText(this, "Para extraer archivos remotos, descárgalos a local primero.", Toast.LENGTH_LONG).show()
            return
        }
        val file = File(item.path)
        val targetDir = File(file.parentFile, file.nameWithoutExtension)
        val isGzip = file.name.endsWith(".tar.gz", ignoreCase = true) || file.name.endsWith(".tgz", ignoreCase = true)
        val isTar = file.name.endsWith(".tar", ignoreCase = true) || isGzip

        val progress = showProgressDialog("Extrayendo...", item.name)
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
                Toast.makeText(this@MainActivity, "Extracción completada en ${targetDir.name}", Toast.LENGTH_SHORT).show()
                loadDirectory(currentPath)
            } else {
                Toast.makeText(this@MainActivity, "Error al extraer archivo", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showCompressDialog(items: List<StorageItem>) {
        if (currentBackend.type != StorageBackendType.LOCAL) {
            Toast.makeText(this, "La compresión directa sólo está disponible para almacenamiento local.", Toast.LENGTH_LONG).show()
            return
        }
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_compress)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val et = dialog.findViewById<EditText>(R.id.etArchiveName)
        val defaultName = if (items.size == 1) items.first().name.substringBeforeLast('.') else "archivo_comprimido"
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

            val progress = showProgressDialog("Comprimiendo...", targetFile.name)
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
                    Toast.makeText(this@MainActivity, "Comprimido con éxito: ${targetFile.name}", Toast.LENGTH_SHORT).show()
                    loadDirectory(currentPath)
                } else {
                    Toast.makeText(this@MainActivity, "Error al comprimir", Toast.LENGTH_SHORT).show()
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
                    binding.tvNetworkServerStatus.text = "FTP • Detenido"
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
        val msg = if (newMode) "Modo oscuro activado" else "Modo claro activado"
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun deleteSavedConnection(type: String, id: String, name: String) {
        AlertDialog.Builder(this)
            .setTitle("Eliminar conexión")
            .setMessage("¿Deseas eliminar la conexión '$name'?")
            .setPositiveButton("Eliminar") { _, _ ->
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
            val progress = showProgressDialog("Escaneando red local...", "Buscando servidores Samba...")
            lifecycleScope.launch {
                val hosts = SmbScanner.scanLocalNetwork()
                progress.dismiss()
                if (hosts.isEmpty()) {
                    Toast.makeText(this@MainActivity, "No se encontraron servidores Samba activos en la red local", Toast.LENGTH_SHORT).show()
                } else {
                    val names = hosts.map { host ->
                        if (host.hostname != host.ip) "${host.hostname} (${host.ip})" else host.ip
                    }.toTypedArray()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Servidores encontrados")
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
            var host = etHost.text.toString().trim()
            var share = etShare.text.toString().trim()
            if (host.isEmpty()) {
                etHost.error = "Ingresa la dirección o IP del servidor"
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
                etShare.error = "Ingresa el nombre del recurso compartido (ej. back, storage)"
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

            val progress = showProgressDialog("Verificando conexión...", "Conectando al servidor Samba...")
            lifecycleScope.launch {
                try {
                    val backend = SmbStorageBackend(config)
                    backend.listFiles("", showHidden = false) // Test listing
                    progress.dismiss()
                    connectionRepo.saveSmbConnection(config)
                    dialog.dismiss()
                    loadSavedConnectionsInDrawer()
                    switchBackend(backend)
                } catch (e: Exception) {
                    progress.dismiss()
                    val msg = e.message ?: ""
                    when {
                        msg.contains("STATUS_BAD_NETWORK_NAME", ignoreCase = true) -> {
                            etShare.error = "Recurso no encontrado. En tu PC se llama 'back' o 'storage'"
                            Toast.makeText(this@MainActivity, "El recurso compartido '$share' no existe en el servidor", Toast.LENGTH_LONG).show()
                        }
                        msg.contains("STATUS_LOGON_FAILURE", ignoreCase = true) -> {
                            etPass.error = "Usuario o contraseña incorrectos"
                            Toast.makeText(this@MainActivity, "Error de autenticación. Verifica usuario y contraseña (invitado deshabilitado)", Toast.LENGTH_LONG).show()
                        }
                        msg.contains("STATUS_ACCESS_DENIED", ignoreCase = true) -> {
                            Toast.makeText(this@MainActivity, "Acceso denegado a '$share' con ese usuario", Toast.LENGTH_LONG).show()
                        }
                        else -> {
                            Toast.makeText(this@MainActivity, "Error al conectar: ${e.localizedMessage ?: e.message}", Toast.LENGTH_LONG).show()
                        }
                    }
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
                tvUser.text = if (state.isAnonymous) "(Anónimo)" else state.user
                tvPass.text = if (state.isAnonymous) "(Sin clave)" else state.password
                btnToggle.text = "Detener servicio"
                statusDot.setBackgroundResource(R.drawable.bg_status_dot_active)
            } else {
                layoutRunning.visibility = View.GONE
                layoutStopped.visibility = View.VISIBLE
                val ip = FtpServer.getLocalIpAddress()
                tvWifi.text = if (ip != null) "IP local detectada: $ip (Puerto: 2121)"
                              else "No conectado a Wi-Fi (activa Wi-Fi o zona portátil)"
                btnToggle.text = "Iniciar servicio"
                statusDot.setBackgroundResource(R.drawable.bg_status_dot_inactive)
            }
        }

        updateUi(FtpServerService.serverState.value)

        btnCopy.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("FTP URL", tvUrl.text.toString()))
            Toast.makeText(this, "Dirección copiada: ${tvUrl.text}", Toast.LENGTH_SHORT).show()
        }

        btnToggle.setOnClickListener {
            if (FtpServerService.serverState.value.isRunning) {
                FtpServerService.stop(this)
            } else {
                val ip = FtpServer.getLocalIpAddress()
                if (ip == null) {
                    Toast.makeText(this, "Por favor conéctate a una red Wi-Fi o activa un Punto de Acceso", Toast.LENGTH_LONG).show()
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
            Toast.makeText(this, "No se pudo abrir el selector de cuentas de Google", Toast.LENGTH_SHORT).show()
        }
    }

    private fun requestDriveToken(accountName: String) {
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
                    Toast.makeText(this@MainActivity, "Google Drive conectado: $username", Toast.LENGTH_SHORT).show()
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
                    val msg = e.localizedMessage ?: "Error de autenticación"
                    Toast.makeText(this@MainActivity, "Google Drive: $msg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
