package app.noter.ui.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.noter.finance.Finance
import app.noter.finance.TransactionPatch
import app.noter.finance.categoryCatalog
import app.noter.finance.formatDate
import app.noter.finance.updateTransactions
import app.noter.model.Settings
import app.noter.ui.FullScreenDialog
import kotlinx.coroutines.launch

/** Replaces the checked fields in every transaction of [ids], which already includes both entries of linked transfers. */
@Composable
fun BulkEditor(source: Finance, ids: Set<String>, settings: Settings, commit: suspend (Finance) -> Boolean, onDone: () -> Unit, onClose: () -> Unit) {
    val rows = remember { source.transactions.filter { it.id in ids } }
    val transfers = rows.any { it.transferId != null }
    val accounts = source.accounts.filter { it.archived != true }.map { it.name }
    var changes by remember { mutableStateOf(emptySet<String>()) }
    var date by remember { mutableStateOf(rows.first().date) }
    var account by remember { mutableStateOf(rows.first().account.takeIf { it in accounts } ?: accounts.firstOrNull().orEmpty()) }
    var category by remember { mutableStateOf(CategorySelection("", "")) }
    var payee by remember { mutableStateOf(rows.map { it.payee }.distinct().singleOrNull().orEmpty()) }
    var note by remember { mutableStateOf(rows.map { it.note }.distinct().singleOrNull().orEmpty()) }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var dateOpen by remember { mutableStateOf(false) }
    var accountOpen by remember { mutableStateOf(false) }
    val catalog = remember { categoryCatalog(source) }
    val scope = rememberCoroutineScope()

    fun submit() {
        val next = try {
            updateTransactions(source, ids, TransactionPatch(
                date = date.takeIf { "date" in changes }, account = account.takeIf { "account" in changes },
                category = category.category.takeIf { "category" in changes }, subcategory = if ("category" in changes) category.subcategory else "",
                payee = payee.trim().takeIf { "payee" in changes }, note = note.trim().takeIf { "note" in changes },
            ))
        } catch (problem: Exception) {
            error = problem.message ?: "Could not update transactions."
            return
        }
        saving = true
        error = ""
        scope.launch {
            if (commit(next)) onDone() else error = "Could not save. Keep this screen open and try again."
            saving = false
        }
    }

    @Composable
    fun field(name: String, enabled: Boolean = true, content: @Composable () -> Unit) = FieldGroup {
        Row(
            Modifier.fillMaxWidth().toggleable(value = name in changes, enabled = enabled && !saving, role = Role.Checkbox) { changes = if (it) changes + name else changes - name }
                .heightIn(min = 56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(checked = name in changes, onCheckedChange = null, enabled = enabled && !saving)
            Text("Change $name", color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (name in changes) content()
    }

    @Composable
    fun textField(label: String, value: String, onChange: (String) -> Unit) = OutlinedTextField(
        value = value, onValueChange = { onChange(it.take(2000)) }, label = { Text(label) }, enabled = !saving,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 16.dp),
    )

    FullScreenDialog(onDismissRequest = { if (!saving) onClose() }) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, enabled = !saving) { Icon(Icons.Default.Close, contentDescription = "Close bulk editor") }
                    Text("Edit ${ids.size} selected ${if (ids.size == 1) "entry" else "entries"}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Check only the fields you want to replace. Amounts stay the same." +
                            if (transfers) " Both entries of linked transfers are included, so only date, payee and note can change." else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    field("date") { PickerRow(Icons.Default.CalendarToday, "New date", formatDate(date, settings.financeDateFormat), enabled = !saving) { dateOpen = true } }
                    field("account", enabled = !transfers) { PickerRow(Icons.Default.AccountBalanceWallet, "New account", account, enabled = !saving) { accountOpen = true } }
                    field("category", enabled = !transfers) { CategoryRows(catalog, category, locked = saving) { category = it } }
                    field("payee") { textField("New payee", payee) { payee = it } }
                    field("note") { textField("New note", note) { note = it } }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = ::submit, enabled = !saving && changes.isNotEmpty(), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(if (saving) "Saving…" else "Apply changes", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
    if (dateOpen) DateDialog(date, allowClear = false, onChange = { date = it }) { dateOpen = false }
    if (accountOpen) OptionSheet("Account", accounts.map { Triple(it, it, "") }, account, { account = it }) { accountOpen = false }
}
