package app.noter.model

private val FENCE = Regex("^\\s*(?:>\\s*)*(`{3,}(?=[^`]*$)|~{3,})")
private const val SKIPPED = "\\\\.|(`+)(?!`).*?(?<!`)\\1(?!`)"
private val WIKI_LINK = Regex("$SKIPPED|\\[\\[([^\\[\\]\\n|#]+?)(#[^\\[\\]\\n|]*?)?(\\\\?\\|[^\\[\\]\\n]*)?\\]\\]")
private val RELATIVE_LINK = Regex("$SKIPPED|(\\[[^\\]\\n]*\\]\\()(<[^>\\n]+>|[^\\s)]+)")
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
    val order = java.text.Collator.getInstance()
    return nodes.values.filterIsInstance<Note>().filter { it.id != id && "[[" in it.markdown }.mapNotNull { note ->
        var found: String? = null
        rewriteLines(note.markdown) { line ->
            if (found == null && WIKI_LINK.findAll(line).any { it.groupValues[2].isNotEmpty() && resolver.find(it.groupValues[2])?.id == id }) found = line
            line
        }
        found?.let { line ->
            val context = WIKI_LINK.replace(line) { match ->
                val (_, target, _, label) = match.destructured
                if (target.isEmpty()) match.value else label.trimStart('\\', '|').ifEmpty { target }
            }.replace(LINE_MARKER, "").trim()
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

/** [after] with the links updated that reached a note in [before] and would no longer reach it after a rename or move. */
fun relink(before: Map<String, Node>, after: Map<String, Node>): Map<String, Node> {
    val old = NoteResolver(before)
    val new = NoteResolver(after)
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
        if (node !is Note || "[[" !in node.markdown) return@mapValues node
        val markdown = rewriteLines(node.markdown) { line ->
            WIKI_LINK.replace(line) { match ->
                val (_, target, heading, label) = match.destructured
                val next = if (target.isEmpty()) target else updated(target)
                if (next == target) match.value else "[[$next$heading$label]]"
            }
        }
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
 * Keeps relative links and images working after a note moves from folder [from] to folder [to].
 * Links to notes inside [moved], the folder that moved together with the note, stay as they are; other files do not move.
 */
fun rebaseLinks(markdown: String, from: List<String>, to: List<String>, moved: List<String>? = null): String = rewriteLines(markdown) { line ->
    RELATIVE_LINK.replace(line) replace@{ match ->
        val (_, start, destination) = match.destructured
        val angled = destination.startsWith('<')
        val url = if (angled) destination.drop(1).dropLast(1) else destination
        if (start.isEmpty() || FIXED_ADDRESS.containsMatchIn(url)) return@replace match.value
        val path = url.takeWhile { it != '?' && it != '#' }
        val target = from.map { if (angled) it else encodeSegment(it) }.toMutableList()
        for (segment in path.split('/')) {
            if (segment == "..") { if (target.isEmpty()) return@replace match.value; target.removeAt(target.lastIndex) } else if (segment != ".") target += segment
        }
        val names = target.map(::decodeSegment)
        if (moved != null && names.last().endsWith(".md", ignoreCase = true) && names.size > moved.size && names.subList(0, moved.size) == moved) return@replace match.value
        var shared = 0
        while (shared < to.size && shared < names.size - 1 && to[shared] == names[shared]) shared++
        val next = "../".repeat(to.size - shared) + target.drop(shared).joinToString("/") + url.substring(path.length)
        start + if (angled) "<$next>" else next
    }
}
