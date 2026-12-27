package app.noter.model

private val FENCE = Regex("^\\s*(?:>\\s*)*(`{3,}(?=[^`]*$)|~{3,})")
private const val SKIPPED = "\\\\.|(`+)(?!`).*?(?<!`)\\1(?!`)"
private val WIKI_LINK = Regex("$SKIPPED|\\[\\[([^\\[\\]\\n|#]+?)(#[^\\[\\]\\n|]*?)?(\\\\?\\|[^\\[\\]\\n]*)?\\]\\]")
private val RELATIVE_LINK = Regex("$SKIPPED|(\\[[^\\]\\n]*\\]\\()(<[^>\\n]+>|[^\\s)]+)")
private val FILE_LINK = Regex("$SKIPPED|(!?)\\[([^\\]\\n]+)\\]\\((<[^<>\\n]+>|(?:[^\\s()]|\\([^\\s()]*\\))+)(?:\\s+\"[^\"]*\")?\\)")
private val FIXED_ADDRESS = Regex("^(?:[a-z][a-z\\d+.-]*:|[#/\\\\?])", RegexOption.IGNORE_CASE)
private val NOTE_SUFFIX = Regex("\\.md$", RegexOption.IGNORE_CASE)

/** The names of the folders containing [id], outermost first. */
fun folderPath(nodes: Map<String, Node>, id: String): List<String> {
    val names = ArrayList<String>()
    var parent = nodes[id]?.parentId?.let(nodes::get)
    while (parent != null) {
        names.add(0, parent.name)
        parent = parent.parentId?.let(nodes::get)
    }
    return names
}

fun notePath(nodes: Map<String, Node>, id: String): String = (folderPath(nodes, id) + nodes[id]?.name.orEmpty()).joinToString("/")

/** Obsidian-style targets: a note name, or a folder path when names repeat; headings after # are ignored. Same rules as desktop. */
class NoteResolver(nodes: Map<String, Node>) {
    class Match(val id: String, val exact: Boolean)

    private val names = HashMap<String, String>()
    private val paths = HashMap<String, String>()

    init {
        for (note in nodes.values) if (note is Note) {
            names.putIfAbsent(note.name.lowercase(), note.id)
            paths.putIfAbsent(notePath(nodes, note.id).lowercase(), note.id)
        }
    }

    fun find(target: String): Match? {
        val wanted = target.substringBefore('#').trim().replace(NOTE_SUFFIX, "").lowercase()
        val exact = if ('/' in wanted) paths[wanted] else null
        return (exact ?: names[wanted.substringAfterLast('/')])?.let { Match(it, exact != null) }
    }
}

/** A note to link to: [target] goes between the brackets, [detail] says where the note is. */
class NoteMatch(val target: String, val name: String, val detail: String)

/** Notes whose name matches the text typed after `[[`, best first, then an entry that links to a note still to be created. */
fun suggestNotes(nodes: Map<String, Node>, activeId: String?, query: String): List<NoteMatch> {
    val text = query.trim()
    val notes = nodes.values.filterIsInstance<Note>()
    val counts = notes.groupingBy { it.name.lowercase() }.eachCount()
    val order = java.text.Collator.getInstance()
    val matches = notes.filter { it.id != activeId && it.name.contains(text, ignoreCase = true) }
        .sortedWith(compareBy<Note> { !it.name.startsWith(text, ignoreCase = true) }.thenComparator { a, b -> order.compare(a.name, b.name) })
        .map { note ->
            val target = if (counts.getValue(note.name.lowercase()) > 1) notePath(nodes, note.id) else note.name
            NoteMatch(target, note.name, folderPath(nodes, note.id).joinToString(" / ").ifEmpty { "Workspace" })
        }
        // Links cannot contain these characters.
        .filter { match -> match.target.none { it in "[]|#^" } }.take(8)
    val create = text.isNotEmpty() && text.none { it in "#^" } && matches.none { it.name.equals(text, ignoreCase = true) }
    return if (create) matches + NoteMatch(text, "Create “$text”", "New note when you open the link") else matches
}

/** A note with a link to the open note; [context] is the first line containing one. */
class Backlink(val id: String, val name: String, val context: String)

private val LINE_MARKER = Regex("^\\s*(?:[-*+>]|#{1,6}|\\d+\\.)\\s+(?:\\[[ xX]\\]\\s+)?")

fun backlinks(nodes: Map<String, Node>, id: String): List<Backlink> {
    val resolver = NoteResolver(nodes)
    val files = FileResolver(nodes)
    fun address(match: MatchResult) = match.groupValues[4].removeSurrounding("<", ">")
    val order = java.text.Collator.getInstance()
    return nodes.values.filterIsInstance<Note>().filter { it.id != id && ("[[" in it.markdown || "](" in it.markdown) }.mapNotNull { note ->
        var found: String? = null
        rewriteLines(note.markdown) { line ->
            if (found == null && ("[[" in line || "](" in line) && (WIKI_LINK.findAll(line).any { it.groupValues[2].isNotEmpty() && resolver.find(it.groupValues[2])?.id == id } ||
                    FILE_LINK.findAll(line).any { it.groupValues[2].isEmpty() && files.find(note.id, address(it)) == id })) found = line
            line
        }
        found?.let { line ->
            val context = WIKI_LINK.replace(line) { match ->
                val (_, target, _, label) = match.destructured
                if (target.isEmpty()) match.value else label.trimStart('\\', '|').ifEmpty { target }
            }.let { FILE_LINK.replace(it) { match -> if (match.groupValues[2].isEmpty() && noteFile(address(match)) != null) match.groupValues[3] else match.value } }
                .replace(LINE_MARKER, "").trim()
            Backlink(note.id, note.name, context)
        }
    }.sortedWith { a, b -> order.compare(a.name, b.name) }
}

/** Rewrites Markdown outside fenced code; [replace] sees one line at a time. */
private fun rewriteLines(markdown: String, replace: (String) -> String): String {
    var fence = ""
    return markdown.split('\n').joinToString("\n") { line ->
        val text = line.trimEnd()
        val marker = FENCE.find(text)?.groupValues?.get(1)
        when {
            fence.isNotEmpty() -> {
                if (marker != null && marker.startsWith(fence) && text.endsWith(marker)) fence = ""
                line
            }
            marker != null -> { fence = marker; line }
            else -> replace(line)
        }
    }
}

/** The path in a relative Markdown link to a note file, or null for any other address. */
fun noteFile(address: String): String? =
    address.takeWhile { it != '?' && it != '#' }.takeIf { !FIXED_ADDRESS.containsMatchIn(address) && NOTE_SUFFIX.containsMatchIn(it) }

/** Finds the note a relative link such as `../Work/Plan.md` in a note points to. Same rules as desktop. */
class FileResolver(private val nodes: Map<String, Node>) {
    private val files = HashMap<String, String>()

    init {
        for (note in nodes.values) if (note is Note) files[filePath(nodes, note.id).joinToString("/").lowercase()] = note.id
    }

    fun find(from: String, address: String): String? {
        val path = noteFile(address) ?: return null
        val target = filePath(nodes, from).dropLast(1).toMutableList()
        for (segment in path.split('/')) {
            if (segment == "..") { if (target.isEmpty()) return null; target.removeAt(target.lastIndex) } else if (segment != ".") target += decodeSegment(segment)
        }
        return files[target.joinToString("/").dropLast(3).lowercase()]
    }
}

/** A note's folders and name as they are on disk. shortcut: ignores the "(2)" added when two names give the same file; use the manifest paths if that matters. */
private fun filePath(nodes: Map<String, Node>, id: String): List<String> = notePath(nodes, id).split('/').map { name ->
    name.map { if (it.isISOControl() || it in "<>:\"|?*\\") '_' else it }.joinToString("").trim().trimEnd('.', ' ')
}

/** [after] with the links updated that reached a note in [before] and would no longer reach it after a rename or move. */
fun relink(before: Map<String, Node>, after: Map<String, Node>): Map<String, Node> {
    val old = NoteResolver(before)
    val new = NoteResolver(after)
    val files = before.values.filterIsInstance<Note>().associate { it.id to filePath(before, it.id) }
    val ids = files.entries.associate { (id, path) -> path.joinToString("/").lowercase() to id }
    fun locate(path: List<String>): List<String>? {
        val file = path.joinToString("/")
        if (!file.endsWith(".md", ignoreCase = true)) return null
        val id = ids[file.dropLast(3).lowercase()]?.takeIf { it in after } ?: return null
        val next = filePath(after, id)
        return next.dropLast(1) + (next.last() + file.takeLast(3))
    }
    val counts = after.values.filterIsInstance<Note>().groupingBy { it.name.lowercase() }.eachCount()
    val targets = HashMap<String, String>()
    fun updated(target: String): String = targets.getOrPut(target) {
        val from = old.find(target) ?: return@getOrPut target
        val name = after[from.id]?.name ?: return@getOrPut target
        val now = new.find(target)
        if (now?.id == from.id && (now.exact || !from.exact)) return@getOrPut target
        val link = if ('/' in target || counts.getValue(name.lowercase()) > 1) notePath(after, from.id) else name
        // Links cannot contain these characters, so the old target is kept instead of writing a broken one.
        if (link.any { it in "[]|#^" }) target else link
    }
    val time = System.currentTimeMillis()
    return after.mapValues { (_, node) ->
        if (node !is Note) return@mapValues node
        var markdown = node.markdown
        if ("[[" in markdown) markdown = rewriteLines(markdown) { line ->
            WIKI_LINK.replace(line) { match ->
                val (_, target, heading, label) = match.destructured
                val next = if (target.isEmpty()) target else updated(target)
                if (next == target) match.value else "[[$next$heading$label]]"
            }
        }
        val from = files[node.id]
        if (from != null && "](" in markdown) markdown = rebaseLinks(markdown, from.dropLast(1), filePath(after, node.id).dropLast(1), ::locate)
        if (markdown == node.markdown) node else node.copy(markdown = markdown, updatedAt = time)
    }
}

private fun encodeSegment(name: String): String = buildString {
    for (byte in name.toByteArray()) {
        val char = (byte.toInt() and 0xFF).toChar()
        if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-_.!~*'") append(char) else append("%%%02X".format(byte))
    }
}

private fun decodeSegment(segment: String): String = try {
    java.net.URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
} catch (_: IllegalArgumentException) {
    segment
}

/**
 * Keeps relative links and images working when a note's folder changes from [from] to [to], or a linked note moves.
 * [locate] gives the new path of a linked note; every other file stays where it is.
 */
fun rebaseLinks(markdown: String, from: List<String>, to: List<String>, locate: (List<String>) -> List<String>? = { null }): String = rewriteLines(markdown) { line ->
    RELATIVE_LINK.replace(line) replace@{ match ->
        val (_, start, destination) = match.destructured
        val angled = destination.startsWith('<')
        val url = if (angled) destination.drop(1).dropLast(1) else destination
        if (start.isEmpty() || FIXED_ADDRESS.containsMatchIn(url)) return@replace match.value
        val path = url.takeWhile { it != '?' && it != '#' }
        fun encode(name: String) = if (angled) name else encodeSegment(name)
        fun resolve(folder: List<String>): List<String>? {
            val target = folder.map(::encode).toMutableList()
            for (segment in path.split('/')) {
                if (segment == "..") { if (target.isEmpty()) return null; target.removeAt(target.lastIndex) } else if (segment != ".") target += segment
            }
            return target
        }
        fun key(names: List<String>) = names.joinToString("/") { decodeSegment(it) }.lowercase()
        val old = resolve(from) ?: return@replace match.value
        val target = locate(old.map(::decodeSegment))?.map(::encode) ?: old
        if (resolve(to)?.let(::key) == key(target)) return@replace match.value
        val names = target.map(::decodeSegment)
        var shared = 0
        while (shared < to.size && shared < names.size - 1 && to[shared] == names[shared]) shared++
        val next = "../".repeat(to.size - shared) + target.drop(shared).joinToString("/") + url.substring(path.length)
        start + if (angled) "<$next>" else next
    }
}
