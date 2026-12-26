package app.noter.ui.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Category
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.noter.finance.Budget
import app.noter.finance.Finance
import app.noter.finance.MonthlyReport
import app.noter.finance.budgetProgress
import app.noter.finance.categoryCatalog
import app.noter.finance.isTransferCategory
import app.noter.finance.money
import app.noter.finance.monthlyReports
import app.noter.finance.previousBudgets
import app.noter.finance.removeBudget
import app.noter.finance.saveBudget
import app.noter.ui.FullScreenDialog
import app.noter.ui.MessageDialog
import app.noter.ui.NoterColors
import kotlinx.coroutines.launch
import java.time.YearMonth
import java.time.format.DateTimeFormatter

private fun monthName(month: String, pattern: String = "LLLL yyyy"): String = YearMonth.parse(month).format(DateTimeFormatter.ofPattern(pattern))

@Composable
private fun MonthFrame(title: String, busy: Boolean, onClose: () -> Unit, content: LazyListScope.() -> Unit) {
    FullScreenDialog(onDismissRequest = { if (!busy) onClose() }) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, enabled = !busy) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Close $title") }
                    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
            }
        }
    }
}

/** Steps through months; tapping the month opens the calendar, where any day chooses its month. */
@Composable
private fun MonthPicker(month: String, enabled: Boolean, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = YearMonth.parse(month)
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { onChange(current.minusMonths(1).toString()) }, enabled = enabled && current > YearMonth.of(1, 1)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous month")
        }
        TextButton(onClick = { open = true }, enabled = enabled, modifier = Modifier.weight(1f)) { Text(monthName(month), style = MaterialTheme.typography.titleMedium) }
        IconButton(onClick = { onChange(current.plusMonths(1).toString()) }, enabled = enabled && current < YearMonth.of(9999, 12)) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next month")
        }
    }
    if (open) DateDialog("$month-01", allowClear = false, onChange = { onChange(it.take(7)) }) { open = false }
}

@Composable
fun BudgetsDialog(finance: Finance, format: (Long) -> String, commit: suspend (Finance) -> Boolean, onClose: () -> Unit) {
    val latest by rememberUpdatedState(finance)
    val applier = remember { Applier({ latest }, commit) }
    val scope = rememberCoroutineScope()
    var month by remember { mutableStateOf(YearMonth.now().toString()) }
    var editing by remember { mutableStateOf<Budget?>(null) }
    var adding by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Budget?>(null) }
    val rows = remember(finance, month) { runCatching { budgetProgress(finance, month) } }
    val missing = remember(finance, month) { previousBudgets(finance, month) }

    MonthFrame("Budgets", applier.saving, onClose) {
        item {
            MonthPicker(month, !applier.saving) { month = it }
            Text("Monthly category expenses across all accounts. Income and transfers are excluded.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (applier.status.isNotEmpty()) Text(applier.status, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        rows.onFailure { item { Text(it.message ?: "Could not calculate budgets.", color = MaterialTheme.colorScheme.error) } }
        rows.onSuccess { budgets ->
            if (budgets.isEmpty()) item { Text("No budgets for this month. Set a category limit to track spending.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(budgets, key = { it.budget.category }) { (budget, spent) ->
                val remaining = budget.cents - spent
                val color = if (remaining < 0) NoterColors.danger else MaterialTheme.colorScheme.primary
                FieldGroup {
                    Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(budget.category, fontWeight = FontWeight.SemiBold)
                                Text("${format(spent)} spent of ${format(budget.cents)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            RowMenu(listOf(MenuAction("Edit") { editing = budget }, MenuAction("Delete", danger = true) { deleting = budget }), !applier.saving, "Actions for ${budget.category} budget")
                        }
                        LinearProgressIndicator(progress = { (spent.toFloat() / budget.cents).coerceAtMost(1f) }, color = color, modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 6.dp, end = 12.dp))
                        Text(if (remaining < 0) "${format(-remaining)} over budget" else "${format(remaining)} left", style = MaterialTheme.typography.bodySmall, color = color)
                    }
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { adding = true }, enabled = !applier.saving, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { Text("Set budget") }
                if (missing.isNotEmpty()) OutlinedButton(
                    onClick = { scope.launch { applier.apply { missing.fold(it) { next, budget -> saveBudget(next, budget) } } } },
                    enabled = !applier.saving, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
                ) { Text("Copy previous month") }
            }
        }
    }
    if (adding || editing != null) BudgetEditor(finance, editing, month, commit, onSaved = { month = it }) { adding = false; editing = null }
    deleting?.let { budget ->
        MessageDialog(
            "Delete this budget?", "Remove the ${budget.category} limit for ${monthName(budget.month)}? Transaction history is kept.", "Delete", "Cancel",
            onConfirm = { deleting = null; scope.launch { applier.apply { removeBudget(it, budget) } } }, onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun BudgetEditor(finance: Finance, previous: Budget?, initialMonth: String, commit: suspend (Finance) -> Boolean, onSaved: (String) -> Unit, onClose: () -> Unit) {
    var month by remember { mutableStateOf(previous?.month ?: initialMonth) }
    var category by remember { mutableStateOf(previous?.category.orEmpty()) }
    var amount by remember { mutableStateOf(previous?.let { java.math.BigDecimal.valueOf(it.cents, 2).toPlainString() }.orEmpty()) }
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var monthOpen by remember { mutableStateOf(false) }
    var categoryOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun submit() {
        val next = try {
            saveBudget(finance, Budget(month, category, money(amount)), previous)
        } catch (problem: Exception) {
            error = problem.message ?: "Could not save budget."
            return
        }
        saving = true
        error = ""
        scope.launch {
            if (commit(next)) { onSaved(month); onClose() } else error = "Could not save. Your budget draft is still here."
            saving = false
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text(if (previous != null) "Edit budget" else "Set monthly budget") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FieldGroup {
                    PickerRow(Icons.Default.CalendarToday, "Month", monthName(month), enabled = !saving) { monthOpen = true }
                    GroupDivider()
                    PickerRow(Icons.Default.Category, "Category", category, enabled = !saving) { categoryOpen = true }
                }
                OutlinedTextField(
                    value = amount, onValueChange = { amount = it.replace(',', '.').take(18) }, label = { Text("Monthly limit") }, singleLine = true, enabled = !saving,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
                )
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = ::submit, enabled = !saving) { Text(if (saving) "Saving…" else "Save") } },
        dismissButton = { TextButton(onClick = onClose, enabled = !saving) { Text("Cancel") } },
    )
    if (monthOpen) DateDialog("$month-01", allowClear = false, onChange = { month = it.take(7) }) { monthOpen = false }
    if (categoryOpen) {
        val names = remember(finance) { categoryCatalog(finance).map { it.name }.filter { !isTransferCategory(it) } }
        OptionSheet("Category", names.map { Triple(it, it, "") }, category, { category = it }) { categoryOpen = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportsDialog(finance: Finance, format: (Long) -> String, onShowTransactions: (month: String, account: String) -> Unit, onClose: () -> Unit) {
    var month by remember { mutableStateOf(YearMonth.now().toString()) }
    var account by remember { mutableStateOf("") }
    var income by remember { mutableStateOf(false) }
    var accountOpen by remember { mutableStateOf(false) }
    val reports = remember(finance, month, account) { runCatching { monthlyReports(finance, month, account) } }

    MonthFrame("Monthly reports", busy = false, onClose) {
        item {
            MonthPicker(month, enabled = true) { month = it }
            FieldGroup { PickerRow(Icons.Default.AccountBalanceWallet, "Account", account, placeholder = "All accounts") { accountOpen = true } }
            Text(
                "Income and expenses exclude transfers and opening balances categorized as Initial.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
            )
        }
        reports.onFailure { item { Text(it.message ?: "Could not calculate reports.", color = MaterialTheme.colorScheme.error) } }
        reports.onSuccess { periods ->
            val current = periods.last()
            val previous = periods.getOrNull(periods.size - 2)
            item {
                FieldGroup {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        for ((label, value) in listOf<Pair<String, (MonthlyReport) -> Long>>("Income" to { it.income }, "Expenses" to { it.expenses }, "Net income" to { it.net })) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(label)
                                    if (previous != null) Text("${monthName(previous.month, "LLL yyyy")}: ${format(value(previous))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Text(format(value(current)), fontWeight = FontWeight.SemiBold, color = if (label == "Expenses" || value(current) < 0) NoterColors.danger else NoterColors.positive)
                            }
                        }
                    }
                }
            }
            item {
                OutlinedButton(onClick = { onShowTransactions(month, account) }, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) { Text("View transactions") }
            }
            item {
                SectionLabel("Six-month trend")
                FieldGroup {
                    val maximum = periods.maxOf { maxOf(it.income, it.expenses) }.coerceAtLeast(1)
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { periods.forEach { TrendRow(it, maximum, format) } }
                }
            }
            item {
                SectionLabel("By category")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("Expenses" to false, "Income" to true).forEachIndexed { index, (label, value) ->
                        SegmentedButton(selected = income == value, onClick = { income = value }, shape = SegmentedButtonDefaults.itemShape(index, 2), icon = {}, label = { Text(label) })
                    }
                }
            }
            val total = if (income) current.income else current.expenses
            val categories = current.categories.map { it.category to if (income) it.income else it.expenses }.filter { it.second > 0 }
                .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.first })
            if (categories.isEmpty()) item { Text("No ${if (income) "income" else "expenses"} for this month and account.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(categories, key = { it.first }) { (category, cents) ->
                val share = cents.toDouble() / total
                Column {
                    Row {
                        Text(category.ifEmpty { "Uncategorized" }, modifier = Modifier.weight(1f))
                        Text(format(cents), fontWeight = FontWeight.SemiBold)
                        Text("%.1f%%".format(share * 100), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
                    }
                    LinearProgressIndicator(progress = { share.toFloat() }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clearAndSetSemantics {})
                }
            }
        }
    }
    if (accountOpen) OptionSheet(
        "Account", listOf(Triple("", "All accounts", "")) + finance.accounts.map { Triple(it.name, it.name, if (it.archived == true) "Archived" else "") }, account, { account = it },
    ) { accountOpen = false }
}

@Composable
private fun TrendRow(period: MonthlyReport, maximum: Long, format: (Long) -> String) {
    val description = "${monthName(period.month)}: income ${format(period.income)}, expenses ${format(period.expenses)}"
    Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description }, verticalAlignment = Alignment.CenterVertically) {
        Text(monthName(period.month, "LLL yy"), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(64.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            @Composable
            fun bar(cents: Long, color: Color) = Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (cents > 0) Box(Modifier.fillMaxWidth((cents.toFloat() / maximum).coerceAtLeast(0.01f)).height(8.dp).background(color, RoundedCornerShape(4.dp)))
                }
                Text(format(cents), style = MaterialTheme.typography.labelSmall, color = color, modifier = Modifier.padding(start = 8.dp))
            }
            bar(period.income, NoterColors.positive)
            bar(period.expenses, NoterColors.danger)
        }
    }
}
