package com.digieye.accessibility

import org.json.JSONObject
import java.io.File

/** A separate app-private tree. Notes, memos and pairing data live elsewhere. */
internal class HomeFiles(directory: File) {
    private val root = directory.canonicalFile
    private fun entry(path: String): File {
        if (path.isEmpty()) return root
        var dir = root
        for (part in path.split('/')) {
            require(part.isNotBlank() && part == part.trim() && !part.startsWith('.') &&
                part.none { it.isISOControl() || it == '\\' }) { "Use names relative to DigiEye Home." }
            val match = dir.listFiles()?.firstOrNull { it.name.equals(part, ignoreCase = true) }
            dir = match ?: File(dir, part)
            require(dir.canonicalFile == dir.absoluteFile) { "Choose an item inside DigiEye Home." }
        }
        return dir
    }

    private fun trashEntries() = File(root,".trash").listFiles().orEmpty()
        .filter { File(it,"path").isFile && File(it,"item").exists() }.sortedByDescending { it.lastModified() }

    @Synchronized fun perform(args: JSONObject): String {
        check(root.isDirectory || root.mkdirs()) { "Could not open DigiEye Home." }
        val file = entry(args.optString("path").trim())
        val label = if (file == root) "DigiEye Home" else file.relativeTo(root).path
        when (args.getString("action")) {
            "list", "browse" -> {
                val items = file.listFiles()?.filterNot { it.name.startsWith('.') }
                    ?.sortedBy { it.name.lowercase() } ?: error("That folder could not be opened.")
                if (args.getString("action") == "browse") {
                    return org.json.JSONArray().apply { items.forEach {
                        put(JSONObject().put("name", it.name).put("folder", it.isDirectory))
                    } }.toString()
                }
                if (items.isEmpty()) return "$label is empty."
                val page = args.optInt("page", 1)
                val pages = (items.size + 7) / 8
                require(page in 1..pages) { "Choose a page from 1 to $pages." }
                val names = items.drop((page - 1) * 8).take(8).joinToString(". ") {
                    (if (it.isDirectory) "Folder " else "File ") + it.name
                }
                return "$label. $names." + if (page < pages) " Ask for page ${page + 1}." else ""
            }
            "read" -> {
                require(file.isFile) { "Choose a text file in DigiEye Home." }
                return "$label. " + file.readText()
            }
            "trash" -> {
                return org.json.JSONArray().apply { trashEntries().forEach {
                    put(JSONObject().put("path",File(it,"path").readText()).put("id",it.name))
                } }.toString()
            }
            "delete" -> {
                require(file != root && file.exists()) { "Choose an existing file or folder inside Home." }
                val slot=File(File(root,".trash"),java.util.UUID.randomUUID().toString())
                check(slot.mkdirs()) { "Could not open Recently deleted." }
                try {
                    File(slot,"path").writeText(label)
                    check(file.renameTo(File(slot,"item"))) { "Could not move the item to Recently deleted." }
                } finally { if (!File(slot,"item").exists()) slot.deleteRecursively() }
                return "Moved $label to Recently deleted. It can be restored."
            }
            "restore" -> {
                require(file != root && !file.exists() && file.parentFile?.isDirectory == true) { "Restore the parent folder first and make sure the original name is available." }
                val slot=trashEntries().firstOrNull { File(it,"path").readText().equals(label,true) &&
                    (!args.has("id") || args.getString("id")==it.name) } ?: error("No matching item in Recently deleted.")
                check(File(slot,"item").renameTo(file)) { "Could not restore $label." }
                File(slot,"path").delete(); slot.delete()
                return "Restored $label."
            }
            "rename" -> {
                require(file != root && file.exists()) { "Choose an existing item to rename." }
                val name=args.getString("new_name")
                require(name.isNotBlank() && !name.contains('/')) { "Give one new name." }
                val to=entry(File(file.parentFile,name).relativeTo(root).path)
                require(!to.exists()) { "That name is already in use." }
                check(file.renameTo(to)) { "Could not rename $label." }
                return "Renamed $label to ${to.name}."
            }
            "create_folder", "create_file", "replace_file" -> {
                require(file != root) { "Give the full path of the new item, including its name." }
                if (args.getString("action") == "replace_file") require(file.isFile) { "Choose an existing text file." }
                else require(!file.exists()) { "That name is already in use." }
                val parent = checkNotNull(file.parentFile)
                require(parent.isDirectory) { "Create the parent folder first." }
                if (args.getString("action") == "create_folder") {
                    check(file.mkdir()) { "Could not create the folder." }
                    return "Created folder $label."
                }
                val text = args.getString("text")
                require(text.isNotBlank()) { "Give the words to put in the file." }
                val temp = File.createTempFile(".writing-", ".tmp", parent)
                try {
                    temp.writeText(text)
                    check(temp.renameTo(file)) { "Could not save the file." }
                } finally { temp.delete() }
                return "Saved file $label."
            }
            "move" -> {
                require(file != root && file.exists()) { "Choose an existing item inside DigiEye Home." }
                val folder = entry(args.getString("destination_folder").trim())
                require(folder.isDirectory) { "Choose an existing destination folder." }
                require(folder != file && !folder.path.startsWith(file.path + File.separator)) { "Choose a folder outside the item being moved." }
                val target = entry(File(folder, file.name).relativeTo(root).path)
                require(!target.exists()) { "An item with that name is already there." }
                check(file.renameTo(target)) { "Could not move $label." }
                return "Moved $label to " + (if (folder == root) "DigiEye Home." else folder.relativeTo(root).path + ".")
            }
            else -> error("Unknown DigiEye Home action.")
        }
    }
}
