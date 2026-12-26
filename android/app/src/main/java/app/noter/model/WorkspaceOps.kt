package app.noter.model

import java.util.UUID

object WorkspaceOps {
    fun newId(): String = UUID.randomUUID().toString()

    private val separators = Regex("[/\\\\\\n\\r]")
    private val noteSuffix = Regex("\\.md$", RegexOption.IGNORE_CASE)

    /** The name as it will read after the file is saved and reloaded, unique in its folder. Same rules as desktop. */
    private fun nameFor(workspace: Workspace, name: String, note: Boolean, parentId: String?, ignore: String? = null): String {
        val clean = name.trim().replace(separators, " ")
        val base = (if (note) clean.replace(noteSuffix, "") else clean).trim().take(120).ifEmpty { if (note) "Untitled" else "New folder" }
        val siblings = (workspace.nodes[parentId] as? Folder)?.children ?: workspace.rootIds
        val taken = siblings.filter { it != ignore }.mapNotNullTo(HashSet()) { workspace.nodes[it]?.name?.lowercase() }
        var result = base
        var index = 2
        while (result.lowercase() in taken) result = "$base ${index++}"
        return result
    }

    private fun subtree(workspace: Workspace, id: String): Set<String> {
        val ids = LinkedHashSet<String>()
        fun collect(target: String) {
            if (ids.add(target)) (workspace.nodes[target] as? Folder)?.children?.forEach(::collect)
        }
        collect(id)
        return ids
    }

    private fun attach(workspace: Workspace, node: Node, parentId: String?): Workspace {
        val nodes = workspace.nodes + (node.id to node)
        if (parentId == null) return workspace.copy(nodes = nodes, rootIds = workspace.rootIds + node.id)
        val parent = workspace.nodes[parentId] as? Folder ?: return workspace.copy(nodes = nodes, rootIds = workspace.rootIds + node.id)
        return workspace.copy(
            nodes = nodes + (parent.id to parent.copy(children = parent.children + node.id)),
            collapsedFolders = workspace.collapsedFolders - parent.id,
        )
    }

    fun addNote(workspace: Workspace, name: String, parentId: String?): Pair<Workspace, String> {
        val now = System.currentTimeMillis()
        val id = newId()
        val parent = parentId?.takeIf { workspace.nodes[it] is Folder }
        val updated = attach(workspace, Note(id, nameFor(workspace, name, note = true, parent), parent, now, now, ""), parent)
        return open(updated, id) to id
    }

    fun addFolder(workspace: Workspace, name: String, parentId: String?): Workspace {
        val now = System.currentTimeMillis()
        val parent = parentId?.takeIf { workspace.nodes[it] is Folder }
        return attach(workspace, Folder(newId(), nameFor(workspace, name, note = false, parent), parent, now, now, emptyList()), parent)
    }

    fun rename(workspace: Workspace, id: String, name: String): Workspace {
        val node = workspace.nodes[id] ?: return workspace
        val now = System.currentTimeMillis()
        val unique = nameFor(workspace, name, node is Note, node.parentId, id)
        val renamed = when (node) {
            is Note -> node.copy(name = unique, updatedAt = now)
            is Folder -> node.copy(name = unique, updatedAt = now)
        }
        return workspace.copy(nodes = relink(workspace.nodes, workspace.nodes + (id to renamed)))
    }

    /** Folders that [id] can move into, with their paths; null is the top level. */
    fun moveTargets(workspace: Workspace, id: String): List<Pair<String?, String>> {
        val node = workspace.nodes[id] ?: return emptyList()
        val inside = subtree(workspace, id)
        val folders = workspace.nodes.values.filter { it is Folder && it.id !in inside && it.id != node.parentId }
            .map { it.id to notePath(workspace.nodes, it.id).replace("/", " / ") }.sortedBy { it.second.lowercase() }
        return (if (node.parentId == null) emptyList() else listOf(null to "Top level")) + folders
    }

    /** Moves a note or folder into another folder; null is the top level. Links to and from the moved notes keep working. */
    fun move(workspace: Workspace, id: String, parentId: String?): Workspace {
        val node = workspace.nodes[id] ?: return workspace
        val inside = subtree(workspace, id)
        if (node.parentId == parentId || (parentId != null && (workspace.nodes[parentId] !is Folder || parentId in inside))) return workspace
        val now = System.currentTimeMillis()
        val name = nameFor(workspace, node.name, node is Note, parentId)
        val nodes = LinkedHashMap(workspace.nodes)
        (nodes[node.parentId] as? Folder)?.let { nodes[it.id] = it.copy(children = it.children - id) }
        (nodes[parentId] as? Folder)?.let { nodes[it.id] = it.copy(children = it.children + id) }
        nodes[id] = when (node) {
            is Note -> node.copy(name = name, parentId = parentId, updatedAt = now)
            is Folder -> node.copy(name = name, parentId = parentId, updatedAt = now)
        }
        val moved = if (node is Folder) folderPath(workspace.nodes, id) + node.name else null
        val linked = relink(workspace.nodes, nodes).mapValues { (key, value) ->
            if (value !is Note || key !in inside) value
            else value.copy(markdown = rebaseLinks(value.markdown, folderPath(workspace.nodes, key), folderPath(nodes, key), moved))
        }
        val opened = generateSequence(parentId) { linked[it]?.parentId }.toSet()
        val roots = workspace.rootIds - id
        return workspace.copy(
            nodes = linked,
            rootIds = if (parentId == null) roots + id else roots,
            collapsedFolders = workspace.collapsedFolders.filter { it !in opened },
        )
    }

    fun edit(workspace: Workspace, id: String, markdown: String): Workspace {
        val note = workspace.nodes[id] as? Note ?: return workspace
        if (note.markdown == markdown) return workspace
        return workspace.copy(nodes = workspace.nodes + (id to note.copy(markdown = markdown, updatedAt = System.currentTimeMillis())))
    }

    fun delete(workspace: Workspace, id: String): Workspace {
        val node = workspace.nodes[id] ?: return workspace
        val removed = subtree(workspace, id)
        val nodes = (workspace.nodes - removed).toMutableMap()
        val parent = node.parentId?.let { nodes[it] as? Folder }
        if (parent != null) nodes[parent.id] = parent.copy(children = parent.children - id)
        val openTabs = workspace.openTabs.filter { it !in removed }
        val active = workspace.activeNoteId?.takeIf { it in openTabs } ?: openTabs.firstOrNull()
        return workspace.copy(
            nodes = nodes,
            rootIds = workspace.rootIds - id,
            openTabs = openTabs,
            activeNoteId = active,
            collapsedFolders = workspace.collapsedFolders.filter { it !in removed },
        )
    }

    fun open(workspace: Workspace, id: String): Workspace {
        if (workspace.nodes[id] !is Note) return workspace
        val tabs = if (id in workspace.openTabs) workspace.openTabs else workspace.openTabs + id
        return workspace.copy(openTabs = tabs, activeNoteId = id)
    }

    fun select(workspace: Workspace, id: String): Workspace =
        if (id in workspace.openTabs) workspace.copy(activeNoteId = id) else workspace

    fun close(workspace: Workspace, id: String): Workspace {
        val index = workspace.openTabs.indexOf(id)
        if (index < 0) return workspace
        val tabs = workspace.openTabs - id
        val active = if (workspace.activeNoteId == id) tabs.getOrNull(index) ?: tabs.lastOrNull() else workspace.activeNoteId
        return workspace.copy(openTabs = tabs, activeNoteId = active)
    }

    fun toggleFolder(workspace: Workspace, id: String): Workspace {
        if (workspace.nodes[id] !is Folder) return workspace
        val collapsed = if (id in workspace.collapsedFolders) workspace.collapsedFolders - id else workspace.collapsedFolders + id
        return workspace.copy(collapsedFolders = collapsed)
    }

    fun updateSettings(workspace: Workspace, change: (Settings) -> Settings): Workspace =
        workspace.copy(settings = change(workspace.settings))
}
