package com.digieye.adapters

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject

class FileAdapter(private val context: Context) {

    companion object {
        private const val TAG = "FileAdapter"
        private const val OPENAI_CHAT_URL = "https://api.openai.com/v1/chat/completions"
        private const val MAX_RESULTS = 10
        private const val BASE_PATH = "Documents/DigiEye"
    }

    data class FileInfo(
        val uri: Uri,
        val name: String,
        val mimeType: String,
        val size: Long,
        val dateModified: Long
    )

    private val contentReader = FileContentReader(context)
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    // State
    private var currentFileList: List<FileInfo> = emptyList()
    private var currentFile: FileInfo? = null
    private var currentPage: Int = 1
    private var currentPath: String = BASE_PATH

    fun listRecent(): String {
        val files = queryFiles(sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")
        currentFileList = files
        currentFile = null
        currentPage = 1

        if (files.isEmpty()) {
            return "I didn't find any recent files."
        }

        val sb = StringBuilder("You have ${files.size} recent files. ")
        files.forEachIndexed { index, file ->
            val sizeKb = file.size / 1024
            sb.append("${index + 1}: ${file.name}, ${formatSize(file.size)}. ")
        }
        sb.append("Say a number to open one, or search for something specific.")
        return sb.toString()
    }

    fun search(query: String): String {
        val files = queryFiles(
            selection = "${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?",
            selectionArgs = arrayOf("%$query%"),
            sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
        )
        currentFileList = files
        currentFile = null
        currentPage = 1

        if (files.isEmpty()) {
            return "I didn't find any files matching '$query'."
        }

        val sb = StringBuilder("I found ${files.size} files matching '$query'. ")
        files.forEachIndexed { index, file ->
            sb.append("${index + 1}: ${file.name}, ${formatSize(file.size)}. ")
        }
        sb.append("Say a number to open one.")
        return sb.toString()
    }

    fun open(index: Int? = null, name: String? = null): String {
        val file = when {
            index != null && index in 1..currentFileList.size -> currentFileList[index - 1]
            name != null -> currentFileList.find { it.name.contains(name, ignoreCase = true) }
            else -> null
        }

        if (file == null) {
            return if (currentFileList.isEmpty()) {
                "No files are listed. Say 'show recent files' or 'search for' something first."
            } else {
                "I couldn't find that file. Say a number between 1 and ${currentFileList.size}."
            }
        }

        currentFile = file
        currentPage = 1

        val content = contentReader.readFile(file.uri, file.mimeType, currentPage)
            ?: return "I can't read ${file.name}. It might be in a format I don't support yet."

        val header = "Opening ${file.name}. "
        val pageInfo = if (content.totalPages > 1) {
            "Page ${content.currentPage} of ${content.totalPages}. "
        } else ""
        val readingNote = "Reading it word for word: "
        val footer = if (content.hasMore) " Say 'next' to continue, or 'summarize' for my interpretation." else ""

        return "$header$pageInfo$readingNote${content.text.take(2000)}$footer"
    }

    fun navigate(forward: Boolean): String {
        val file = currentFile
            ?: return "No file is open. Say 'show recent files' to start."

        currentPage = if (forward) currentPage + 1 else (currentPage - 1).coerceAtLeast(1)

        val content = contentReader.readFile(file.uri, file.mimeType, currentPage)
            ?: return "I couldn't read that page."

        // Correct the page if it was out of bounds
        currentPage = content.currentPage

        val pageInfo = if (content.totalPages > 1) {
            "Page ${content.currentPage} of ${content.totalPages}. "
        } else ""
        val footer = if (content.hasMore) " Say 'next' to continue." else " That's the end of the file."

        return "${pageInfo}Continuing: ${content.text.take(2000)}$footer"
    }

    suspend fun summarize(apiKey: String): String {
        val file = currentFile
            ?: return "No file is open. Say 'show recent files' and open one first."

        // Read the first chunk for summarization
        val content = contentReader.readFile(file.uri, file.mimeType, 1)
            ?: return "I couldn't read ${file.name} for summarization."

        val summary = summarizeWithAI(apiKey, file.name, content.text)
            ?: return "I couldn't generate a summary right now. Try again."

        return "Here's my interpretation of ${file.name}: $summary"
    }

    private suspend fun summarizeWithAI(apiKey: String, fileName: String, text: String): String? {
        val messages = JSONArray().apply {
            put(JSONObject().apply {
                put("role", "system")
                put("content", "You are DigiEye, summarizing a file for a blind user. Be concise and front-load the key information. Keep it under 4 sentences. Start with what the file is about.")
            })
            put(JSONObject().apply {
                put("role", "user")
                put("content", "Summarize this file called '$fileName':\n\n$text")
            })
        }

        val body = JSONObject().apply {
            put("model", "gpt-4o")
            put("messages", messages)
            put("max_tokens", 300)
        }

        val request = Request.Builder()
            .url(OPENAI_CHAT_URL)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return withContext(Dispatchers.IO) {
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) {
                Log.e(TAG, "OpenAI API error: ${response.code}")
                return@withContext null
            }

            val responseBody = response.body?.string() ?: return@withContext null
            val json = JSONObject(responseBody)
            json.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        }
    }

    private fun queryFiles(
        selection: String? = null,
        selectionArgs: Array<String>? = null,
        sortOrder: String? = null
    ): List<FileInfo> {
        val files = mutableListOf<FileInfo>()

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Files.getContentUri("external")
        }

        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )

        // Filter to readable file types
        val mimeFilter = "(${MediaStore.Files.FileColumns.MIME_TYPE} LIKE 'text/%' OR " +
                "${MediaStore.Files.FileColumns.MIME_TYPE} = 'application/pdf' OR " +
                "${MediaStore.Files.FileColumns.MIME_TYPE} = 'application/json')"

        val fullSelection = if (selection != null) {
            "$mimeFilter AND $selection"
        } else {
            mimeFilter
        }

        try {
            context.contentResolver.query(
                collection, projection, fullSelection, selectionArgs, sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)

                var count = 0
                while (cursor.moveToNext() && count < MAX_RESULTS) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val mime = cursor.getString(mimeCol) ?: continue
                    val size = cursor.getLong(sizeCol)
                    val date = cursor.getLong(dateCol)

                    files.add(FileInfo(
                        uri = ContentUris.withAppendedId(collection, id),
                        name = name,
                        mimeType = mime,
                        size = size,
                        dateModified = date
                    ))
                    count++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error querying files", e)
        }

        return files
    }

    private fun formatSize(bytes: Long): String {
        return when {
            bytes < 1024 -> "$bytes bytes"
            bytes < 1024 * 1024 -> "${bytes / 1024} KB"
            else -> "${"%.1f".format(bytes.toDouble() / (1024 * 1024))} MB"
        }
    }

    fun createFile(name: String, content: String = ""): String {
        val fileName = if (name.contains('.')) name else "$name.txt"

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Files.getContentUri("external")
        }

        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.DISPLAY_NAME, fileName)
            put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, currentPath)
            }
        }

        return try {
            val uri = context.contentResolver.insert(collection, values)
                ?: return "I couldn't create the file. Please try again."

            if (content.isNotEmpty()) {
                context.contentResolver.openOutputStream(uri)?.use { stream ->
                    stream.write(content.toByteArray())
                }
            }

            // Query back to get full FileInfo
            val fileInfo = queryFileByUri(uri, fileName)
            if (fileInfo != null) {
                currentFile = fileInfo
                currentPage = 1
            }

            if (content.isEmpty()) {
                "Created $fileName. You can say 'write' followed by what you want to add."
            } else {
                "Created $fileName with your content. Say 'read it back' to hear it, or 'add' to write more."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error creating file", e)
            "I couldn't create the file: ${e.message}"
        }
    }

    fun appendToFile(content: String): String {
        val file = currentFile
            ?: return "No file is open. Say 'create a note' to start a new one, or 'show recent files' to open one."

        return try {
            // Read existing content
            val existing = context.contentResolver.openInputStream(file.uri)?.use { stream ->
                stream.bufferedReader().readText()
            } ?: ""

            val newContent = if (existing.isEmpty()) content else "$existing\n$content"

            context.contentResolver.openOutputStream(file.uri, "wt")?.use { stream ->
                stream.write(newContent.toByteArray())
            }

            "Added to ${file.name}. The file now has ${newContent.length} characters. Say 'read it back' to hear it."
        } catch (e: Exception) {
            Log.e(TAG, "Error appending to file", e)
            "I couldn't write to the file: ${e.message}"
        }
    }

    fun editFile(content: String): String {
        val file = currentFile
            ?: return "No file is open. Say 'create a note' to start a new one, or 'show recent files' to open one."

        return try {
            context.contentResolver.openOutputStream(file.uri, "wt")?.use { stream ->
                stream.write(content.toByteArray())
            }

            "Replaced the contents of ${file.name}. Say 'read it back' to hear it."
        } catch (e: Exception) {
            Log.e(TAG, "Error editing file", e)
            "I couldn't edit the file: ${e.message}"
        }
    }

    // --- Directory operations ---

    fun createDirectory(name: String): String {
        val newPath = "$currentPath/$name"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Create a marker file so the directory exists in MediaStore
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val values = ContentValues().apply {
                put(MediaStore.Files.FileColumns.DISPLAY_NAME, ".digieye")
                put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, newPath)
            }
            return try {
                context.contentResolver.insert(collection, values)
                currentPath = newPath
                "Created folder $name. You're now inside it. Say 'create a note' to add a file, or 'go up' to go back."
            } catch (e: Exception) {
                Log.e(TAG, "Error creating directory", e)
                "I couldn't create that folder: ${e.message}"
            }
        } else {
            // Pre-Q: use File API directly
            val dir = java.io.File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                "DigiEye/$name"
            )
            return if (dir.mkdirs() || dir.isDirectory) {
                currentPath = newPath
                "Created folder $name. You're now inside it. Say 'create a note' to add a file, or 'go up' to go back."
            } else {
                "I couldn't create that folder."
            }
        }
    }

    fun navigateToDirectory(name: String): String {
        // Check if the directory exists by querying for files with matching relative path
        val targetPath = "$currentPath/$name"
        val exists = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            checkDirectoryExists(targetPath)
        } else {
            java.io.File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS),
                targetPath.removePrefix("Documents/")
            ).isDirectory
        }

        return if (exists) {
            currentPath = targetPath
            currentFile = null
            currentFileList = emptyList()
            val pathDisplay = currentPath.removePrefix(BASE_PATH).trimStart('/')
            "You're now in ${if (pathDisplay.isEmpty()) "the root folder" else pathDisplay}. Say 'what's here' to see the contents."
        } else {
            "I couldn't find a folder called $name in the current directory. Say 'what's here' to see available folders."
        }
    }

    fun navigateUp(): String {
        if (currentPath == BASE_PATH) {
            return "You're already at the top level DigiEye folder."
        }
        currentPath = currentPath.substringBeforeLast('/')
        if (!currentPath.startsWith(BASE_PATH)) currentPath = BASE_PATH
        currentFile = null
        currentFileList = emptyList()

        val pathDisplay = currentPath.removePrefix(BASE_PATH).trimStart('/')
        return "Moved up. You're now in ${if (pathDisplay.isEmpty()) "the root DigiEye folder" else pathDisplay}. Say 'what's here' to see the contents."
    }

    fun listDirectory(): String {
        val files = queryFilesInPath(currentPath)
        val subdirs = findSubdirectories(currentPath)

        currentFileList = files
        currentFile = null
        currentPage = 1

        val pathDisplay = currentPath.removePrefix(BASE_PATH).trimStart('/')
        val locationName = if (pathDisplay.isEmpty()) "the DigiEye folder" else pathDisplay

        val sb = StringBuilder("In $locationName: ")

        if (subdirs.isNotEmpty()) {
            sb.append("${subdirs.size} folder${if (subdirs.size > 1) "s" else ""}: ")
            subdirs.forEachIndexed { i, dir ->
                sb.append("$dir${if (i < subdirs.lastIndex) ", " else ". "}")
            }
        }

        if (files.isNotEmpty()) {
            sb.append("${files.size} file${if (files.size > 1) "s" else ""}: ")
            files.forEachIndexed { i, file ->
                sb.append("${i + 1}: ${file.name}${if (i < files.lastIndex) ", " else ". "}")
            }
        }

        if (subdirs.isEmpty() && files.isEmpty()) {
            sb.append("It's empty. Say 'create a folder' or 'create a note' to add something.")
        } else {
            sb.append("Say a folder name to enter it, or a number to open a file.")
        }

        return sb.toString()
    }

    private fun checkDirectoryExists(path: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("$path/%")
        return try {
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.Files.FileColumns._ID),
                selection, selectionArgs, null
            )?.use { it.count > 0 } ?: false
        } catch (e: Exception) {
            false
        }
    }

    private fun queryFilesInPath(path: String): List<FileInfo> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return queryFiles(sortOrder = "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC")
        }

        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )
        // Match files directly in this path (not in subdirectories)
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} = ? AND " +
                "${MediaStore.Files.FileColumns.DISPLAY_NAME} != '.digieye'"
        val selectionArgs = arrayOf("$path/")

        val files = mutableListOf<FileInfo>()
        try {
            context.contentResolver.query(
                collection, projection, selection, selectionArgs,
                "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)

                var count = 0
                while (cursor.moveToNext() && count < MAX_RESULTS) {
                    files.add(FileInfo(
                        uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol)),
                        name = cursor.getString(nameCol) ?: continue,
                        mimeType = cursor.getString(mimeCol) ?: "application/octet-stream",
                        size = cursor.getLong(sizeCol),
                        dateModified = cursor.getLong(dateCol)
                    ))
                    count++
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error querying files in path", e)
        }
        return files
    }

    private fun findSubdirectories(path: String): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()

        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val projection = arrayOf(MediaStore.Files.FileColumns.RELATIVE_PATH)
        // Find files whose path starts with ours but goes deeper
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ? AND " +
                "${MediaStore.Files.FileColumns.RELATIVE_PATH} != ?"
        val selectionArgs = arrayOf("$path/%", "$path/")

        val dirs = mutableSetOf<String>()
        try {
            context.contentResolver.query(
                collection, projection, selection, selectionArgs, null
            )?.use { cursor ->
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val relPath = cursor.getString(pathCol) ?: continue
                    // Extract the immediate subdirectory name
                    val remainder = relPath.removePrefix("$path/").trimEnd('/')
                    val firstSegment = remainder.split("/").firstOrNull()
                    if (!firstSegment.isNullOrEmpty()) {
                        dirs.add(firstSegment)
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error finding subdirectories", e)
        }
        return dirs.sorted()
    }

    private fun queryFileByUri(uri: Uri, fallbackName: String): FileInfo? {
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.MIME_TYPE,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED
        )
        return try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    FileInfo(
                        uri = uri,
                        name = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)) ?: fallbackName,
                        mimeType = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)) ?: "text/plain",
                        size = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)),
                        dateModified = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED))
                    )
                } else null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error querying file by URI", e)
            null
        }
    }

    fun renameFile(newName: String): String {
        val file = currentFile
            ?: return "No file is open. Open a file first, then say 'rename it to' followed by the new name."

        val newFileName = if (newName.contains('.')) newName else {
            val ext = file.name.substringAfterLast('.', "txt")
            "$newName.$ext"
        }

        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.DISPLAY_NAME, newFileName)
        }

        return try {
            val updated = context.contentResolver.update(file.uri, values, null, null)
            if (updated > 0) {
                // Update our cached file info
                currentFile = file.copy(name = newFileName)
                "Renamed to $newFileName."
            } else {
                "I couldn't rename the file."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error renaming file", e)
            "I couldn't rename the file: ${e.message}"
        }
    }

    fun moveFile(destination: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return "Moving files isn't supported on this version of Android."
        }

        val file = currentFile
            ?: return "No file is open. Open a file first, then say 'move it to' followed by the folder name."

        val destPath = if (destination.startsWith(BASE_PATH)) destination else "$BASE_PATH/$destination"

        val values = ContentValues().apply {
            put(MediaStore.Files.FileColumns.RELATIVE_PATH, "$destPath/")
        }

        return try {
            val updated = context.contentResolver.update(file.uri, values, null, null)
            if (updated > 0) {
                currentFile = null
                "Moved ${file.name} to ${destination}."
            } else {
                "I couldn't move the file. Make sure the folder exists."
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error moving file", e)
            "I couldn't move the file: ${e.message}"
        }
    }

    fun renameDirectory(newName: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return "Renaming folders isn't supported on this version of Android."
        }

        if (currentPath == BASE_PATH) {
            return "You can't rename the root DigiEye folder."
        }

        val oldDirName = currentPath.substringAfterLast('/')
        val parentPath = currentPath.substringBeforeLast('/')
        val newPath = "$parentPath/$newName"

        // Find all files whose RELATIVE_PATH starts with the current path
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL)
        val selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("$currentPath/%")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.RELATIVE_PATH
        )

        var movedCount = 0
        try {
            context.contentResolver.query(collection, projection, selection, selectionArgs, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.RELATIVE_PATH)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val oldRelPath = cursor.getString(pathCol)
                    val updatedPath = oldRelPath.replaceFirst(currentPath, newPath)

                    val uri = ContentUris.withAppendedId(collection, id)
                    val values = ContentValues().apply {
                        put(MediaStore.Files.FileColumns.RELATIVE_PATH, updatedPath)
                    }
                    if (context.contentResolver.update(uri, values, null, null) > 0) {
                        movedCount++
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error renaming directory", e)
            return "I couldn't rename the folder: ${e.message}"
        }

        if (movedCount > 0) {
            currentPath = newPath
            return "Renamed $oldDirName to $newName. $movedCount file${if (movedCount > 1) "s" else ""} updated."
        }
        return "I couldn't rename the folder. It might be empty."
    }

    fun getCurrentFileList(): List<FileInfo> = currentFileList
    fun getCurrentFile(): FileInfo? = currentFile
    fun getCurrentPath(): String = currentPath
}
