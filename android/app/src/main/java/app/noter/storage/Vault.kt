package app.noter.storage

import app.noter.model.Folder
import app.noter.model.Node
import app.noter.model.Note
import app.noter.model.Workspace
import app.noter.model.WorkspaceOps
import app.noter.model.normalizeSettings
import app.noter.model.toJson
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.TreeMap
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

class VaultException(message: String) : Exception(message)

/** Files changed outside Noter; the caller must reload before saving. */
open class SyncConflictException(message: String) : Exception(message)

/** Files listed in the workspace metadata that are not in the folder; the user can wait for them or open without them. */
class MissingFilesException(val paths: List<String>) : SyncConflictException(
    (if (paths.size == 1) "A file is" else "${paths.size} files are") + " missing from this workspace. If Syncthing is still running, wait for it to finish.\n\n" +
        paths.take(8).joinToString("\n") + (if (paths.size > 8) "\nand ${paths.size - 8} more" else ""),
)

/** A note in `.noter/trash` that can be restored; [parentId] is its former folder if the workspace still has it. */
class DeletedNote(val path: String, val name: String, val parentId: String?, val deletedAt: Long, val markdown: String)

private const val MAX_NOTE = 10_000_000L
private const val MAX_TOTAL = 100_000_000L
private const val MANIFEST = ".noter/workspace.json"
private const val ATTACHMENTS = "attachments"
private const val MAX_IMAGE = 20_000_000L

/**
 * Markdown files plus `.noter/workspace.json`, in the same layout as the desktop vault so both clients can share a synced folder.
 * Revisions verify note contents; routine polling uses metadata hints between bounded full audits.
 */
class Vault(private val saf: Saf, cacheDirectory: File? = null) {
    class Loaded(val workspace: Workspace, val revision: String)
    data class PreservedEdits(val snapshot: String, val folder: String?, val notes: Int)

    private class Manifest(val workspace: JSONObject, val paths: Map<String, String>, val bytes: ByteArray)
    /** [encoded] holds the file bytes of notes that are not plain UTF-8, because their text alone cannot verify the file. */
    private class Snapshot(
        val disk: TreeMap<String, Entry>, val contents: TreeMap<String, String?>, val manifest: Manifest, val encoded: Map<String, ByteArray> = emptyMap(),
    )
    private class CachedNote(val doc: String, val size: Long, val modified: Long, val text: String) {
        fun matches(entry: Entry) = entry.modified > 0 && entry.doc == doc && entry.size == size && entry.modified == modified
    }

    private companion object {
        /** Names the notes a save deleted, by their old path. Copies of renamed or moved notes are not in it. */
        const val DELETED_LIST = "deleted.json"
        const val BACKUP_INTERVAL_NS = 600_000_000_000L
        const val READ_THREADS = 4
        const val AUDIT_INTERVAL_NS = 600_000_000_000L
        const val BACKUP_RETENTION_MS = 30L * 24 * 60 * 60 * 1000
        val BACKUP_NAME = Regex("(\\d+)-[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
        val recentBackups = HashMap<String, Long>()
    }

    /**
     * Private copy of note text from the last open. Each SAF read is slow, so opening reuses text whose document, size and
     * modification time are unchanged; saves still verify the files they replace, and polling audits reread everything.
     */
    private val cacheFile = cacheDirectory?.let { directory ->
        File(directory, MessageDigest.getInstance("SHA-256").digest(saf.rootDoc.toByteArray()).joinToString("") { "%02x".format(it) } + ".json")
    }

    private fun readCache(): Map<String, CachedNote> {
        val file = cacheFile?.takeIf { it.isFile } ?: return emptyMap()
        return try {
            val notes = JSONObject(file.readText())
            notes.keys().asSequence().associateWith { path ->
                notes.getJSONObject(path).let { CachedNote(it.getString("doc"), it.getLong("size"), it.getLong("modified"), it.getString("text").removePrefix("\uFEFF")) }
            }
        } catch (_: Exception) {
            file.delete()
            emptyMap()
        }
    }

    private fun writeCache(snapshot: Snapshot, cache: Map<String, CachedNote>) {
        val file = cacheFile ?: return
        val notes = snapshot.disk.filterValues { !it.isDir && it.modified > 0 }
        if (notes.keys == cache.keys && notes.all { (path, entry) -> cache.getValue(path).matches(entry) }) return
        try {
            val json = JSONObject()
            for ((path, entry) in notes) {
                json.put(path, JSONObject().put("doc", entry.doc).put("size", entry.size).put("modified", entry.modified).put("text", snapshot.contents[path]))
            }
            file.parentFile?.mkdirs()
            val pending = File(file.parentFile, ".${file.name}.tmp")
            pending.writeText(json.toString())
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            file.delete()
        }
    }

    private fun readNotes(entries: List<Pair<String, Entry>>): Map<String, ByteArray> {
        if (entries.size < 2) return entries.associate { (path, entry) -> path to saf.read(entry.doc, MAX_NOTE) }
        val pool = Executors.newFixedThreadPool(READ_THREADS)
        try {
            val pending = entries.map { (path, entry) -> path to pool.submit<ByteArray> { saf.read(entry.doc, MAX_NOTE) } }
            return pending.associate { (path, future) ->
                path to try { future.get() } catch (problem: ExecutionException) { throw problem.cause ?: problem }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private var pollingMetadata: String? = null
    private var pollingRevision: String? = null
    private var lastFullCheck = 0L

    private fun visiblePath(path: String) {
        saf.validatePath(path)
        if (path.split('/').any { it.startsWith('.') || it == "node_modules" }) {
            throw VaultException("Workspace note paths must be visible portable files. Your files have been kept.")
        }
    }

    private fun readManifest(): Manifest {
        val entry = saf.resolve(MANIFEST) ?: return Manifest(JSONObject(), emptyMap(), ByteArray(0))
        if (entry.isDir) throw VaultException("Workspace metadata is a folder. Your files have been kept.")
        val bytes = saf.read(entry.doc)
        try {
            val root = strictJsonObject(decode(bytes, MANIFEST))
            val workspace = root.getJSONObject("workspace")
            if ((workspace.opt("version") as? Number)?.toDouble() != 1.0) {
                throw VaultException("This workspace version is not supported. Your files have been kept.")
            }
            val nodes = workspace.getJSONObject("nodes")
            val paths = root.getJSONObject("paths")
            if (nodes.length() != paths.length()) throw JSONException("Mismatched paths")
            val used = HashSet<String>()
            val mapping = LinkedHashMap<String, String>()
            for (id in paths.keys()) {
                val path = paths.opt(id) as? String ?: throw JSONException("Invalid path type")
                visiblePath(path)
                val node = nodes.getJSONObject(id)
                val type = node.opt("type") as? String ?: throw JSONException("Invalid node type")
                if (id.isEmpty() || node.opt("id") != id || type !in setOf("note", "folder") || !used.add(path.lowercase()) ||
                    (type == "note" && !path.lowercase().endsWith(".md"))) throw JSONException("Invalid paths")
                mapping[id] = path
            }
            return Manifest(workspace, mapping, bytes)
        } catch (_: JSONException) {
            throw VaultException("Workspace metadata could not be read. Your files have been kept.")
        }
    }

    private fun scan(): TreeMap<String, Entry> {
        val result = TreeMap<String, Entry>()
        val used = HashSet<String>()
        var total = 0L
        fun walk(doc: String, prefix: String) {
            for (entry in saf.list(doc)) {
                if (entry.name.startsWith(".") || entry.name == "node_modules") continue
                // Root `attachments/` holds note images; desktop hides it from the notes tree too.
                if (prefix.isEmpty() && entry.isDir && entry.name == ATTACHMENTS) continue
                val key = prefix + entry.name
                if (entry.isDir || entry.name.lowercase().endsWith(".md")) {
                    visiblePath(key)
                    if (!used.add(key.lowercase())) throw VaultException("Two workspace files differ only by letter case. Rename one so every device can read this folder.")
                }
                if (entry.isDir) {
                    result[key] = entry
                    walk(entry.doc, "$key/")
                } else if (entry.name.lowercase().endsWith(".md")) {
                    if (entry.size > MAX_NOTE) throw VaultException("A note is larger than 10 MB. Move it outside the workspace to open this folder.")
                    total += entry.size
                    if (total > MAX_TOTAL) throw VaultException("Choose a workspace with less than 100 MB of Markdown content.")
                    result[key] = entry
                }
                if (result.size > 10_000) throw VaultException("Choose a workspace with fewer than 10,000 notes and folders.")
            }
        }
        walk(saf.rootDoc, "")
        return result
    }

    private fun metadataRevision(disk: Map<String, Entry>, metadata: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256")
        for ((path, entry) in disk) {
            hash.update(path.toByteArray())
            hash.update(byteArrayOf(0, if (entry.isDir) 1 else 0))
            hash.update("${entry.size}:${entry.modified}".toByteArray())
            hash.update(0)
        }
        hash.update(metadata)
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    private fun revisionOf(contents: Map<String, String?>, metadata: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256")
        fun length(size: Int) = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(size.toLong()).array()
        for ((path, content) in contents) {
            val name = path.toByteArray()
            hash.update(length(name.size))
            hash.update(name)
            hash.update(if (content == null) 0.toByte() else 1.toByte())
            if (content != null) {
                val bytes = content.toByteArray()
                hash.update(length(bytes.size))
                hash.update(bytes)
            }
        }
        hash.update(metadata)
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    private fun snapshot(
        disk: TreeMap<String, Entry> = scan(),
        manifest: Manifest = readManifest(),
        cache: Map<String, CachedNote> = emptyMap(),
    ): Snapshot {
        val read = readNotes(disk.filter { (path, entry) -> !entry.isDir && cache[path]?.matches(entry) != true }.toList())
        val contents = TreeMap<String, String?>()
        val encoded = HashMap<String, ByteArray>()
        var total = 0L
        for ((path, entry) in disk) {
            if (entry.isDir) contents[path] = null else {
                val bytes = read[path]
                total += bytes?.size?.toLong() ?: entry.size
                if (total > MAX_TOTAL) throw VaultException("Choose a workspace with less than 100 MB of Markdown content.")
                contents[path] = if (bytes != null) decode(bytes, path) else cache.getValue(path).text
                if (bytes != null && byteOrderMark(bytes) != null) encoded[path] = bytes
            }
        }
        return Snapshot(disk, contents, aligned(manifest, disk), encoded)
    }

    /** Paths are unique ignoring letter case, so a case-only rename made elsewhere, or interrupted here, still matches its note ID. */
    private fun aligned(manifest: Manifest, disk: Map<String, Entry>): Manifest {
        if (manifest.paths.values.all { it in disk }) return manifest
        val spelling = disk.keys.associateBy { it.lowercase() }
        return Manifest(manifest.workspace, manifest.paths.mapValues { (_, path) -> if (path in disk) path else spelling[path.lowercase()] ?: path }, manifest.bytes)
    }

    /** The last verified folder contents, so text-only saves can update the revision without rereading every note. */
    private var known: Snapshot? = null

    private fun remember(snapshot: Snapshot, revision: String) {
        pollingMetadata = metadataRevision(snapshot.disk, snapshot.manifest.bytes)
        pollingRevision = revision
        lastFullCheck = System.nanoTime()
        known = snapshot
    }

    /** The folder holding notes of [parentId] as a `/`-terminated path, or "" at the root; it must have been saved. */
    private fun folderPath(parentId: String?): String {
        if (parentId == null) return ""
        val path = known?.manifest?.paths?.get(parentId) ?: throw VaultException("Save this note before adding images.")
        return "$path/"
    }

    /** Saves image bytes as `attachments/image-<time>.<ext>` and returns its link relative to the note's folder. */
    fun saveImage(parentId: String?, bytes: ByteArray, extension: String): String {
        if (bytes.size > MAX_IMAGE) throw VaultException("Images must be smaller than 20 MB.")
        val folder = folderPath(parentId)
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
        val taken = saf.resolve(ATTACHMENTS)?.takeIf { it.isDir }?.let { dir -> saf.list(dir.doc).map { it.name.lowercase() }.toSet() }.orEmpty()
        var name = "image-$stamp.$extension"
        var index = 2
        while (name.lowercase() in taken) name = "image-$stamp-${index++}.$extension"
        saf.writeAtomic("$ATTACHMENTS/$name", bytes, mustBeAbsent = true)
        return "../".repeat(folder.count { it == '/' }) + "$ATTACHMENTS/$name"
    }

    /** Reads an image linked from a note in [parentId]; links may not leave the workspace or enter hidden folders. */
    fun readImage(parentId: String?, link: String): ByteArray {
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(link) || link.startsWith("/")) throw VaultException("Only images inside the workspace can be shown.")
        val segments = folderPath(parentId).split('/').filter { it.isNotEmpty() }.toMutableList()
        for (segment in android.net.Uri.decode(link.substringBefore('#').substringBefore('?')).split('/')) when (segment) {
            "", "." -> Unit
            ".." -> if (segments.isEmpty()) throw VaultException("This image is outside the workspace.") else segments.removeAt(segments.lastIndex)
            else -> segments += segment
        }
        if (segments.isEmpty() || segments.any { it.startsWith('.') }) throw VaultException("This image is outside the workspace.")
        val entry = saf.resolve(segments.joinToString("/"))?.takeIf { !it.isDir } ?: throw VaultException("Image not found. It may still be syncing.")
        return saf.read(entry.doc, MAX_IMAGE)
    }

    fun revision(force: Boolean = false): String {
        val disk = scan()
        val manifest = readManifest()
        val hint = metadataRevision(disk, manifest.bytes)
        if (!force && hint == pollingMetadata && System.nanoTime() - lastFullCheck < AUDIT_INTERVAL_NS) {
            pollingRevision?.let { return it }
        }
        val current = snapshot(disk, manifest)
        val value = revisionOf(current.contents, manifest.bytes)
        remember(current, value)
        return value
    }

    private fun byteOrderMark(bytes: ByteArray): Pair<Int, java.nio.charset.Charset>? {
        fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it] == mark[it].toByte() }
        return when {
            starts(0xEF, 0xBB, 0xBF) -> 3 to Charsets.UTF_8
            starts(0xFF, 0xFE) -> 2 to Charsets.UTF_16LE
            starts(0xFE, 0xFF) -> 2 to Charsets.UTF_16BE
            else -> null
        }
    }

    /**
     * Text from UTF-8 (optionally with a BOM) or BOM-marked UTF-16, which Windows tools often write. Unchanged notes keep
     * their original bytes; edited notes are saved as UTF-8 without a BOM, as on desktop.
     */
    private fun decode(bytes: ByteArray, path: String): String = try {
        val (skip, charset) = byteOrderMark(bytes) ?: (0 to Charsets.UTF_8)
        charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, skip, bytes.size - skip)).toString()
    } catch (_: CharacterCodingException) {
        throw VaultException("“$path” is not UTF-8 or UTF-16 text. Convert it or move it outside the workspace. Your files have been kept.")
    }

    private fun ordered(previous: JSONArray?, current: List<String>): List<String> {
        val wanted = current.toHashSet()
        val result = LinkedHashSet<String>()
        if (previous != null) for (index in 0 until previous.length()) previous.optString(index).takeIf { it in wanted }?.let(result::add)
        result.addAll(current)
        return result.toList()
    }

    private fun JSONObject?.time(key: String): Long? = this?.optLong(key, 0L)?.takeIf { it > 0 }

    private fun sameJson(actual: Any?, expected: Any?): Boolean = when (expected) {
        is JSONObject -> actual is JSONObject && actual.length() == expected.length() &&
            expected.keys().asSequence().all { sameJson(actual.opt(it), expected.opt(it)) }
        is JSONArray -> actual is JSONArray && actual.length() == expected.length() &&
            (0 until expected.length()).all { sameJson(actual.opt(it), expected.opt(it)) }
        is Number -> actual is Number && actual.toString().toBigDecimal().compareTo(expected.toString().toBigDecimal()) == 0
        else -> actual == expected
    }

    private fun metadataBytes(workspace: Workspace, paths: Map<String, String>, previous: Manifest? = null): ByteArray {
        val nodes = JSONObject()
        for (node in workspace.nodes.values) {
            val json = JSONObject()
                .put("id", node.id)
                .put("name", node.name)
                .put("parentId", node.parentId ?: JSONObject.NULL)
                .put("createdAt", node.createdAt)
                .put("updatedAt", node.updatedAt)
            when (node) {
                is Note -> json.put("type", "note")
                is Folder -> json.put("type", "folder").put("children", JSONArray(node.children))
            }
            nodes.put(node.id, json)
        }
        val metadata = JSONObject()
            .put("version", 1)
            .put("nodes", nodes)
            .put("rootIds", JSONArray(workspace.rootIds))
            .put("settings", workspace.settings.toJson())
            .put("openTabs", JSONArray(workspace.openTabs))
            .put("activeNoteId", workspace.activeNoteId ?: JSONObject.NULL)
            .put("collapsedFolders", JSONArray(workspace.collapsedFolders))
        if (previous != null && previous.workspace.length() > 0) keepPublishedView(metadata, previous.workspace, workspace)
        val result = JSONObject().put("workspace", metadata).put("paths", JSONObject(paths))
        if (previous != null && previous.bytes.isNotEmpty() && sameJson(result, JSONObject(decode(previous.bytes, MANIFEST)))) {
            return previous.bytes
        }
        return result.toString(2).toByteArray()
    }

    /**
     * Open tabs, the active note, collapsed folders and edit times stay as already published. Each device keeps its own
     * view state, so routine edits leave the shared manifest unchanged instead of making synced devices overwrite it.
     */
    private fun keepPublishedView(metadata: JSONObject, previous: JSONObject, workspace: Workspace) {
        fun ids(list: JSONArray, keep: (Node?) -> Boolean) =
            (0 until list.length()).mapNotNull { list.opt(it) as? String }.filter { keep(workspace.nodes[it]) }
        // A workspace without published tabs or folder state takes this device's as its starting point.
        val tabs = previous.optJSONArray("openTabs")?.let { list -> ids(list) { it is Note } }.orEmpty()
        if (tabs.isNotEmpty()) {
            val active = previous.opt("activeNoteId") as? String
            metadata.put("openTabs", JSONArray(tabs)).put("activeNoteId", active?.takeIf { it in tabs } ?: tabs.first())
        }
        previous.optJSONArray("collapsedFolders")?.let { list -> metadata.put("collapsedFolders", JSONArray(ids(list) { it is Folder })) }
        val published = previous.optJSONObject("nodes") ?: return
        val nodes = metadata.getJSONObject("nodes")
        for (id in nodes.keys()) {
            val old = published.optJSONObject(id) ?: continue
            for (key in listOf("createdAt", "updatedAt")) (old.opt(key) as? Number)?.let { nodes.getJSONObject(id).put(key, it.toLong()) }
        }
    }

    /** What every synced device must agree on: the note tree, without view state, edit times or note text. */
    private fun structure(workspace: Workspace): Map<String, Any?> = mapOf(
        "nodes" to workspace.nodes.mapValues { (_, node) ->
            listOf(node.name, if (node is Note) "note" else "folder", node.parentId, (node as? Folder)?.children)
        },
        "rootIds" to workspace.rootIds,
    )

    private fun structure(metadata: JSONObject): Map<String, Any?> {
        fun JSONArray.strings() = List(length()) { getString(it) }
        val nodes = metadata.optJSONObject("nodes") ?: JSONObject()
        return mapOf(
            "nodes" to nodes.keys().asSequence().associateWith { id ->
                val node = nodes.getJSONObject(id)
                listOf(node.optString("name"), node.optString("type"), node.opt("parentId") as? String, node.optJSONArray("children")?.strings())
            },
            "rootIds" to metadata.optJSONArray("rootIds")?.strings(),
        )
    }

    /**
     * Content edits keep one recoverable copy per note every ten minutes; a copy per autosave filled `.noter/trash`
     * with folders that Syncthing had to send to every device. Renames and deletions always keep a copy.
     */
    private fun backupIsRecent(path: String): Boolean = synchronized(recentBackups) {
        recentBackups["${saf.rootDoc}/$path"]?.let { System.nanoTime() - it < BACKUP_INTERVAL_NS } == true
    }

    private fun rememberBackup(path: String) = synchronized(recentBackups) { recentBackups["${saf.rootDoc}/$path"] = System.nanoTime() }

    /** Removes note copies in `.noter/trash` and `.noter/recovery` made more than 30 days ago; Finance copies are single files and stay. */
    fun pruneBackups() {
        val limit = System.currentTimeMillis() - BACKUP_RETENTION_MS
        for (folder in listOf(".noter/trash", ".noter/recovery")) {
            val entry = saf.resolve(folder)?.takeIf { it.isDir } ?: continue
            for (copy in saf.list(entry.doc)) {
                val created = BACKUP_NAME.matchEntire(copy.name)?.groupValues?.get(1)?.toLongOrNull() ?: continue
                // A copy that cannot be removed now is removed the next time the workspace opens.
                if (copy.isDir && created < limit) runCatching { saf.delete(copy.doc) }
            }
        }
    }

    /** A note name without the number that keeps names unique, so a restored "Note 2" matches "Note". */
    private fun plainName(path: String) = path.substringAfterLast('/').lowercase().removeSuffix(".md").trimEnd { it in "0123456789 ()" }

    /**
     * Deleted notes that `.noter/trash` still holds, newest first, for the saved [workspace]. Trash also keeps copies of
     * edited, renamed and moved notes, which are left out. Folders without a deletion list come from older app versions:
     * there a copy counts as deleted if it is the newest one for its path, nothing uses that path now, and no current
     * note has the same text.
     */
    fun deletedNotes(workspace: Workspace): List<DeletedNote> {
        val trash = saf.resolve(".noter/trash")?.takeIf { it.isDir } ?: return emptyList()
        val copies = saf.list(trash.doc).filter { it.isDir }
            .mapNotNull { copy -> BACKUP_NAME.matchEntire(copy.name)?.groupValues?.get(1)?.toLongOrNull()?.let { it to copy } }
            .sortedWith(compareByDescending<Pair<Long, Entry>> { it.first }.thenByDescending { it.second.name })
        val current = readManifest().paths
        val used = current.values.mapTo(HashSet()) { it.lowercase() }
        val texts = workspace.nodes.values.filterIsInstance<Note>().groupBy({ it.markdown }, { plainName(current[it.id] ?: it.name) })
        val seen = HashSet<String>()
        val listed = HashSet<Pair<String, String>>()
        val result = ArrayList<DeletedNote>()
        var size = 0L
        for ((deletedAt, copy) in copies) {
            val found = TreeMap<String, Entry>()
            var list: Entry? = null
            fun walk(doc: String, prefix: String) {
                for (entry in saf.list(doc)) {
                    if (entry.isDir) walk(entry.doc, "$prefix${entry.name}/")
                    else if (entry.name.lowercase().endsWith(".md")) found[prefix + entry.name] = entry
                    else if (prefix.isEmpty() && entry.name == DELETED_LIST) list = entry
                }
            }
            walk(copy.doc, "")
            val names = list?.let { runCatching { JSONObject(decode(saf.read(it.doc), DELETED_LIST)) }.getOrNull() }
            for ((path, entry) in found) {
                val newest = seen.add(path.lowercase())
                if (if (names != null) !names.has(path) else !newest || path.lowercase() in used) continue
                val text = runCatching { decode(saf.read(entry.doc, MAX_NOTE), path) }.getOrNull() ?: continue
                val present = texts[text]?.let { names == null || plainName(path) in it } == true
                if (present || !listed.add(path.lowercase() to text)) continue
                size += entry.size
                // shortcut: the list holds at most 100 MB of the newest notes, load text on restore if that is too little.
                if (size > MAX_TOTAL) return result
                val parent = path.substringBeforeLast('/', "")
                result += DeletedNote(
                    path, names?.optString(path)?.takeIf { it.isNotEmpty() } ?: path.substringAfterLast('/').dropLast(3),
                    current.entries.firstOrNull { (id, folder) -> folder.equals(parent, ignoreCase = true) && workspace.nodes[id] is Folder }?.key,
                    deletedAt, text,
                )
            }
        }
        return result
    }

    /** Loads the workspace and drops the [accepted] missing files from its metadata; other missing files still stop loading. */
    fun load(accepted: Collection<String> = emptyList()): Loaded {
        val cache = readCache()
        val initial = snapshot(cache = cache)
        val disk = initial.disk
        val previous = initial.manifest
        val before = revisionOf(initial.contents, previous.bytes)
        val present = disk.keys.mapTo(HashSet()) { it.lowercase() }
        val missing = previous.paths.values.filter { it.lowercase() !in present }.sorted()
        if (missing.any { it !in accepted }) throw MissingFilesException(missing)
        for ((id, path) in previous.paths) {
            if (path in missing) continue
            val entry = disk[path]
            val folder = previous.workspace.getJSONObject("nodes").getJSONObject(id).getString("type") == "folder"
            if (entry == null || entry.isDir != folder) {
                throw SyncConflictException("Workspace files are still arriving or a referenced path changed. Wait for synchronization to finish and reload. Your metadata and files have been kept.")
            }
        }
        val reverse = previous.paths.entries.associate { it.value to it.key }
        val ids = HashSet<String>()
        val pathToId = LinkedHashMap<String, String>()
        for (path in disk.keys) {
            var id = reverse[path] ?: WorkspaceOps.newId()
            if (!ids.add(id)) {
                id = WorkspaceOps.newId()
                ids.add(id)
            }
            pathToId[path] = id
        }
        val now = System.currentTimeMillis()
        val originals = previous.workspace.optJSONObject("nodes") ?: JSONObject()
        val childIds = HashMap<String, MutableList<String>>()
        for ((path, id) in pathToId) childIds.getOrPut(path.substringBeforeLast('/', "")) { mutableListOf() }.add(id)
        val nodes = LinkedHashMap<String, Node>()
        for ((path, entry) in disk) {
            val id = pathToId.getValue(path)
            val original = originals.optJSONObject(id)
            val created = original.time("createdAt") ?: now
            val updated = original.time("updatedAt") ?: now
            val parent = path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let { pathToId[it] }
            val name = path.substringAfterLast('/')
            nodes[id] = if (entry.isDir) {
                Folder(id, name, parent, created, updated, ordered(original?.optJSONArray("children"), childIds[path].orEmpty()))
            } else {
                val markdown = checkNotNull(initial.contents[path])
                Note(id, name.dropLast(3), parent, created, updated, markdown)
            }
        }
        val roots = ordered(previous.workspace.optJSONArray("rootIds"), childIds[""].orEmpty())
        val firstNote = nodes.values.firstOrNull { it is Note }?.id
        val savedTabs = previous.workspace.optJSONArray("openTabs")
        val tabs = (if (savedTabs != null) List(savedTabs.length()) { savedTabs.optString(it) } else listOfNotNull(firstNote))
            .distinct().filter { nodes[it] is Note }
        val savedActive = previous.workspace.optString("activeNoteId", "")
        val savedCollapsed = previous.workspace.optJSONArray("collapsedFolders")
        val workspace = Workspace(
            nodes = nodes,
            rootIds = roots,
            openTabs = tabs,
            activeNoteId = savedActive.takeIf { it in tabs } ?: tabs.firstOrNull(),
            collapsedFolders = (if (savedCollapsed != null) List(savedCollapsed.length()) { savedCollapsed.optString(it) } else emptyList())
                .filter { nodes[it] is Folder },
            settings = normalizeSettings(previous.workspace.optJSONObject("settings")),
        )
        val stable = pathToId.entries.associate { it.value to it.key }
        val bytes = metadataBytes(workspace, stable, previous)
        val changed = "Files changed while opening the folder. Wait for synchronization and reload."
        if (bytes.contentEquals(previous.bytes)) {
            // Nothing to publish. Each SAF read is slow, so a listing (sizes and times) confirms nothing changed while
            // reading instead of rereading every note twice; saves still verify the files they replace.
            if (metadataRevision(scan(), readManifest().bytes) != metadataRevision(disk, previous.bytes)) throw SyncConflictException(changed)
            remember(initial, before)
            writeCache(initial, cache)
            return Loaded(workspace, before)
        }
        if (revision(true) != before) throw SyncConflictException(changed)
        saf.writeAtomic(MANIFEST, bytes, previous.bytes.takeIf { it.isNotEmpty() }, previous.bytes.isEmpty())
        val expected = revisionOf(initial.contents, bytes)
        val verified = snapshot()
        val actual = revisionOf(verified.contents, verified.manifest.bytes)
        if (actual != expected) throw SyncConflictException(changed)
        remember(verified, actual)
        writeCache(verified, cache)
        return Loaded(workspace, actual)
    }

    private fun filename(raw: String): String {
        val replaced = raw.map { if (it.isISOControl() || it in "/\\<>:\"|?*") '_' else it }.joinToString("")
        val trimmed = replaced.trim().trimEnd('.', ' ')
        val name = if (trimmed.isEmpty() || trimmed.startsWith(".")) "Untitled" else trimmed
        val upper = name.substringBefore('.').uppercase()
        val reserved = upper in setOf("CON", "PRN", "AUX", "NUL") ||
            (upper.length == 4 && (upper.startsWith("COM") || upper.startsWith("LPT")) && upper.last() in '0'..'9')
        return if (reserved) "_$name" else name
    }

    private fun plan(
        workspace: Workspace, ids: List<String>, parent: String,
        paths: MutableMap<String, String>, used: MutableSet<String>, previous: Manifest,
    ) {
        val previousNodes = previous.workspace.optJSONObject("nodes")
        for (id in ids) {
            val node = workspace.nodes[id] ?: throw VaultException("Invalid workspace hierarchy.")
            if (paths.containsKey(id)) throw VaultException("Invalid workspace hierarchy.")
            val stem = filename(node.name)
            val suffix = if (node is Note) ".md" else ""
            val type = if (node is Note) "note" else "folder"
            val before = previousNodes?.optJSONObject(id)
            val basename = previous.paths[id]
                ?.takeIf { before?.optString("name") == node.name && before?.optString("type") == type }
                ?.substringAfterLast('/') ?: "$stem$suffix"
            var candidate = "$parent$basename"
            var index = 2
            while (candidate.lowercase() in used) {
                candidate = "$parent$stem ($index)$suffix"
                index++
            }
            used.add(candidate.lowercase())
            paths[id] = candidate
            if (node is Folder) plan(workspace, node.children, "$candidate/", paths, used, previous)
        }
    }

    /** Writes only new destinations, leaving incoming notes and the shared manifest intact. */
    fun preserveEdits(workspace: Workspace, base: Workspace): PreservedEdits {
        fun plannedPaths(value: Workspace): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            plan(value, value.rootIds, "", result, HashSet(), Manifest(JSONObject(), emptyMap(), ByteArray(0)))
            if (result.size != value.nodes.size) throw VaultException("Invalid workspace hierarchy.")
            return result
        }
        val paths = plannedPaths(workspace)
        val basePaths = plannedPaths(base)
        val changed = workspace.nodes.values.filterIsInstance<Note>().filter { note ->
            paths[note.id] != basePaths[note.id] || note.markdown != (base.nodes[note.id] as? Note)?.markdown
        }
        if (workspace.nodes.values.filterIsInstance<Note>().any { it.markdown.toByteArray().size > MAX_NOTE }) {
            throw VaultException("Keep each note below 10 MB.")
        }
        val snapshotJson = JSONObject(String(metadataBytes(workspace, paths), Charsets.UTF_8)).getJSONObject("workspace")
        for (note in workspace.nodes.values.filterIsInstance<Note>()) snapshotJson.getJSONObject("nodes").getJSONObject(note.id).put("markdown", note.markdown)
        val bytes = snapshotJson.toString(2).toByteArray()
        if (bytes.size > MAX_TOTAL) throw VaultException("The recovery backup is larger than 100 MB. Your edits are still in memory.")
        val token = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val snapshot = ".noter/recovery/$token/workspace.json"
        fun writeVerified(path: String, content: ByteArray) {
            if (saf.resolve(path) != null) throw VaultException("A recovery destination already exists. Your edits are still in memory.")
            saf.writeAtomic(path, content, mustBeAbsent = true)
            if (!saf.read(saf.resolve(path)?.doc ?: throw VaultException("A recovery file is missing.")).contentEquals(content)) {
                throw VaultException("A recovery file could not be verified. Your edits are still in memory.")
            }
        }
        writeVerified(snapshot, bytes)
        val folder = if (changed.isEmpty()) null else "Recovered edits $token"
        if (folder != null) for (note in changed) writeVerified("$folder/${paths.getValue(note.id)}", note.markdown.toByteArray())
        return PreservedEdits(snapshot, folder, changed.size)
    }

    /**
     * Saves the edits made since [base], the workspace this device last loaded or saved. If synced files changed
     * meanwhile, notes this device did not edit keep their incoming text, and each note it did edit is written only if
     * it is still unchanged since [base]. The result then differs from the disk revision, so the device loads the
     * incoming changes once it is idle.
     */
    fun save(workspace: Workspace, expected: String, base: Workspace? = null): String {
        if (base == null) return saveExact(workspace, expected)
        if (structure(workspace) == structure(base)) return saveText(workspace, base, expected)
        val initial = snapshot()
        val previous = initial.manifest
        val current = revisionOf(initial.contents, previous.bytes)
        if (current == expected) return saveExact(workspace, expected)
        // New, renamed, moved or deleted notes need the tree this device last saw.
        if (structure(previous.workspace) != structure(base)) {
            throw SyncConflictException("Notes were added, renamed or moved on another device. Reload before saving these changes; your edits are still here.")
        }
        val merged = LinkedHashMap(workspace.nodes)
        for ((id, path) in previous.paths) {
            val note = merged[id] as? Note ?: continue
            val before = (base.nodes[id] as? Note)?.markdown
            val incoming = initial.contents[path]
            if (note.markdown != before) {
                if (incoming != before) throw conflict(note)
            } else if (incoming != null) merged[id] = note.copy(markdown = incoming)
        }
        return saveExact(workspace.copy(nodes = merged), current) + ":merged"
    }

    private fun conflict(note: Note) = SyncConflictException(
        "“${note.name}” also changed on another device. Reload to keep both versions; your edits are still here.",
    )

    /**
     * Writes only the edited notes (and settings) where they now live. Each SAF call is slow, so typing must not reread
     * the whole folder. A note is replaced only if it still matches [base]; changes from other devices load on reload.
     */
    private fun saveText(workspace: Workspace, base: Workspace, expected: String): String {
        val manifest = readManifest()
        val published = manifest.workspace.optJSONObject("nodes")
        val writes = TreeMap<String, String>()
        val current = HashMap<String, ByteArray>()
        for (note in workspace.nodes.values.filterIsInstance<Note>()) {
            val before = (base.nodes[note.id] as? Note)?.markdown
            if (note.markdown == before) continue
            if (note.markdown.toByteArray().size > MAX_NOTE) throw VaultException("Keep each note below 10 MB.")
            val path = manifest.paths[note.id]?.takeIf { published?.optJSONObject(note.id)?.optString("type") == "note" } ?: throw conflict(note)
            val entry = saf.resolve(path)?.takeIf { !it.isDir } ?: throw conflict(note)
            val bytes = saf.read(entry.doc, MAX_NOTE)
            if (decode(bytes, path) != before) throw conflict(note)
            writes[path] = note.markdown
            current[path] = bytes
        }
        val trash = ".noter/trash/${System.currentTimeMillis()}-${UUID.randomUUID()}"
        for ((path, text) in writes) {
            val old = current.getValue(path)
            if (!backupIsRecent(path)) {
                saf.writeAtomic("$trash/$path", old, mustBeAbsent = true)
                rememberBackup(path)
            }
            saf.writeAtomic(path, text.toByteArray(), old)
        }
        var publishedBytes = manifest.bytes
        if (workspace.settings != base.settings && manifest.bytes.isNotEmpty()) {
            val root = JSONObject(decode(manifest.bytes, MANIFEST))
            root.getJSONObject("workspace").put("settings", workspace.settings.toJson())
            publishedBytes = root.toString(2).toByteArray()
            saf.writeAtomic(MANIFEST, publishedBytes, manifest.bytes)
        }
        return acknowledge(writes, publishedBytes, expected)
    }

    /**
     * The revision after this device's own writes. If the last verified snapshot is the state this device last loaded
     * or saved ([expected]) and a listing shows nothing else changed since, it is the folder's revision. Otherwise
     * other devices' changes are still to be loaded, so the result differs and the next poll reloads them.
     */
    private fun acknowledge(writes: Map<String, String>, manifestBytes: ByteArray, expected: String): String {
        val previous = known?.takeIf { pollingRevision == expected } ?: return revision(true) + ":merged"
        val contents = TreeMap(previous.contents).apply { putAll(writes) }
        val result = revisionOf(contents, manifestBytes)
        val disk = scan()
        val expected = TreeMap(previous.disk)
        for (path in writes.keys) disk[path]?.let { expected[path] = it }
        val same = disk.keys == expected.keys && disk.all { (path, entry) ->
            val before = expected.getValue(path)
            before.isDir == entry.isDir && before.size == entry.size && before.modified == entry.modified
        }
        val manifest = readManifest()
        if (!same || !manifest.bytes.contentEquals(manifestBytes)) return "$result:merged"
        remember(Snapshot(disk, contents, manifest), result)
        return result
    }

    private fun saveExact(workspace: Workspace, expected: String): String {
        val initial = snapshot()
        val disk = initial.disk
        val previous = initial.manifest
        if (revisionOf(initial.contents, previous.bytes) != expected) {
            throw SyncConflictException("Files changed outside Noter. Reload the folder before saving; your unsaved edits are still here.")
        }
        val paths = LinkedHashMap<String, String>()
        plan(workspace, workspace.rootIds, "", paths, HashSet(), previous)
        if (paths.size != workspace.nodes.size) throw VaultException("Invalid workspace hierarchy.")
        val oldPaths = previous.paths.values.toSet()
        var total = 0L
        for ((id, path) in paths) {
            // The snapshot's listing answers this; resolving each path through SAF lists every parent folder again.
            if (path in disk && path !in oldPaths) {
                throw SyncConflictException("A file already uses that name. Reload the folder before saving.")
            }
            val node = workspace.nodes.getValue(id)
            if (node is Note) {
                val size = node.markdown.toByteArray().size
                if (size > MAX_NOTE) throw VaultException("Keep each note below 10 MB.")
                total += size
                if (total > MAX_TOTAL) throw VaultException("Choose a workspace with less than 100 MB of Markdown content.")
            }
        }
        // Keep changed/deleted files in recoverable trash before moving or replacing them.
        val trash = ".noter/trash/${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val previousNodes = previous.workspace.optJSONObject("nodes")
        var deleted: JSONObject? = null
        for ((id, old) in previous.paths) {
            if (previousNodes?.optJSONObject(id)?.optString("type") != "note") continue
            val note = workspace.nodes[id] as? Note
            val text = initial.contents[old] ?: continue
            val moved = paths[id] != old || note == null
            if (!moved && (text == note?.markdown || backupIsRecent(old))) continue
            saf.writeAtomic("$trash/$old", text.toByteArray(), mustBeAbsent = true)
            if (!moved) rememberBackup(old)
            else deleted = (deleted ?: JSONObject()).apply { if (id !in paths) put(old, previousNodes.getJSONObject(id).getString("name")) }
        }
        if (revision(true) != expected) {
            throw SyncConflictException("Files changed while preparing the save. Your edits are still in memory.")
        }
        fun checkManifest(bytes: ByteArray) {
            if (!readManifest().bytes.contentEquals(bytes)) {
                throw SyncConflictException("Workspace metadata changed while saving. Your edits are still in memory.")
            }
        }
        // Only letter case changed: the entry is renamed in place, parents first, because a copy would meet its own old name.
        val caseRenames = paths.entries.mapNotNull { (id, path) -> previous.paths[id]?.takeIf { it != path && it.equals(path, ignoreCase = true) }?.let { it to path } }.toMap()
        for ((old, path) in caseRenames.entries.sortedBy { (_, path) -> path.count { it == '/' } }) {
            val name = path.substringAfterLast('/')
            if (old.substringAfterLast('/') == name) continue
            checkManifest(previous.bytes)
            saf.renameCase(path.dropLast(name.length) + old.substringAfterLast('/'), name)
        }
        fun respelled(path: String): String {
            var prefix = path
            while (true) {
                caseRenames[prefix]?.let { return it + path.substring(prefix.length) }
                if ('/' !in prefix) return path
                prefix = prefix.substringBeforeLast('/')
            }
        }
        val present = initial.disk.mapKeys { respelled(it.key) }
        val contents = initial.contents.mapKeys { respelled(it.key) }
        val encoded = initial.encoded.mapKeys { respelled(it.key) }
        val intended = TreeMap(contents)
        // Publish destinations and metadata before deleting any renamed/deleted originals.
        for ((id, relative) in paths) {
            when (val node = workspace.nodes.getValue(id)) {
                is Folder -> {
                    if (relative !in present) {
                        checkManifest(previous.bytes)
                        saf.ensureDir(relative)
                    }
                    intended[relative] = null
                }
                is Note -> {
                    val old = contents[relative]
                    if (old != node.markdown) {
                        checkManifest(previous.bytes)
                        saf.writeAtomic(relative, node.markdown.toByteArray(), encoded[relative] ?: old?.toByteArray(), relative !in present)
                    }
                    intended[relative] = node.markdown
                }
            }
        }
        val bytes = metadataBytes(workspace, paths, previous)
        saf.writeAtomic(MANIFEST, bytes, previous.bytes.takeIf { it.isNotEmpty() }, previous.bytes.isEmpty())
        val wanted = paths.values.toSet()
        for (old in previous.paths.values.map(::respelled).filter { it !in wanted }.sortedByDescending { it.length }) {
            checkManifest(bytes)
            val entry = saf.resolve(old) ?: continue
            val wasFolder = present[old]?.isDir
            if (wasFolder != entry.isDir || (!entry.isDir && decode(saf.read(entry.doc, MAX_NOTE), old) != contents[old])) {
                throw SyncConflictException("An old note changed while saving. Both versions have been kept; reload before saving again.")
            }
            // SAF deletes folders recursively, so only remove folders that are already empty.
            if (!entry.isDir || saf.list(entry.doc).isEmpty()) {
                saf.delete(entry.doc)
                intended.remove(old)
            }
        }
        val expectedResult = revisionOf(intended, bytes)
        val verified = snapshot()
        if (revisionOf(verified.contents, verified.manifest.bytes) != expectedResult) {
            throw SyncConflictException("Files changed while saving. Reload the folder before saving again; your edits are still here.")
        }
        remember(verified, expectedResult)
        // The save is complete; without the list, [deletedNotes] compares the copies with the current notes.
        deleted?.let { runCatching { saf.writeAtomic("$trash/$DELETED_LIST", it.toString(2).toByteArray(), mustBeAbsent = true) } }
        return expectedResult
    }
}
