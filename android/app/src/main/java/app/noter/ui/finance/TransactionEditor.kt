package app.noter.ui.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.noter.finance.Defaults
import app.noter.finance.Finance
import app.noter.finance.REPEATS
import app.noter.finance.Recurring
import app.noter.finance.TRANSFER_CATEGORY
import app.noter.finance.Transaction
import app.noter.finance.categoryCatalog
import app.noter.finance.formatDate
import app.noter.finance.money
import app.noter.finance.newId
import app.noter.finance.nextDate
import app.noter.finance.registerCategory
import app.noter.finance.saveRecurring
import app.noter.finance.saveTransaction
import app.noter.finance.today
import app.noter.model.Settings
import app.noter.ui.FullScreenDialog
import app.noter.ui.NoterColors
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

/** What the editor was opened for: a new entry of [kind], an [existing] row to edit or repeat, or a recurring [rule] whose details [existing] holds. */
data class EditRequest(val kind: String, val existing: Transaction? = null, val duplicate: Boolean = false, val rule: Recurring? = null)

@Composable
private fun TextRow(icon: ImageVector, placeholder: String, value: String, onChange: (String) -> Unit, singleLine: Boolean = true, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(start = 16.dp, top = 14.dp, bottom = 14.dp)) {
            if (value.isEmpty()) Text("$placeholder (optional)", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            BasicTextField(
                value = value, onValueChange = { onChange(it.take(2000)) }, singleLine = singleLine, enabled = enabled,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = placeholder },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionEditor(
    source: Finance,
    request: EditRequest,
    settings: Settings,
    commit: suspend (Finance) -> Boolean,
    onClose: () -> Unit,
) {
    val rule = request.rule
    val linked = request.existing?.transferId?.let { id -> source.transactions.firstOrNull { it.transferId == id && it.cents < 0 } }
    val original = linked ?: request.existing
    val destination = rule?.to ?: original?.transferId?.let { id -> source.transactions.firstOrNull { it.transferId == id && it.cents > 0 }?.account } ?: ""
    val editing = original != null && !request.duplicate
    val lockedTransfer = original?.transferId != null || rule?.kind == "transfer"
    val available = source.accounts.filter { it.archived != true || it.name == original?.account || it.name == destination }.map { it.name }
    val preferred = settings.financeDefaultAccount.takeIf { name -> source.accounts.any { it.archived != true && it.name == name } } ?: ""
    fun pick(value: String) = if (value in available) value else available.firstOrNull() ?: ""
    val rememberedCategory = if (settings.financeRememberEntries) source.defaults?.category.orEmpty() else ""

    var kind by remember { mutableStateOf(if (lockedTransfer) "transfer" else request.kind) }
    var date by remember { mutableStateOf(if (request.duplicate) today() else original?.date ?: today()) }
    var amount by remember { mutableStateOf(original?.let { String.format(Locale.ROOT, "%d.%02d", abs(it.cents) / 100, abs(it.cents) % 100) } ?: "") }
    var account by remember {
        mutableStateOf(pick(original?.account ?: preferred.ifEmpty { if (settings.financeRememberEntries) source.defaults?.account.orEmpty() else "" }))
    }
    var to by remember { mutableStateOf(destination.ifEmpty { available.firstOrNull { it != account } ?: "" }) }
    var selection by remember {
        mutableStateOf(CategorySelection(if (kind == "transfer") TRANSFER_CATEGORY else original?.category ?: rememberedCategory, original?.subcategory.orEmpty()))
    }
    var payee by remember { mutableStateOf(original?.payee.orEmpty()) }
    var note by remember { mutableStateOf(original?.note.orEmpty()) }
    var every by remember { mutableStateOf(rule?.every.orEmpty()) }
    // A new entry dated later waits until it is due instead of being added now.
    val waits = every.isNotEmpty() && !editing && date > today()
    val following = if (every.isEmpty()) "" else nextDate(date, every, maxOf(date, today()))
    var error by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<String?>(null) }
    var dateOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val payees = remember(source) { source.transactions.map { it.payee }.filter { it.isNotEmpty() }.distinct() }
    val catalog = remember(source) { categoryCatalog(source) }
    val amountFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) { amountFocus.requestFocus() }

    fun changeKind(next: String) {
        if (next == kind) return
        if (next == "transfer") selection = CategorySelection(TRANSFER_CATEGORY, "")
        else if (kind == "transfer") selection = CategorySelection(rememberedCategory, "")
        if (next == "transfer" && to == account) to = available.firstOrNull { it != account } ?: ""
        kind = next
    }

    fun submit() {
        try {
            val cents = money(amount)
            if (cents <= 0) throw IllegalArgumentException("Enter a positive amount.")
            if (kind == "transfer" && available.size < 2) throw IllegalArgumentException("Add or restore a second account to record a transfer.")
            if (selection.category.isEmpty() && selection.subcategory.isNotEmpty()) throw IllegalArgumentException("Choose a category before adding a subcategory.")
            val row = Transaction(
                id = if (editing) original!!.id else newId(), date = date, cents = if (kind == "income") cents else -cents,
                account = account, category = selection.category, subcategory = selection.subcategory, payee = payee.trim(), note = note.trim(),
            )
            val destinationAccount = if (kind == "transfer") to else null
            var saved = if (rule != null || waits) source else saveTransaction(source, row, destinationAccount)
            if (every.isNotEmpty()) saved = saveRecurring(saved, Recurring(
                id = rule?.id ?: newId(), kind = kind, cents = cents, account = account, to = destinationAccount.orEmpty(),
                category = row.category, subcategory = row.subcategory, payee = row.payee, note = row.note, every = every,
                start = if (rule != null && rule.next == date && rule.every == every) rule.start else date, next = if (rule != null || waits) date else following,
            ))
            saved = registerCategory(saved, row.category, row.subcategory)
            val next = if (rule != null) saved else saved.copy(defaults = if (settings.financeRememberEntries) {
                Defaults(row.account, if (kind == "transfer") source.defaults?.category.orEmpty() else row.category)
            } else null)
            saving = true
            error = ""
            scope.launch {
                if (commit(next)) onClose() else error = "Could not save. Keep this screen open and try again."
                saving = false
            }
        } catch (problem: Exception) {
            error = problem.message ?: "Could not save transaction."
        }
    }

    val accent = when (kind) {
        "income" -> NoterColors.positive
        "expense" -> NoterColors.danger
        else -> MaterialTheme.colorScheme.primary
    }

    FullScreenDialog(onDismissRequest = { if (!saving) onClose() }) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, enabled = !saving) { Icon(Icons.Default.Close, contentDescription = "Close transaction editor") }
                    Text(
                        if (rule != null) "Edit recurring ${kind}" else if (editing) "Edit ${kind}" else if (request.duplicate) "Repeat ${kind}" else "New ${kind}",
                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).padding(end = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (!lockedTransfer) {
                        val kinds = if (editing) listOf("expense", "income") else listOf("expense", "income", "transfer")
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            kinds.forEachIndexed { index, value ->
                                SegmentedButton(
                                    selected = kind == value, onClick = { changeKind(value) }, enabled = !saving && (value != "transfer" || available.size >= 2),
                                    shape = SegmentedButtonDefaults.itemShape(index, kinds.size),
                                    icon = {}, label = { Text(value.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium) },
                                )
                            }
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(20.dp)).padding(horizontal = 16.dp, vertical = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            when (kind) { "income" -> "Amount received"; "transfer" -> "Amount to move"; else -> "Amount spent" } +
                                if (settings.financeCurrency.isNotEmpty()) " · ${settings.financeCurrency}" else "",
                            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Box(Modifier.padding(top = 6.dp), contentAlignment = Alignment.Center) {
                            if (amount.isEmpty()) Text("0.00", fontSize = 40.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), fontWeight = FontWeight.Medium)
                            BasicTextField(
                                value = amount, onValueChange = { amount = it.replace(',', '.').filter { c -> c.isDigit() || c == '.' }.take(18) },
                                singleLine = true, enabled = !saving,
                                textStyle = TextStyle(color = accent, fontSize = 40.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                                cursorBrush = SolidColor(accent),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
                                modifier = Modifier.fillMaxWidth().focusRequester(amountFocus).semantics {
                                    contentDescription = if (settings.financeCurrency.isEmpty()) "Amount" else "Amount in ${settings.financeCurrency}"
                                },
                            )
                        }
                    }
                    FieldGroup {
                        PickerRow(Icons.Default.CalendarToday, if (rule != null) "Next date" else "Date", formatDate(date, settings.financeDateFormat), enabled = !saving) { dateOpen = true }
                        GroupDivider()
                        PickerRow(Icons.Default.AccountBalanceWallet, if (kind == "transfer") "From" else "Account", account, enabled = !saving) { keyboard?.hide(); sheet = "account" }
                        if (kind == "transfer") {
                            GroupDivider()
                            PickerRow(Icons.Default.SwapHoriz, "To", to, enabled = !saving) { keyboard?.hide(); sheet = "to" }
                        }
                        // An entry added from a recurring one already repeats.
                        if (rule != null || !editing || !original!!.id.startsWith("recurring-")) {
                            GroupDivider()
                            PickerRow(Icons.Default.Repeat, "Repeats", REPEATS[every] ?: "Does not repeat", enabled = !saving) { keyboard?.hide(); sheet = "repeats" }
                        }
                    }
                    if (rule == null && every.isNotEmpty()) Text(
                        if (waits) "Nothing is added now. Noter reminds you on ${formatDate(date, settings.financeDateFormat)}."
                        else "Saved now. Noter reminds you again on ${formatDate(following, settings.financeDateFormat)}.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FieldGroup {
                        CategoryRows(catalog, selection, locked = kind == "transfer" || saving) { selection = it }
                    }
                    Column {
                        FieldGroup {
                            TextRow(Icons.Default.Person, if (kind == "income") "Payer" else "Payee", payee, { payee = it }, enabled = !saving)
                            GroupDivider()
                            TextRow(Icons.AutoMirrored.Filled.Notes, "Note", note, { note = it }, singleLine = false, enabled = !saving)
                        }
                        val matches = payees.filter { payee.isNotBlank() && it.contains(payee.trim(), ignoreCase = true) && it != payee }.take(8)
                        if (matches.isNotEmpty()) {
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                matches.forEach { SuggestionChip(onClick = { payee = it }, enabled = !saving, label = { Text(it) }) }
                            }
                        }
                    }
                    if (kind == "transfer" && rule == null) {
                        Text(
                            "Both account entries are saved together. Editing or deleting this transfer updates both entries.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Box(Modifier.height(8.dp))
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = ::submit, enabled = !saving, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                        Text(if (saving) "Saving…" else if (rule != null) "Save recurring entry" else "Save transaction", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }

    when (sheet) {
        "account" -> OptionSheet(if (kind == "transfer") "From account" else "Account", available.map { Triple(it, it, "") }, account, { account = it }) { sheet = null }
        "to" -> OptionSheet("To account", available.filter { it != account }.map { Triple(it, it, "") }, to, { to = it }) { sheet = null }
        "repeats" -> OptionSheet("Repeats", (if (rule != null) emptyList() else listOf(Triple("", "Does not repeat", ""))) + REPEATS.map { Triple(it.key, it.value, "") }, every, { every = it }) { sheet = null }
    }
    if (dateOpen) DateDialog(date, allowClear = false, onChange = { date = it }) { dateOpen = false }
}
