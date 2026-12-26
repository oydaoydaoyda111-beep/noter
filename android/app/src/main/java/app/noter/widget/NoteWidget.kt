package app.noter.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import app.noter.MainActivity
import app.noter.R
import app.noter.model.Note
import app.noter.model.Workspace
import app.noter.model.databaseBlocks
import app.noter.ui.editor.plainPreview

private const val SOURCE_LIMIT = 4000

/** Shows one note per widget from a device-private copy, so drawing never waits for the synced folder. */
class NoteWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) draw(context, manager, id)
    }

    override fun onDeleted(context: Context, ids: IntArray) {
        val edit = preferences(context).edit()
        for (id in ids) edit.remove("$id.note").remove("$id.title").remove("$id.text")
        edit.apply()
    }

    companion object {
        const val EXTRA_NOTE = "app.noter.NOTE_ID"

        private fun preferences(context: Context) = context.getSharedPreferences("widgets", 0)

        fun assign(context: Context, id: Int, note: Note) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            store(context, id, note.id, note.name, previewOf(context, note))
            draw(context, manager, id)
        }

        /** Copies the current text of every note shown on the home screen. */
        fun refresh(context: Context, workspace: Workspace) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val saved = preferences(context)
            for (id in manager.getAppWidgetIds(ComponentName(context, NoteWidget::class.java))) {
                val noteId = saved.getString("$id.note", null) ?: continue
                val note = workspace.nodes[noteId] as? Note
                val title = note?.name ?: saved.getString("$id.title", null).orEmpty()
                val text = if (note == null) context.getString(R.string.widget_missing) else previewOf(context, note)
                if (title == saved.getString("$id.title", null) && text == saved.getString("$id.text", null)) continue
                store(context, id, noteId, title, text)
                draw(context, manager, id)
            }
        }

        private fun previewOf(context: Context, note: Note): String {
            var markdown = note.markdown
            for (block in databaseBlocks(markdown).asReversed()) {
                markdown = markdown.replaceRange(block.fenceStart, block.fenceEnd, "${block.database.title}\n")
            }
            return plainPreview(markdown.take(SOURCE_LIMIT)).ifEmpty { context.getString(R.string.widget_blank_note) }
        }

        private fun store(context: Context, id: Int, noteId: String, title: String, text: String) {
            preferences(context).edit().putString("$id.note", noteId).putString("$id.title", title).putString("$id.text", text).apply()
        }

        private fun draw(context: Context, manager: AppWidgetManager, id: Int) {
            val saved = preferences(context)
            val noteId = saved.getString("$id.note", null)
            val views = RemoteViews(context.packageName, R.layout.widget_note)
            if (noteId != null) {
                views.setTextViewText(R.id.widget_title, saved.getString("$id.title", null))
                views.setTextViewText(R.id.widget_text, saved.getString("$id.text", null))
            }
            // CLEAR_TOP reuses the running activity even when a system picker covers it; a second one would hold its own unsaved state.
            val open = Intent(context, MainActivity::class.java).putExtra(EXTRA_NOTE, noteId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            views.setOnClickPendingIntent(
                android.R.id.background,
                PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
            manager.updateAppWidget(id, views)
        }
    }
}
