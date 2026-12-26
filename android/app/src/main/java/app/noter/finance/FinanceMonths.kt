package app.noter.finance

import java.time.DateTimeException
import java.time.YearMonth
import kotlin.math.abs

data class BudgetProgress(val budget: Budget, val spent: Long)

private fun Budget.sameAs(other: Budget) = month == other.month && category == other.category

private fun parseMonth(month: String): YearMonth = try {
    YearMonth.parse(month)
} catch (_: DateTimeException) {
    throw FinanceException("Choose a valid month.")
}

private fun addCents(total: Long, cents: Long, message: String): Long =
    (total + cents).also { if (it !in -MAX_SAFE..MAX_SAFE) throw FinanceException(message) }

fun saveBudget(finance: Finance, budget: Budget, previous: Budget? = null): Finance {
    parseMonth(budget.month)
    if (budget.category.isBlank() || budget.category.length > 120 || isTransferCategory(budget.category) || budget.cents !in 1..MAX_SAFE) {
        throw FinanceException("Choose a category and a positive budget amount.")
    }
    val budgets = finance.budgets.orEmpty()
    if (previous != null && !previous.sameAs(budget) && budgets.any { it.sameAs(budget) }) {
        throw FinanceException("That category already has a budget for this month. Edit its existing budget.")
    }
    return finance.copy(budgets = budgets.filter { !it.sameAs(budget) && previous?.sameAs(it) != true } + budget)
}

fun removeBudget(finance: Finance, budget: Budget): Finance = finance.copy(budgets = finance.budgets.orEmpty().filter { !it.sameAs(budget) })

/** Budgets count expenses in the calendar month; income and internal transfers do not consume them. */
fun budgetProgress(finance: Finance, month: String): List<BudgetProgress> {
    val spending = HashMap<String, Long>()
    for (row in finance.transactions) {
        if (!row.date.startsWith("$month-") || row.cents >= 0 || row.transferId != null || isTransferCategory(row.category)) continue
        spending[row.category] = addCents(spending[row.category] ?: 0, -row.cents, "Monthly expense totals exceed the supported amount range.")
    }
    return finance.budgets.orEmpty().filter { it.month == month }.map { BudgetProgress(it, spending[it.category] ?: 0) }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.budget.category })
}

/** Last month's limits for categories without one in [month], moved to [month]. */
fun previousBudgets(finance: Finance, month: String): List<Budget> {
    val previous = parseMonth(month).minusMonths(1).toString()
    val budgets = finance.budgets.orEmpty()
    val existing = budgets.filter { it.month == month }.mapTo(HashSet()) { it.category }
    return budgets.filter { it.month == previous && it.category !in existing }.map { it.copy(month = month) }
}

data class CategoryReport(val category: String, val income: Long, val expenses: Long)

data class MonthlyReport(val month: String, val income: Long, val expenses: Long, val entries: Int, val categories: List<CategoryReport>) {
    val net get() = income - expenses
}

/** Six calendar months ending at [month], for one [account] or all. Transfers and opening balances ("Initial") are excluded. */
fun monthlyReports(finance: Finance, month: String, account: String = ""): List<MonthlyReport> {
    val selected = parseMonth(month)
    val months = (5L downTo 0L).map(selected::minusMonths).filter { it.year >= 0 }.map { it.toString() }
    val rows = finance.transactions.filter {
        (account.isEmpty() || it.account == account) && it.transferId == null && !isTransferCategory(it.category) && it.category.trim().lowercase() != "initial"
    }.groupBy { it.date.take(7) }
    fun total(list: List<Transaction>, income: Boolean) =
        list.filter { (it.cents > 0) == income }.fold(0L) { sum, row -> addCents(sum, abs(row.cents), "Report totals exceed the supported amount range.") }
    return months.map { key ->
        val list = rows[key].orEmpty()
        MonthlyReport(key, total(list, true), total(list, false), list.size, list.groupBy { it.category }.map { (category, group) ->
            CategoryReport(category, total(group, true), total(group, false))
        })
    }
}
