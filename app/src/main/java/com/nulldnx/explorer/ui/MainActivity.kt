package com.nulldnx.explorer.ui

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.Intent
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
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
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
import com.nulldnx.explorer.model.SortOption
import com.nulldnx.explorer.model.StorageBackendType
import com.nulldnx.explorer.model.StorageItem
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
    private var currentSort: SortOption = SortOption.NAME_ASC

    private val prefs by lazy { getSharedPreferences("explorer_prefs", Context.MODE_PRIVATE) }

    companion object {
        private const val PREF_SHOW_HIDDEN = "pref_show_hidden"
        private const val PREF_SORT_OPTION = "pref_sort_option"
        private const val PREF_DARK_THEME = "pref_dark_theme"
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
        val sortOrdinal = prefs.getInt(PREF_SORT_OPTION, SortOption.NAME_ASC.ordinal)
        currentSort = SortOption.values().getOrElse(sortOrdinal) { SortOption.NAME_ASC }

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

        // Drawer Button
        binding.btnDrawer.setOnClickListener {
            binding.drawerLayout.openDrawer(GravityCompat.START)
        }

        // Header Click (Navigate up) and Long Click (Toggle Hidden Files)
        binding.layoutHeader.setOnClickListener {
            navigateUp()
        }
        binding.layoutHeader.setOnLongClickListener {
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

        // 3-dots Menu
        binding.btnMenu.setOnClickListener { view ->
            showOverflowMenu(view)
        }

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
                } else {
                    finish()
                }
            }
        })
    }

    private fun canNavigateUp(): Boolean {
        val root = currentBackend.rootPath.trimEnd('/')
        val current = currentPath.trimEnd('/')
        return current.isNotEmpty() && current != root && current != "/"
    }

    private fun navigateUp() {
        if (!canNavigateUp()) {
            binding.drawerLayout.openDrawer(GravityCompat.START)
            return
        }
        val parent = currentPath.substringBeforeLast('/', "")
        val target = if (parent.isEmpty()) {
            if (currentBackend.type == StorageBackendType.LOCAL) currentBackend.rootPath else "/"
        } else parent
        loadDirectory(target)
    }

    private fun toggleHiddenFiles() {
        showHiddenFiles = !showHiddenFiles
        prefs.edit().putBoolean(PREF_SHOW_HIDDEN, showHiddenFiles).apply()

        // Haptic feedback
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator?.vibrate(40)
            }
        } catch (e: Exception) {
            // Ignore
        }

        val msg = if (showHiddenFiles) getString(R.string.hidden_files_shown) else getString(R.string.hidden_files_hidden)
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        loadDirectory(currentPath)
    }

    private fun checkAndRequestStoragePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                AlertDialog.Builder(this)
                    .setTitle(R.string.app_name)
                    .setMessage(R.string.permission_required)
                    .setPositiveButton(R.string.grant_permission) { _, _ ->
                        try {
                            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                                data = Uri.parse("package:$packageName")
                            }
                            startActivity(intent)
                        } catch (e: Exception) {
                            val intent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                            startActivity(intent)
                        }
                    }
                    .setNegativeButton(R.string.action_cancel, null)
                    .show()
            } else {
                loadDirectory(currentPath)
            }
        } else {
            val readGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            val writeGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
            if (!readGranted || !writeGranted) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    PERMISSION_REQUEST_CODE
                )
            } else {
                loadDirectory(currentPath)
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST_CODE) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                loadDirectory(currentPath)
            } else {
                Toast.makeText(this, R.string.permission_required, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val hasPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
        if (hasPermission && currentFiles.isEmpty() && ::currentBackend.isInitialized) {
            loadDirectory(currentPath)
        }
        updateDrawerStorageInfo()
        updatePasteBar()
    }

    private fun loadDirectory(path: String) {
        currentPath = path
        updateHeaderTitles()

        binding.progressBar.visibility = View.VISIBLE
        binding.tvEmpty.visibility = View.GONE

        lifecycleScope.launch {
            val items = currentBackend.listFiles(path, showHiddenFiles)
            currentFiles = items
            binding.progressBar.visibility = View.GONE
            renderFiles(items)
        }
    }

    private fun renderFiles(items: List<StorageItem>) {
        val sorted = currentSort.sort(items)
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
        val locationName = when {
            currentPath == currentBackend.rootPath -> currentBackend.rootDisplayName
            else -> currentPath.substringAfterLast('/')
        }
        binding.tvCurrentLocation.text = locationName.ifBlank { currentBackend.rootDisplayName }
        binding.tvPathBreadcrumb.text = currentPath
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

    private fun downloadAndOpenFile(item: StorageItem) {
        val progressDialog = showProgressDialog("Descargando...", item.name)
        lifecycleScope.launch {
            val cacheFile = File(cacheDir, item.name)
            val inStream = currentBackend.openInputStream(item.path)
            if (inStream != null) {
                withContext(Dispatchers.IO) {
                    FileOutputStream(cacheFile).use { outStream ->
                        inStream.copyTo(outStream)
                    }
                }
                progressDialog.dismiss()
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", cacheFile)
                val mime = getMimeType(cacheFile.extension)
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mime)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Abrir con"))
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
            binding.topBar.visibility = View.VISIBLE
            binding.actionModeBar.visibility = View.GONE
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

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, R.string.menu_new_folder)
        popup.menu.add(0, 2, 0, R.string.menu_sort)
        popup.menu.add(0, 3, 0, R.string.menu_select_all)
        popup.menu.add(0, 4, 0, R.string.menu_theme)

        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> showNewFolderDialog()
                2 -> showSortDialog()
                3 -> adapter.selectAll()
                4 -> showThemeDialog()
            }
            true
        }
        popup.show()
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
                    Toast.makeText(this, "${selected.size} para mover", Toast.LENGTH_SHORT).show()
                }
                2 -> showCompressDialog(selected)
                3 -> showRenameDialog(selected.first())
                4 -> extractArchive(selected.first())
                5 -> shareItems(selected)
            }
            true
        }
        popup.show()
    }

    private fun shareItems(items: List<StorageItem>) {
        if (currentBackend.type != StorageBackendType.LOCAL) {
            Toast.makeText(this, "Para compartir archivos de red o nube, cópialos a local primero.", Toast.LENGTH_LONG).show()
            return
        }
        try {
            if (items.size == 1) {
                val file = File(items.first().path)
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                val intent = Intent(Intent.ACTION_SEND).apply {
                    putExtra(Intent.EXTRA_STREAM, uri)
                    type = getMimeType(file.extension)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Compartir"))
            } else {
                val uris = ArrayList<Uri>()
                items.forEach { item ->
                    val file = File(item.path)
                    uris.add(FileProvider.getUriForFile(this, "$packageName.fileprovider", file))
                }
                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    type = "*/*"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(intent, "Compartir archivos"))
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Error al compartir: ${e.message}", Toast.LENGTH_SHORT).show()
        }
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
        dialog.show()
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
        dialog.show()
    }

    private fun confirmDeleteSelected() {
        val selected = adapter.selectedItems.toList()
        AlertDialog.Builder(this)
            .setTitle(R.string.action_delete)
            .setMessage("¿Deseas eliminar definitivamente ${selected.size} elemento(s)?")
            .setPositiveButton(R.string.action_delete) { _, _ ->
                val progress = showProgressDialog("Eliminando...", "Borrando archivos...")
                lifecycleScope.launch {
                    selected.forEach { currentBackend.delete(it) }
                    progress.dismiss()
                    adapter.clearSelection()
                    loadDirectory(currentPath)
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun showSortDialog() {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_sort)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val rg = dialog.findViewById<RadioGroup>(R.id.rgSortOptions)
        when (currentSort) {
            SortOption.NAME_ASC -> rg.check(R.id.rbNameAsc)
            SortOption.NAME_DESC -> rg.check(R.id.rbNameDesc)
            SortOption.DATE_DESC -> rg.check(R.id.rbDateDesc)
            SortOption.DATE_ASC -> rg.check(R.id.rbDateAsc)
            SortOption.SIZE_DESC -> rg.check(R.id.rbSizeDesc)
            SortOption.SIZE_ASC -> rg.check(R.id.rbSizeAsc)
            SortOption.TYPE -> rg.check(R.id.rbType)
        }

        rg.setOnCheckedChangeListener { _, checkedId ->
            currentSort = when (checkedId) {
                R.id.rbNameAsc -> SortOption.NAME_ASC
                R.id.rbNameDesc -> SortOption.NAME_DESC
                R.id.rbDateDesc -> SortOption.DATE_DESC
                R.id.rbDateAsc -> SortOption.DATE_ASC
                R.id.rbSizeDesc -> SortOption.SIZE_DESC
                R.id.rbSizeAsc -> SortOption.SIZE_ASC
                R.id.rbType -> SortOption.TYPE
                else -> SortOption.NAME_ASC
            }
            prefs.edit().putInt(PREF_SORT_OPTION, currentSort.ordinal).apply()
            dialog.dismiss()
            renderFiles(currentFiles)
        }
        dialog.show()
    }

    private fun showThemeDialog() {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_theme_picker)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val rg = dialog.findViewById<RadioGroup>(R.id.rgTheme)
        val isDark = prefs.getBoolean(PREF_DARK_THEME, true)
        if (isDark) rg.check(R.id.rbDark) else rg.check(R.id.rbLight)

        rg.setOnCheckedChangeListener { _, checkedId ->
            val setDark = (checkedId == R.id.rbDark)
            prefs.edit().putBoolean(PREF_DARK_THEME, setDark).apply()
            dialog.dismiss()
            AppCompatDelegate.setDefaultNightMode(
                if (setDark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO
            )
        }
        dialog.show()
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
        dialog.show()
    }

    private fun showProgressDialog(title: String, initialStatus: String): Dialog {
        val dialog = Dialog(this).apply {
            setContentView(R.layout.dialog_progress)
            window?.setBackgroundDrawableResource(android.R.color.transparent)
            setCancelable(false)
            findViewById<TextView>(R.id.tvProgressTitle).text = title
            findViewById<TextView>(R.id.tvProgressStatus).text = initialStatus
            show()
        }
        return dialog
    }

    private fun setupDrawer() {
        binding.btnStorageInternal.setOnClickListener {
            switchBackend(LocalStorageBackend(this))
        }

        binding.btnAddConnection.setOnClickListener {
            showAddConnectionDialog()
        }

        loadSavedConnectionsInDrawer()
        updateDrawerStorageInfo()
    }

    private fun updateDrawerStorageInfo() {
        try {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            val freeBytes = stat.availableBlocksLong * stat.blockSizeLong
            val totalBytes = stat.blockCountLong * stat.blockSizeLong
            val freeGb = freeBytes / (1024.0 * 1024.0 * 1024.0)
            val totalGb = totalBytes / (1024.0 * 1024.0 * 1024.0)
            binding.tvStorageInternalSpace.text = String.format("%.1f GB libres de %.1f GB", freeGb, totalGb)
        } catch (e: Exception) {
            binding.tvStorageInternalSpace.text = ""
        }

        // Secondary SD Card detection
        val externalDirs = ContextCompat.getExternalFilesDirs(this, null)
        if (externalDirs.size > 1 && externalDirs[1] != null) {
            val sdFile = externalDirs[1]
            binding.btnStorageSd.visibility = View.VISIBLE
            binding.btnStorageSd.setOnClickListener {
                switchBackend(LocalStorageBackend(this, sdFile.absolutePath, getString(R.string.storage_sd)))
            }
            try {
                val stat = StatFs(sdFile.path)
                val freeGb = (stat.availableBlocksLong * stat.blockSizeLong) / (1024.0 * 1024.0 * 1024.0)
                binding.tvStorageSdSpace.text = String.format("%.1f GB libres", freeGb)
            } catch (e: Exception) {
                binding.tvStorageSdSpace.text = ""
            }
        } else {
            binding.btnStorageSd.visibility = View.GONE
        }
    }

    private fun loadSavedConnectionsInDrawer() {
        val container = binding.layoutSavedConnections
        container.removeAllViews()

        // SMB Connections
        connectionRepo.getSmbConnections().forEach { config ->
            val itemBinding = ItemDrawerConnectionBinding.inflate(layoutInflater, container, false)
            itemBinding.ivIcon.setImageResource(R.drawable.ic_network)
            itemBinding.tvTitle.text = config.name.ifBlank { config.host }
            itemBinding.tvSubtitle.text = "${config.host}/${config.share}"
            itemBinding.btnDelete.visibility = View.VISIBLE
            itemBinding.btnDelete.setOnClickListener {
                connectionRepo.deleteSmbConnection(config.id)
                loadSavedConnectionsInDrawer()
            }
            itemBinding.root.setOnClickListener {
                switchBackend(SmbStorageBackend(config))
            }
            container.addView(itemBinding.root)
        }

        // FTP Connections
        connectionRepo.getFtpConnections().forEach { config ->
            val itemBinding = ItemDrawerConnectionBinding.inflate(layoutInflater, container, false)
            itemBinding.ivIcon.setImageResource(R.drawable.ic_storage)
            itemBinding.tvTitle.text = config.name.ifBlank { config.host }
            itemBinding.tvSubtitle.text = "FTP: ${config.host}:${config.port}"
            itemBinding.btnDelete.visibility = View.VISIBLE
            itemBinding.btnDelete.setOnClickListener {
                connectionRepo.deleteFtpConnection(config.id)
                loadSavedConnectionsInDrawer()
            }
            itemBinding.root.setOnClickListener {
                switchBackend(FtpStorageBackend(config))
            }
            container.addView(itemBinding.root)
        }

        // Drive Connections
        connectionRepo.getDriveConnections().forEach { config ->
            val itemBinding = ItemDrawerConnectionBinding.inflate(layoutInflater, container, false)
            itemBinding.ivIcon.setImageResource(R.drawable.ic_cloud)
            itemBinding.tvTitle.text = "Google Drive"
            itemBinding.tvSubtitle.text = config.accountEmail.ifBlank { "Mi Unidad" }
            itemBinding.btnDelete.visibility = View.VISIBLE
            itemBinding.btnDelete.setOnClickListener {
                connectionRepo.deleteDriveConnection(config.id)
                loadSavedConnectionsInDrawer()
            }
            itemBinding.root.setOnClickListener {
                switchBackend(DriveStorageBackend(config))
            }
            container.addView(itemBinding.root)
        }
    }

    private fun switchBackend(newBackend: StorageBackend) {
        lifecycleScope.launch {
            currentBackend.disconnect()
            currentBackend = newBackend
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
            showAddDriveDialog()
        }
        dialog.show()
    }

    private fun showAddFtpDialog() {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_add_ftp)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val etName = dialog.findViewById<EditText>(R.id.etFtpName)
        val etHost = dialog.findViewById<EditText>(R.id.etFtpHost)
        val etPort = dialog.findViewById<EditText>(R.id.etFtpPort)
        val etUser = dialog.findViewById<EditText>(R.id.etFtpUser)
        val etPass = dialog.findViewById<EditText>(R.id.etFtpPassword)
        val cbPassive = dialog.findViewById<CheckBox>(R.id.cbFtpPassive)

        dialog.findViewById<Button>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<Button>(R.id.btnConnect).setOnClickListener {
            val host = etHost.text.toString().trim()
            if (host.isEmpty()) {
                etHost.error = "Ingresa la dirección IP o servidor"
                return@setOnClickListener
            }
            val port = etPort.text.toString().toIntOrNull() ?: 21
            val config = FtpConnectionConfig(
                id = UUID.randomUUID().toString(),
                name = etName.text.toString().trim().ifBlank { host },
                host = host,
                port = port,
                user = etUser.text.toString().trim(),
                password = etPass.text.toString().trim(),
                isPassive = cbPassive.isChecked
            )
            connectionRepo.saveFtpConnection(config)
            dialog.dismiss()
            loadSavedConnectionsInDrawer()
            switchBackend(FtpStorageBackend(config))
        }
        dialog.show()
    }

    private fun showAddSmbDialog() {
        val dialog = Dialog(this)
        dialog.setContentView(R.layout.dialog_add_smb)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        val etHost = dialog.findViewById<EditText>(R.id.etSmbHost)
        val etShare = dialog.findViewById<EditText>(R.id.etSmbShare)
        val etName = dialog.findViewById<EditText>(R.id.etSmbName)
        val etDomain = dialog.findViewById<EditText>(R.id.etSmbDomain)
        val etUser = dialog.findViewById<EditText>(R.id.etSmbUser)
        val etPass = dialog.findViewById<EditText>(R.id.etSmbPassword)
        val cbGuest = dialog.findViewById<CheckBox>(R.id.cbSmbGuest)
        val btnScan = dialog.findViewById<Button>(R.id.btnScanLan)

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
                    val names = hosts.map { "${it.hostname} (${it.ip})" }.toTypedArray()
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Servidores encontrados")
                        .setItems(names) { _, which ->
                            etHost.setText(hosts[which].ip)
                            if (etName.text.isBlank()) etName.setText(hosts[which].hostname)
                        }
                        .show()
                }
            }
        }

        dialog.findViewById<Button>(R.id.btnCancel).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<Button>(R.id.btnConnect).setOnClickListener {
            val host = etHost.text.toString().trim()
            val share = etShare.text.toString().trim()
            if (host.isEmpty()) {
                etHost.error = "Ingresa la dirección o IP del servidor"
                return@setOnClickListener
            }
            if (share.isEmpty()) {
                etShare.error = "Ingresa el nombre del recurso compartido"
                return@setOnClickListener
            }
            val config = SmbConnectionConfig(
                id = UUID.randomUUID().toString(),
                name = etName.text.toString().trim().ifBlank { "$host/$share" },
                host = host,
                share = share,
                domain = etDomain.text.toString().trim(),
                user = etUser.text.toString().trim(),
                password = etPass.text.toString().trim(),
                isGuest = cbGuest.isChecked
            )
            connectionRepo.saveSmbConnection(config)
            dialog.dismiss()
            loadSavedConnectionsInDrawer()
            switchBackend(SmbStorageBackend(config))
        }
        dialog.show()
    }

    private fun showAddDriveDialog() {
        val etEmail = EditText(this).apply {
            hint = "Correo de Google o nombre de cuenta"
            setPadding(48, 32, 48, 16)
        }
        val etToken = EditText(this).apply {
            hint = "Token de acceso OAuth2 de Google Drive"
            setPadding(48, 16, 48, 32)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(etEmail)
            addView(etToken)
        }

        AlertDialog.Builder(this)
            .setTitle("Conectar Google Drive")
            .setView(container)
            .setPositiveButton("Conectar") { _, _ ->
                val email = etEmail.text.toString().trim()
                val token = etToken.text.toString().trim()
                if (token.isNotEmpty()) {
                    val config = DriveConnectionConfig(
                        id = UUID.randomUUID().toString(),
                        accountEmail = email.ifBlank { "Cuenta Google" },
                        accessToken = token
                    )
                    connectionRepo.saveDriveConnection(config)
                    loadSavedConnectionsInDrawer()
                    switchBackend(DriveStorageBackend(config))
                }
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }
}
