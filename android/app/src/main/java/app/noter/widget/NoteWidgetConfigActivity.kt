package app.noter.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.noter.MainActivity
import app.noter.model.Note
import app.noter.state.WorkspaceViewModel
import app.noter.ui.WidgetNotePicker

class NoteWidgetConfigActivity : ComponentActivity() {
    private val viewModel: WorkspaceViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_CANCELED, result)
        // The launcher must be able to start this activity, so other apps can too: accept only this app's widgets.
        if (AppWidgetManager.getInstance(this)?.getAppWidgetInfo(id)?.provider?.packageName != packageName) {
            finish()
            return
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            WidgetNotePicker(
                viewModel,
                onPick = { noteId ->
                    (viewModel.workspace.nodes[noteId] as? Note)?.let { note ->
                        NoteWidget.assign(this, id, note)
                        setResult(RESULT_OK, result)
                        finish()
                    }
                },
                onOpenApp = { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() },
                onClose = ::finish,
            )
        }
    }
}
