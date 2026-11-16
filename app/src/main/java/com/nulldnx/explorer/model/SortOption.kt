package com.nulldnx.explorer.model

enum class SortOption {
    NAME_ASC,
    NAME_DESC,
    DATE_DESC,
    DATE_ASC,
    SIZE_DESC,
    SIZE_ASC,
    TYPE;

    fun sort(items: List<StorageItem>): List<StorageItem> {
        val (folders, files) = items.partition { it.isDirectory }
        val sortedFolders = when (this) {
            NAME_ASC, TYPE -> folders.sortedBy { it.name.lowercase() }
            NAME_DESC -> folders.sortedByDescending { it.name.lowercase() }
            DATE_DESC -> folders.sortedByDescending { it.lastModified }
            DATE_ASC -> folders.sortedBy { it.lastModified }
            SIZE_DESC, SIZE_ASC -> folders.sortedBy { it.name.lowercase() }
        }

        val sortedFiles = when (this) {
            NAME_ASC -> files.sortedBy { it.name.lowercase() }
            NAME_DESC -> files.sortedByDescending { it.name.lowercase() }
            DATE_DESC -> files.sortedByDescending { it.lastModified }
            DATE_ASC -> files.sortedBy { it.lastModified }
            SIZE_DESC -> files.sortedByDescending { it.size }
            SIZE_ASC -> files.sortedBy { it.size }
            TYPE -> files.sortedWith(compareBy<StorageItem> { it.extension }.thenBy { it.name.lowercase() })
        }

        return sortedFolders + sortedFiles
    }
}
