package app.noter

import app.noter.model.Folder
import app.noter.model.Note
import app.noter.model.Workspace
import app.noter.model.WorkspaceOps
import app.noter.model.rebaseLinks
import app.noter.ui.editor.linkAt
import app.noter.ui.editor.readableText

/** Mirrors tests/links.test.mjs so both apps rewrite links the same way. */
internal fun checkNoteLinks() {
    val index = "See [[Deep]], [[deep#Part|label]], [[Work/Plan]], [[Missing]].\n| [[Deep\\|cell]] |\n`[[Deep]]` \\[[Deep]]\n```\n[[Deep]]\n```\n[[Deep]]"
    val base = Workspace(
        nodes = listOf(
            Folder("work", "Work", null, 1, 1, listOf("plan", "sub")), Folder("sub", "Sub", "work", 1, 1, listOf("deep")),
            Folder("home", "Home", null, 1, 1, listOf("plan2")),
            Note("plan", "Plan", "work", 1, 1, "![p](../attachments/a.png) [d](Sub/Deep.md)"),
            Note("deep", "Deep", "sub", 1, 1, "![x](../../attachments/b.png) [up](../Plan.md)"),
            Note("plan2", "Plan", "home", 1, 1, "Home plan"), Note("index", "Index", null, 1, 1, index),
        ).associateBy { it.id },
        rootIds = listOf("work", "home", "index"), openTabs = listOf("index"), activeNoteId = "index",
    )
    fun same(actual: Any?, expected: Any?) = check(actual == expected) { "Expected: $expected\nActual: $actual" }
    fun text(workspace: Workspace, id: String) = (workspace.nodes[id] as Note).markdown

    val renamed = WorkspaceOps.rename(base, "deep", "Notes")
    same(text(renamed, "index"), "See [[Notes]], [[Notes#Part|label]], [[Work/Plan]], [[Missing]].\n| [[Notes\\|cell]] |\n`[[Deep]]` \\[[Deep]]\n```\n[[Deep]]\n```\n[[Notes]]")
    check(text(WorkspaceOps.rename(renamed, "deep", "Notes [1]"), "index").startsWith("See [[Notes]]")) { "A name that links cannot contain must keep the old link" }
    val office = WorkspaceOps.rename(base, "work", "Office")
    check("[[Office/Plan]]" in text(office, "index"))
    check(text(WorkspaceOps.rename(office, "deep", "Plan"), "index").startsWith("See [[Office/Sub/Plan]]"))

    var moved = WorkspaceOps.move(base, "plan", "home")
    same(moved.nodes["plan"]?.name, "Plan 2")
    same((moved.nodes["work"] as Folder).children, listOf("sub"))
    same((moved.nodes["home"] as Folder).children, listOf("plan2", "plan"))
    check("[[Home/Plan 2]]" in text(moved, "index"))
    same(text(moved, "plan"), "![p](../attachments/a.png) [d](../Work/Sub/Deep.md)")
    moved = WorkspaceOps.move(moved, "sub", null)
    same(moved.rootIds, listOf("work", "home", "index", "sub"))
    same(text(moved, "deep"), "![x](../attachments/b.png) [up](../Home/Plan%202.md)")
    val files = base.copy(nodes = base.nodes + ("index" to (base.nodes["index"] as Note).copy(markdown = "[a](Work/Plan.md#Part) [b](<work/plan.md>) `[d](Work/Plan.md)`")) + ("plan" to (base.nodes["plan"] as Note).copy(markdown = "![near](p.png) [d](Sub/Deep.md)")))
    val retitled = WorkspaceOps.rename(files, "plan", "My plan: v2")
    same(text(retitled, "index"), "[a](Work/My%20plan_%20v2.md#Part) [b](<Work/My plan_ v2.md>) `[d](Work/Plan.md)`")
    same(text(WorkspaceOps.rename(retitled, "work", "Office"), "plan"), "![near](../Work/p.png) [d](Sub/Deep.md)")
    moved = WorkspaceOps.move(moved, "home", "sub")
    same(WorkspaceOps.move(moved, "sub", "home"), moved)
    same(WorkspaceOps.moveTargets(base, "work").map { it.second }, listOf("Home"))
    same(WorkspaceOps.moveTargets(base, "deep").map { it.second }, listOf("Top level", "Home", "Work"))

    same(rebaseLinks("[a](https://x.y) [b](#top) [c](/abs) `[d](e.md)` ![f](<my file.png>)", emptyList(), listOf("A")), "[a](https://x.y) [b](#top) [c](/abs) `[d](e.md)` ![f](<../my file.png>)")
    same(rebaseLinks("[a](b.md#h) [out](../../x.md)", listOf("One two"), emptyList()), "[a](One%20two/b.md#h) [out](../../x.md)")
    same(rebaseLinks("[in](Sub/b.md) ![pic](p.png) [out](../c.md)", listOf("A"), listOf("B", "A")) { path -> if (path == listOf("A", "Sub", "b.md")) listOf("B") + path else null }, "[in](Sub/b.md) ![pic](../../A/p.png) [out](../../c.md)")

    val names = WorkspaceOps.addNote(WorkspaceOps.addNote(base, "a/b.md", null).first, "A B", null)
    same(names.first.nodes[names.second]?.name, "A B 2")

    fun link(markdown: String, at: String) = linkAt(markdown, markdown.indexOf(at) + 1)?.let { it.target to it.note }
    same(link("x [[Work/Plan#Part|label]]", "label"), "Work/Plan#Part" to true)
    same(link("| [[Deep\\|cell]] |", "cell"), "Deep" to true)
    same(link("[site](https://x.y/a) z", "site"), "https://x.y/a" to false)
    same(link("(see https://x.y/a\\_b(c).)", "https"), "https://x.y/a_b(c)" to false)
    for ((markdown, at) in listOf("`[[Deep]]`" to "Deep", "![[Deep]]" to "Deep", "![a](https://x.y)" to "x.y", "[f](javascript:x)" to "f", "```\n[[Deep]]\n```" to "Deep", "plain" to "lain")) {
        same(link(markdown, at), null)
    }

    same(readableText("# Title\n\n- [x] **Do**ne\n1. One\n> Quote\n\n| a | b |\n| --- | --- |\n| c | d |\n\n![](attachments/x.png)\n\n---\n```js\nlet x\n```\n[[Deep|label]] [site](https://x.y)"), "Title Done One Quote a b c d let x label site")
}
