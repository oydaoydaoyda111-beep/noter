package app.noter.finance

import java.time.LocalDate

/** Stored values and their labels; the same as `repeats` on the desktop. */
val REPEATS = linkedMapOf("week" to "Every week", "twoWeeks" to "Every 2 weeks", "month" to "Every month", "year" to "Every year")

/** An entry that comes back. [start] sets the day it repeats on; [next] is the first date not added or skipped yet. */
data class Recurring(
    val id: String, val kind: String, val cents: Long, val account: String, val to: String,
    val category: String, val subcategory: String, val payee: String, val note: String,
    val every: String, val start: String, val next: String,
) {
    val title get() = payee.ifEmpty { note.ifEmpty { listOf(category, subcategory).filter { it.isNotEmpty() }.joinToString(" / ").ifEmpty { kind.replaceFirstChar { it.uppercase() } } } }
    val accounts get() = if (to.isEmpty()) account else "$account → $to"
    val signed get() = if (kind == "expense") -cents else cents
}

fun validateRecurring(rules: List<Recurring>) {
    val ids = HashSet<String>()
    for (rule in rules) {
        val destination = if (rule.kind == "transfer") rule.to.isNotEmpty() && rule.to != rule.account else rule.to.isEmpty()
        if (rule.id.isEmpty() || !ids.add(rule.id) || rule.account.isEmpty() || rule.kind !in listOf("expense", "income", "transfer") || !destination ||
            rule.cents !in 1..MAX_SAFE || rule.every !in REPEATS || !validDate(rule.start) || !validDate(rule.next)) throw FinanceException("Recurring entries contain invalid data.")
    }
}

// Shorter months use their last day, and later months return to the original day.
private fun occurrence(start: LocalDate, every: String, index: Long): String = when (every) {
    "week" -> start.plusWeeks(index)
    "twoWeeks" -> start.plusWeeks(index * 2)
    "month" -> start.plusMonths(index)
    else -> start.plusYears(index)
}.toString()

/** The first date of the schedule after [date]. */
fun nextDate(start: String, every: String, date: String): String {
    val first = LocalDate.parse(start)
    var index = 0L
    var result = start
    while (result <= date) result = occurrence(first, every, ++index)
    return result
}

// The ID comes from the rule and the date, so adding the same entry on two devices cannot create it twice.
private fun entryId(rule: Recurring, date: String) = "recurring-${rule.id}-$date"

data class Due(val rule: Recurring, val dates: List<String>)

fun dueEntries(finance: Finance, today: String): List<Due> {
    val rules = finance.recurring.orEmpty().filter { it.next <= today }
    if (rules.isEmpty()) return emptyList()
    val ids = finance.transactions.mapTo(HashSet()) { it.id }
    return rules.map { rule ->
        val first = LocalDate.parse(rule.start)
        val dates = ArrayList<String>()
        var index = 0L
        var date = rule.start
        while (date <= today) {
            if (date >= rule.next && entryId(rule, date) !in ids) dates += date
            date = occurrence(first, rule.every, ++index)
        }
        Due(rule, dates)
    }.filter { it.dates.isNotEmpty() }.sortedBy { it.dates.first() }
}

private fun entries(finance: Finance, rule: Recurring, date: String): List<Transaction> {
    val id = entryId(rule, date)
    val row = Transaction(id, date, if (rule.kind == "income") rule.cents else -rule.cents, rule.account, rule.category, rule.subcategory, rule.payee, rule.note)
    val rows = if (rule.kind == "transfer") listOf(row.copy(transferId = id), row.copy(id = "$id-to", account = rule.to, cents = rule.cents, transferId = id)) else listOf(row)
    rows.forEach { validateTransaction(finance, it) }
    return rows
}

private fun Finance.advance(id: String, date: String) =
    copy(recurring = recurring?.map { if (it.id == id) it.copy(next = nextDate(it.start, it.every, date)) else it })

fun addDue(finance: Finance, due: List<Due>): Finance {
    val added = due.flatMap { (rule, dates) -> dates.flatMap { entries(finance, rule, it) } }
    return due.fold(finance.copy(transactions = finance.transactions + added)) { next, (rule, dates) -> next.advance(rule.id, dates.last()) }
}

fun skipDue(finance: Finance, due: Due): Finance = finance.advance(due.rule.id, due.dates.first())

fun saveRecurring(finance: Finance, rule: Recurring): Finance {
    validateRecurring(listOf(rule))
    entries(finance, rule, rule.next)
    val rules = finance.recurring.orEmpty()
    return finance.copy(recurring = if (rules.any { it.id == rule.id }) rules.map { if (it.id == rule.id) rule else it } else rules + rule)
}

const val CORRECTION_CATEGORY = "Balance regulation"

/** Adds one entry per account whose real balance differs from the recorded one. */
fun correctBalances(finance: Finance, real: Map<String, Long>, date: String): Finance {
    val current = balances(finance)
    var next = finance
    for ((account, cents) in real) {
        val difference = cents - (current[account] ?: 0L)
        if (difference != 0L) next = saveTransaction(next, Transaction(newId(), date, difference, account, CORRECTION_CATEGORY, "", "Balance update", ""), null)
    }
    if (next === finance) throw FinanceException("Enter a balance that differs from the recorded one.")
    return registerCategory(next, CORRECTION_CATEGORY)
}
