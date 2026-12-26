package app.noter.finance

/** Fields to replace in every selected transaction; null keeps a field. A [category] change also replaces the subcategory. */
data class TransactionPatch(
    val date: String? = null,
    val account: String? = null,
    val category: String? = null,
    val subcategory: String = "",
    val payee: String? = null,
    val note: String? = null,
)

/** Selecting either transfer entry always includes its partner, even outside the current filter. */
fun transactionSelection(finance: Finance, ids: Set<String>): Set<String> {
    val transfers = finance.transactions.filter { it.id in ids }.mapNotNullTo(HashSet()) { it.transferId }
    return finance.transactions.filter { it.id in ids || it.transferId in transfers }.mapTo(LinkedHashSet()) { it.id }
}

private fun selectedIds(finance: Finance, ids: Set<String>): Set<String> {
    if (ids.isEmpty() || !finance.transactions.mapTo(HashSet()) { it.id }.containsAll(ids)) {
        throw FinanceException("The selected transactions changed. Close this screen and select them again.")
    }
    return transactionSelection(finance, ids)
}

fun updateTransactions(finance: Finance, ids: Set<String>, patch: TransactionPatch): Finance {
    val selected = selectedIds(finance, ids)
    if (patch == TransactionPatch()) throw FinanceException("Choose at least one field to change.")
    if (listOfNotNull(patch.account, patch.category, patch.subcategory).any { it.length > 120 } || listOfNotNull(patch.payee, patch.note).any { it.length > 2000 }) {
        throw FinanceException("Enter shorter transaction fields.")
    }
    if (patch.category.isNullOrEmpty() && patch.subcategory.isNotEmpty()) throw FinanceException("Choose a category before adding a subcategory.")
    if ((patch.account != null || patch.category != null) && finance.transactions.any { it.id in selected && it.transferId != null }) {
        throw FinanceException("For linked transfers, bulk editing supports date, payee and note. Edit account destinations individually.")
    }
    if (patch.account != null && finance.accounts.none { it.name == patch.account && it.archived != true }) throw FinanceException("Choose an active account.")
    val next = finance.copy(transactions = finance.transactions.map { row ->
        if (row.id !in selected) row
        else row.copy(
            date = patch.date ?: row.date, account = patch.account ?: row.account, category = patch.category ?: row.category,
            subcategory = if (patch.category != null) patch.subcategory else row.subcategory, payee = patch.payee ?: row.payee, note = patch.note ?: row.note,
        ).also { validateTransaction(finance, it) }
    })
    return if (patch.category.isNullOrEmpty()) next else registerCategory(next, patch.category, patch.subcategory)
}

/** Puts deleted entries back without touching anything that changed since. They go last, where replaying the log puts them. */
fun restoreTransactions(finance: Finance, rows: List<Transaction>): Finance {
    val present = finance.transactions.mapTo(HashSet()) { it.id }
    val missing = rows.filter { it.id !in present }
    if (missing.isEmpty()) throw FinanceException("These entries are already back.")
    val split = rows.filter { it.id in present }.mapNotNullTo(HashSet()) { it.transferId }
    if (missing.any { it.transferId in split }) throw FinanceException("One side of a deleted transfer came back from another device. Nothing was restored.")
    missing.firstOrNull { row -> finance.accounts.none { it.name == row.account } }?.let {
        throw FinanceException("The account “${it.account}” no longer exists. Add it again, then undo.")
    }
    return finance.copy(transactions = finance.transactions + missing)
}

fun removeTransactions(finance: Finance, ids: Set<String>): Finance {
    val selected = selectedIds(finance, ids)
    return finance.copy(transactions = finance.transactions.filter { it.id !in selected })
}
