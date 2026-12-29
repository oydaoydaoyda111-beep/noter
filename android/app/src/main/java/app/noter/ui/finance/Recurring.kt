package app.noter.ui.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.noter.finance.CORRECTION_CATEGORY
import app.noter.finance.Due
import app.noter.finance.Finance
import app.noter.finance.REPEATS
import app.noter.finance.Recurring
import app.noter.finance.balances
import app.noter.finance.correctBalances
import app.noter.finance.money
import app.noter.finance.today
import app.noter.ui.FullScreenDialog
import app.noter.ui.MessageDialog
import app.noter.ui.NoterColors
import kotlinx.coroutines.launch

@Composable
private fun signedColor(rule: Recurring) = when (rule.kind) {
    "income" -> NoterColors.positive
    "expense" -> NoterColors.danger
    else -> MaterialTheme.colorScheme.onSurface
}

/** Recurring entries whose date has come, with one tap to add or skip each. */
@Composable
fun DueEntries(due: List<Due>, format: (Long) -> String, date: (String) -> String, enabled: Boolean, problem: String, onAdd: (List<Due>) -> Unit, onSkip: (Due) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 12.dp)) {
        val total = due.sumOf { it.dates.size }
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Due now", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            if (total > 1) TextButton(onClick = { onAdd(due) }, enabled = enabled) { Text("Add all $total") }
        }
        if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        for (item in due) {
            val rule = item.rule
            val day = date(item.dates.first())
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(rule.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                    Text("$day${if (item.dates.size > 1) " · ${item.dates.size} due" else ""} · ${rule.accounts}", maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(format(rule.signed), fontWeight = FontWeight.SemiBold, color = signedColor(rule))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = { onSkip(item) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Skip ${rule.title} on $day" }) { Text("Skip") }
                FilledTonalButton(onClick = { onAdd(listOf(Due(rule, item.dates.take(1)))) }, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Add ${rule.title} on $day" }) { Text("Add") }
            }
        }
    }
}

@Composable
private fun Frame(title: String, closeLabel: String, enabled: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    FullScreenDialog(onDismissRequest = { if (enabled) onClose() }) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, enabled = enabled) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = closeLabel) }
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                }
                content()
            }
        }
    }
}

@Composable
fun RecurringDialog(finance: Finance, format: (Long) -> String, date: (String) -> String, commit: suspend (Finance) -> Boolean, onEdit: (Recurring) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var stopping by remember { mutableStateOf<Recurring?>(null) }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    Frame("Recurring entries", "Close recurring entries", !saving, onClose) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(
                    "Noter reminds you when an entry is due, and you add it with one tap. To create one, choose Repeats when you add an expense, income or transfer.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (problem.isNotEmpty()) item { Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            val rules = finance.recurring.orEmpty().sortedBy { it.next }
            if (rules.isEmpty()) item { Text("No recurring entries yet.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(rules, key = { it.id }) { rule ->
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(16.dp)).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 4.dp)) {
                    Row(Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(rule.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f).padding(end = 12.dp))
                        Text(format(rule.signed), fontWeight = FontWeight.SemiBold, color = signedColor(rule))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${REPEATS[rule.every]} · next ${date(rule.next)}\n${rule.accounts}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        IconButton(onClick = { onEdit(rule) }, enabled = !saving) { Icon(Icons.Default.Edit, contentDescription = "Edit recurring entry ${rule.title}") }
                        IconButton(onClick = { stopping = rule }, enabled = !saving) { Icon(Icons.Default.Delete, contentDescription = "Stop recurring entry ${rule.title}") }
                    }
                }
            }
        }
    }
    stopping?.let { rule ->
        MessageDialog(
            "Stop this recurring entry?", "\"${rule.title}\" will no longer come up. Entries already added are kept.", "Stop repeating", "Cancel",
            onConfirm = {
                stopping = null; saving = true
                scope.launch {
                    problem = if (commit(finance.copy(recurring = finance.recurring?.filter { it.id != rule.id }))) "" else "Could not save. Please try again."
                    saving = false
                }
            },
            onDismiss = { stopping = null },
        )
    }
}

@Composable
fun BalanceDialog(finance: Finance, format: (Long) -> String, commit: suspend (Finance) -> Boolean, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    // The dialog compares with the balances it shows.
    val source = remember { finance }
    val recorded = remember { balances(source) }
    val typed = remember { mutableStateMapOf<String, String>() }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    fun submit() {
        try {
            val real = typed.filterValues { it.isNotBlank() }.mapValues { (account, value) ->
                try { money(value) } catch (error: Exception) { throw IllegalArgumentException("$account: ${error.message}") }
            }
            val next = correctBalances(source, real, today())
            saving = true
            scope.launch {
                if (commit(next)) onClose() else problem = "Could not save. Keep this screen open and try again."
                saving = false
            }
        } catch (error: Exception) {
            problem = error.message ?: "Could not update balances."
        }
    }
    Frame("Update balances", "Close balance update", !saving, onClose) {
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(
                        "Type what each account really holds today. Noter adds one entry in \"$CORRECTION_CATEGORY\" for every difference. Leave an account empty to keep it as it is.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(source.accounts.filter { it.archived != true }, key = { it.name }) { account ->
                    val cents = recorded[account.name] ?: 0L
                    val value = typed[account.name].orEmpty()
                    val change = if (value.isBlank()) "" else runCatching { money(value) - cents }.fold(
                        { if (it == 0L) "\nNo change" else "\nChange ${if (it > 0) "+" else ""}${format(it)}" }, { "\nCheck the amount" },
                    )
                    Row(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(16.dp)).padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(account.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                            Text("Recorded ${format(cents)}$change", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        OutlinedTextField(
                            value = value, onValueChange = { typed[account.name] = it.replace(',', '.').take(24) }, singleLine = true, enabled = !saving,
                            placeholder = { Text("0.00") }, shape = RoundedCornerShape(12.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
                            modifier = Modifier.width(136.dp).semantics { contentDescription = "Real balance of ${account.name}" },
                        )
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                Button(onClick = ::submit, enabled = !saving, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(if (saving) "Saving…" else "Update balances", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
