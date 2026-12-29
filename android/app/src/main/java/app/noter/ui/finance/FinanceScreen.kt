package app.noter.ui.finance

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noter.finance.Finance
import app.noter.finance.Transaction
import app.noter.finance.addDue
import app.noter.finance.balances
import app.noter.finance.dueEntries
import app.noter.finance.formatAmount
import app.noter.finance.formatDate
import app.noter.finance.removeTransaction
import app.noter.finance.removeTransactions
import app.noter.finance.skipDue
import app.noter.finance.today
import app.noter.finance.transactionSelection
import app.noter.model.Settings
import app.noter.state.FinanceViewModel
import app.noter.ui.MessageDialog
import app.noter.ui.NoterColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.util.Locale

enum class FinanceManager { Accounts, Categories, Budgets, Reports, Planned, Recurring, Balances }

@Composable
private fun amountColor(cents: Long): Color = if (cents < 0) NoterColors.danger else NoterColors.positive

private fun dayLabel(iso: String, format: String): String {
    val date = runCatching { LocalDate.parse(iso) }.getOrNull() ?: return iso
    val today = LocalDate.now()
    return when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> "${date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault())}, ${formatDate(iso, format)}"
    }
}

@Composable
fun FinanceScreen(
    vm: FinanceViewModel,
    settings: Settings,
    setDefaultAccount: (String) -> Unit,
    manager: FinanceManager?,
    onManager: (FinanceManager?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val finance = vm.finance
    var editor by remember { mutableStateOf<EditRequest?>(null) }
    var actions by remember { mutableStateOf<Transaction?>(null) }
    var deleting by remember { mutableStateOf<Transaction?>(null) }
    var selection by remember { mutableStateOf(emptySet<String>()) }
    // A sync can remove selected entries while the list is open.
    val selected = remember(finance, selection) { finance?.transactions?.filter { it.id in selection }?.mapTo(HashSet()) { it.id }.orEmpty() }
    var bulkEditing by remember { mutableStateOf(false) }
    var bulkDeleting by remember { mutableStateOf(false) }
    var reportMonth by remember { mutableStateOf<Pair<String, String>?>(null) }
    val scope = rememberCoroutineScope()
    SideEffect { vm.dialogOpen = editor != null || manager != null || deleting != null || actions != null || (bulkEditing && selected.isNotEmpty()) || bulkDeleting }
    BackHandler(selected.isNotEmpty()) { selection = emptySet() }
    val format = { cents: Long -> formatAmount(cents, settings.financeCurrency) }

    Box(modifier.fillMaxSize()) {
        when {
            !vm.loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            vm.loadError -> Column(
                Modifier.fillMaxSize().padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(vm.status, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                Button(onClick = vm::reload) { Text("Reload Finance") }
            }
            finance == null -> Welcome(vm)
            else -> Overview(
                vm, finance, settings, format, onEntry = { editor = it }, onRow = { actions = it },
                selected = selected, onSelect = { selection = it }, onBulkEdit = { bulkEditing = true }, onBulkDelete = { bulkDeleting = true },
                reportMonth = reportMonth, onReportShown = { reportMonth = null }, onUndo = { scope.launch { vm.undoRemoval() } },
            )
        }
    }

    if (finance != null) {
        editor?.let { request -> TransactionEditor(finance, request, settings, vm::commit) { editor = null } }
        actions?.let { row ->
            RowActions(row, settings, format, onDismiss = { actions = null }) { action ->
                actions = null
                val kind = if (row.transferId != null) "transfer" else if (row.cents < 0) "expense" else "income"
                when (action) {
                    "edit" -> editor = EditRequest(kind, row)
                    "repeat" -> editor = EditRequest(kind, row, duplicate = true)
                    "delete" -> deleting = row
                    "select" -> selection = transactionSelection(finance, setOf(row.id))
                }
            }
        }
        when (manager) {
            FinanceManager.Accounts -> AccountManager(finance, format, settings.financeDefaultAccount, setDefaultAccount, vm::commit) { onManager(null) }
            FinanceManager.Categories -> CategoryManager(finance, vm::commit) { onManager(null) }
            FinanceManager.Budgets -> BudgetsDialog(finance, format, vm::commit) { onManager(null) }
            FinanceManager.Reports -> ReportsDialog(finance, format, onShowTransactions = { month, account -> reportMonth = month to account; onManager(null) }) { onManager(null) }
            FinanceManager.Planned -> PlannedExpensesDialog(finance, format, vm) { onManager(null) }
            FinanceManager.Recurring -> RecurringDialog(finance, format, { formatDate(it, settings.financeDateFormat) }, vm::commit, onEdit = { rule ->
                editor = EditRequest(rule.kind, Transaction(rule.id, rule.next, rule.cents, rule.account, rule.category, rule.subcategory, rule.payee, rule.note), rule = rule)
            }) { onManager(null) }
            FinanceManager.Balances -> BalanceDialog(finance, format, vm::commit) { onManager(null) }
            null -> {}
        }
        deleting?.let { row ->
            MessageDialog(
                if (row.transferId != null) "Delete this transfer?" else "Delete this transaction?",
                if (row.transferId != null) "Both account entries will be deleted and balances recalculated." else "The account balance will be recalculated.",
                "Delete", "Cancel",
                onConfirm = { deleting = null; scope.launch { vm.commitRemoval(removeTransaction(finance, row.id)) } },
                onDismiss = { deleting = null },
            )
        }
        if (bulkEditing && selected.isNotEmpty()) {
            BulkEditor(finance, selected, settings, vm::commit, onDone = { bulkEditing = false; selection = emptySet() }) { bulkEditing = false }
        }
        if (bulkDeleting) MessageDialog(
            "Delete ${selected.size} selected ${if (selected.size == 1) "entry" else "entries"}?",
            "Linked transfers include both account entries, even when one is outside the filter. All selected entries will be deleted and balances recalculated.",
            "Delete", "Cancel",
            onConfirm = {
                bulkDeleting = false
                if (selected.isNotEmpty()) scope.launch { if (vm.commitRemoval(removeTransactions(finance, selected))) selection = emptySet() }
            },
            onDismiss = { bulkDeleting = false },
        )
    }
}

@Composable
private fun Welcome(vm: FinanceViewModel) {
    var name by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().imePadding().padding(20.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 460.dp).verticalScroll(rememberScrollState()).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(24.dp)).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(40.dp))
            Text("Start tracking your money", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(
                "Finance from the desktop app appears here once Syncthing has synced the .noter folder. To start fresh on this device, name your first account.",
                textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(120) }, label = { Text("First account") }, singleLine = true,
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { saving = true; vm.start(name) { saving = false } }, enabled = !saving && name.isNotBlank(),
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(48.dp),
            ) { Text("Start Finance") }
            if (vm.status.isNotEmpty()) Text(vm.status, color = if (vm.statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun Overview(
    vm: FinanceViewModel,
    finance: Finance,
    settings: Settings,
    format: (Long) -> String,
    onEntry: (EditRequest) -> Unit,
    onRow: (Transaction) -> Unit,
    selected: Set<String>,
    onSelect: (Set<String>) -> Unit,
    onBulkEdit: () -> Unit,
    onBulkDelete: () -> Unit,
    reportMonth: Pair<String, String>?,
    onReportShown: () -> Unit,
    onUndo: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var accountFilter by rememberSaveable { mutableStateOf("") }
    var categoryFilter by rememberSaveable { mutableStateOf("") }
    var from by rememberSaveable { mutableStateOf("") }
    var until by rememberSaveable { mutableStateOf("") }
    var shown by rememberSaveable { mutableIntStateOf(settings.financePageSize) }
    var filtersOpen by remember { mutableStateOf(false) }
    // Drop filters whose account or category no longer exists, e.g. after a rename, merge, or synced change.
    if (accountFilter.isNotEmpty() && finance.accounts.none { it.name == accountFilter }) accountFilter = ""
    if (categoryFilter.isNotEmpty() && finance.transactions.none { it.category == categoryFilter }) categoryFilter = ""
    fun refilter() { shown = settings.financePageSize }
    val listState = rememberLazyListState()
    LaunchedEffect(reportMonth) {
        val (month, account) = reportMonth ?: return@LaunchedEffect
        query = ""; categoryFilter = ""; accountFilter = account
        from = "$month-01"; until = YearMonth.parse(month).atEndOfMonth().toString()
        refilter()
        listState.scrollToItem(2)
        onReportShown()
    }
    var heldRow by remember { mutableStateOf<String?>(null) }
    val heldPlace = remember { BringIntoViewRequester() }
    // The selection bar takes space below the list and could hide the row that was just held.
    LaunchedEffect(selected.isEmpty()) {
        if (selected.isEmpty()) return@LaunchedEffect
        withFrameNanos { }
        heldPlace.bringIntoView()
    }
    fun toggle(row: Transaction) {
        if (selected.isEmpty()) heldRow = row.id
        val entries = transactionSelection(finance, setOf(row.id))
        onSelect(if (row.id in selected) selected - entries else selected + entries)
    }

    val totals = remember(finance) { balances(finance) }
    val needle = query.trim().lowercase()
    val searchTexts = remember(finance, settings.financeDateFormat, settings.financeCurrency) {
        lazy {
            finance.transactions.map { row ->
                row.id to listOf(row.date, formatDate(row.date, settings.financeDateFormat), row.account, row.category, row.subcategory, row.payee, row.note, format(row.cents))
                    .joinToString("\n").lowercase()
            }
        }
    }
    // Long histories are searched off the main thread; the previous matches stay until the new ones are ready.
    var found by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(searchTexts, needle) {
        found = if (needle.isEmpty()) null
        else withContext(Dispatchers.Default) { searchTexts.value.mapNotNullTo(HashSet()) { (id, text) -> id.takeIf { needle in text } } }
    }
    val matching = found.takeIf { needle.isNotEmpty() }
    val sorted = remember(finance) { finance.transactions.sortedByDescending { it.date } }
    val rows = remember(sorted, accountFilter, categoryFilter, from, until, matching) {
        sorted.filter { row ->
            (accountFilter.isEmpty() || row.account == accountFilter) &&
                (categoryFilter.isEmpty() || row.category == categoryFilter) &&
                (from.isEmpty() || row.date >= from) && (until.isEmpty() || row.date <= until) &&
                (matching == null || row.id in matching)
        }
    }
    val visible = remember(rows, shown) { rows.take(shown) }
    val groups = remember(visible) { visible.groupBy { it.date } }
    val dayTotals = remember(rows) { rows.groupingBy { it.date }.fold(0L) { sum, row -> sum + row.cents } }
    val compact = settings.financeTableDensity == "compact"
    val activeFilters = listOf(accountFilter, categoryFilter, from, until).count { it.isNotEmpty() }
    val busy = vm.busy

    Column(Modifier.fillMaxSize()) {
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 24.dp)) {
        item {
            Column(
                Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(24.dp)).padding(vertical = 20.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Total balance", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Icon(Icons.Default.AccountBalanceWallet, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                }
                val total = totals.values.sum()
                Text(
                    format(total), fontSize = 34.sp, fontWeight = FontWeight.SemiBold,
                    color = if (total < 0) NoterColors.danger else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
                Text("Tap an account to filter its activity", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
                Row(
                    Modifier.padding(top = 16.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp).height(IntrinsicSize.Max),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    finance.accounts.forEach { account ->
                        val selected = accountFilter == account.name
                        val cents = totals[account.name] ?: 0
                        Surface(
                            onClick = { accountFilter = if (selected) "" else account.name; refilter() },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier.fillMaxHeight().semantics { this.selected = selected },
                        ) {
                            Column(Modifier.widthIn(min = 112.dp, max = 190.dp).padding(horizontal = 12.dp, vertical = 10.dp)) {
                                Text(
                                    account.name + if (account.archived == true) " · Archived" else "",
                                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(format(cents), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = if (cents < 0) NoterColors.danger else MaterialTheme.colorScheme.onSurface)
                                if (settings.financeShowAccountNotes && account.note.isNotEmpty()) {
                                    Text(account.note, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val shape = RoundedCornerShape(12.dp)
                Button(onClick = { onEntry(EditRequest("expense")) }, enabled = !busy, shape = shape, modifier = Modifier.weight(1f).heightIn(min = 64.dp), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Remove, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Expense", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    }
                }
                FilledTonalButton(onClick = { onEntry(EditRequest("income")) }, enabled = !busy, shape = shape, modifier = Modifier.weight(1f).heightIn(min = 64.dp), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Income", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    }
                }
                FilledTonalButton(
                    onClick = { onEntry(EditRequest("transfer")) },
                    enabled = !busy && finance.accounts.count { it.archived != true } >= 2,
                    shape = shape, modifier = Modifier.weight(1f).heightIn(min = 64.dp), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Default.SwapHoriz, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("Transfer", style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    }
                }
            }
            if (vm.status.isNotEmpty() && vm.statusIsError) {
                Text(vm.status, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            }
            val scope = rememberCoroutineScope()
            val day = today()
            val due = remember(finance, day) { dueEntries(finance, day) }
            var dueProblem by remember(finance) { mutableStateOf("") }
            val change = { next: () -> Finance ->
                try {
                    val changed = next()
                    scope.launch { vm.commit(changed) }
                } catch (error: Exception) {
                    dueProblem = error.message ?: "Could not save."
                }
                Unit
            }
            if (due.isNotEmpty()) DueEntries(
                due, format, { formatDate(it, settings.financeDateFormat) }, !busy, dueProblem,
                onAdd = { items -> change { addDue(finance, items) } }, onSkip = { item -> change { skipDue(finance, item) } },
            )
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it; refilter() }, singleLine = true,
                    placeholder = { Text("Search transactions") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = if (query.isNotEmpty()) {
                        { IconButton(onClick = { query = ""; refilter() }) { Icon(Icons.Default.Close, contentDescription = "Clear search") } }
                    } else null,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.weight(1f),
                )
                BadgedBox(badge = { if (activeFilters > 0) Badge { Text("$activeFilters") } }, modifier = Modifier.padding(start = 8.dp)) {
                    FilledTonalIconButton(onClick = { filtersOpen = true }, modifier = Modifier.size(52.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(Icons.Default.FilterList, contentDescription = if (activeFilters > 0) "Filters, $activeFilters active" else "Filters")
                    }
                }
            }
            if (activeFilters > 0) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    @Composable
                    fun chip(label: String, icon: ImageVector, clear: () -> Unit) = InputChip(
                        selected = true, onClick = { clear(); refilter() }, label = { Text(label) },
                        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Remove filter", modifier = Modifier.size(16.dp)) },
                    )
                    if (accountFilter.isNotEmpty()) chip(accountFilter, Icons.Default.AccountBalanceWallet) { accountFilter = "" }
                    if (categoryFilter.isNotEmpty()) chip(categoryFilter, Icons.Default.Category) { categoryFilter = "" }
                    if (from.isNotEmpty()) chip("From ${formatDate(from, settings.financeDateFormat)}", Icons.Default.CalendarToday) { from = "" }
                    if (until.isNotEmpty()) chip("Until ${formatDate(until, settings.financeDateFormat)}", Icons.Default.Event) { until = "" }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Transactions", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Net ${format(dayTotals.values.sum())}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                    Text(NumberFormat.getIntegerInstance().format(rows.size), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
            if (rows.isEmpty()) {
                FieldGroup {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(if (finance.transactions.isEmpty()) Icons.Default.AccountBalanceWallet else Icons.Default.Search, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                        Text(if (finance.transactions.isEmpty()) "Your first entry starts here" else "No matching transactions", style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                        Text(
                            if (finance.transactions.isEmpty()) "Add an expense or income to see your activity." else "Try another search or clear your filters.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        )
                        if (query.isNotEmpty() || activeFilters > 0) TextButton(onClick = {
                            query = ""; accountFilter = ""; categoryFilter = ""; from = ""; until = ""; refilter()
                        }) { Text("Clear search and filters") }
                    }
                }
            }
        }
        groups.forEach { (date, dayRows) ->
            item(key = "day-$date") {
                Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp, start = 4.dp, end = 4.dp)) {
                    Text(dayLabel(date, settings.financeDateFormat), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    val net = dayTotals[date] ?: 0
                    Text(format(net), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item(key = "group-$date") {
                FieldGroup {
                    dayRows.forEachIndexed { index, row ->
                        if (index > 0) HorizontalDivider(Modifier.padding(start = 66.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        TransactionRow(row, format, compact, if (row.id == heldRow) Modifier.bringIntoViewRequester(heldPlace) else Modifier, selected = row.id in selected, onLongClick = { toggle(row) }) { if (selected.isEmpty()) onRow(row) else toggle(row) }
                    }
                }
            }
        }
        if (rows.size > visible.size) item {
            OutlinedButton(
                onClick = { shown += settings.financePageSize }, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            ) { Text("Show ${minOf(settings.financePageSize, rows.size - visible.size)} more") }
        }
        item {
            Text(
                "Saved in your workspace",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 20.dp),
            )
        }
    }
    // Below the list, so that selecting a row does not move it.
    if (selected.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.primaryContainer) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onSelect(emptySet()) }) { Icon(Icons.Default.Close, contentDescription = "Clear selection") }
            Text("${selected.size} selected", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { onSelect(selected + transactionSelection(finance, rows.mapTo(HashSet()) { it.id })) }, enabled = rows.any { it.id !in selected }) { Text("Select all") }
            IconButton(onClick = onBulkEdit, enabled = !busy) { Icon(Icons.Default.Edit, contentDescription = "Edit selected transactions") }
            IconButton(onClick = onBulkDelete, enabled = !busy) { Icon(Icons.Default.Delete, contentDescription = "Delete selected transactions") }
        }
    }
    if (vm.deleted.isNotEmpty()) Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (vm.statusIsError) vm.status else "Deleted ${vm.deleted.size} ${if (vm.deleted.size == 1) "entry" else "entries"}",
                style = MaterialTheme.typography.bodyMedium, color = if (vm.statusIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f).padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
            TextButton(onClick = onUndo, enabled = !busy) { Text("Undo") }
            IconButton(onClick = vm::dismissUndo, enabled = !busy) { Icon(Icons.Default.Close, contentDescription = "Dismiss undo") }
        }
    }
    }

    if (filtersOpen) {
        FilterSheet(
            finance, settings, accountFilter, categoryFilter, from, until,
            onChange = { a, c, f, u -> accountFilter = a; categoryFilter = c; from = f; until = u; refilter() },
            onDismiss = { filtersOpen = false },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TransactionRow(row: Transaction, format: (Long) -> String, compact: Boolean, modifier: Modifier, selected: Boolean, onLongClick: () -> Unit, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent).semantics { this.selected = selected }
            .combinedClickable(role = Role.Button, onClickLabel = "Transaction actions", onLongClickLabel = "Select transaction", onLongClick = onLongClick, onClick = onClick)
            .heightIn(min = if (compact) 64.dp else 76.dp).padding(horizontal = 14.dp, vertical = if (compact) 10.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected) {
            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(38.dp))
        } else if (row.transferId != null) {
            Box(Modifier.size(38.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(19.dp)), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.SwapHoriz, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            }
        } else Monogram(row.category.ifEmpty { row.payee })
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 10.dp)) {
            val title = row.payee.ifEmpty { row.note.ifEmpty { row.category.ifEmpty { "Transaction" } } }
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val detail = listOf(listOf(row.category.takeIf { it != title }.orEmpty(), row.subcategory).filter { it.isNotEmpty() }.joinToString(" / "), row.account)
                .filter { it.isNotEmpty() }.joinToString(" · ")
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (row.payee.isNotEmpty() && row.note.isNotEmpty()) {
                Text(row.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Text(
            format(row.cents), style = MaterialTheme.typography.bodyMedium,
            color = if (row.transferId != null) MaterialTheme.colorScheme.primary else amountColor(row.cents),
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 148.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RowActions(row: Transaction, settings: Settings, format: (Long) -> String, onDismiss: () -> Unit, onAction: (String) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.heightIn(max = 620.dp).navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 8.dp)) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(format(row.cents), fontSize = 30.sp, fontWeight = FontWeight.Medium, color = amountColor(row.cents))
                Text(row.payee.ifEmpty { row.note.ifEmpty { "Transaction" } }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                Text(
                    listOf(dayLabel(row.date, settings.financeDateFormat), row.account, listOf(row.category, row.subcategory).filter { it.isNotEmpty() }.joinToString(" / "))
                        .filter { it.isNotEmpty() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                if (row.payee.isNotEmpty() && row.note.isNotEmpty()) Text(row.note, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                if (row.transferId != null) Text("Linked transfer · both entries change together", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(16.dp))
            @Composable
            fun action(icon: ImageVector, label: String, key: String, color: Color = MaterialTheme.colorScheme.onSurface) {
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button) { onAction(key) }.heightIn(min = 56.dp).padding(horizontal = 24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, contentDescription = null, tint = color)
                    Text(label, color = color, modifier = Modifier.padding(start = 20.dp))
                }
            }
            action(Icons.Default.Edit, "Edit", "edit")
            action(Icons.Default.ContentCopy, "Repeat today", "repeat")
            action(Icons.Default.Check, "Select", "select")
            action(Icons.Default.Delete, "Delete", "delete", MaterialTheme.colorScheme.error)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FilterSheet(
    finance: Finance,
    settings: Settings,
    account: String,
    category: String,
    from: String,
    until: String,
    onChange: (String, String, String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var picker by remember { mutableStateOf<String?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.heightIn(max = 620.dp).navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Filters", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { onChange("", "", "", "") }) { Text("Clear all") }
            }
            FieldGroup {
                PickerRow(Icons.Default.AccountBalanceWallet, "Account", account, placeholder = "All") { picker = "account" }
                GroupDivider()
                PickerRow(Icons.Default.Category, "Category", category, placeholder = "All") { picker = "category" }
                GroupDivider()
                PickerRow(Icons.Default.CalendarToday, "From", from.takeIf { it.isNotEmpty() }?.let { formatDate(it, settings.financeDateFormat) }.orEmpty(), placeholder = "Any date") { picker = "from" }
                GroupDivider()
                PickerRow(Icons.Default.Event, "Until", until.takeIf { it.isNotEmpty() }?.let { formatDate(it, settings.financeDateFormat) }.orEmpty(), placeholder = "Any date") { picker = "until" }
            }
            Button(onClick = onDismiss, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Done") }
        }
    }
    when (picker) {
        "account" -> OptionSheet("Account", listOf(Triple("", "All accounts", "")) + finance.accounts.map { Triple(it.name, it.name, if (it.archived == true) "Archived" else "") }, account,
            { onChange(it, category, from, until) }) { picker = null }
        "category" -> OptionSheet("Category", listOf(Triple("", "All categories", "")) + finance.transactions.map { it.category }.filter { it.isNotEmpty() }.distinct().sorted().map { Triple(it, it, "") },
            category, { onChange(account, it, from, until) }) { picker = null }
        "from" -> DateDialog(from, allowClear = true, onChange = { onChange(account, category, it, until) }) { picker = null }
        "until" -> DateDialog(until, allowClear = true, onChange = { onChange(account, category, from, it) }) { picker = null }
    }
}
