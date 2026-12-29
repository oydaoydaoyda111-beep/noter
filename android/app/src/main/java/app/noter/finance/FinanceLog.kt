package app.noter.finance

import org.json.JSONArray
import org.json.JSONObject

// Finance is stored as one append-only log per device in .noter/finance/log-<device>.jsonl.
// Each device writes only to its own file, reducing competing writes during normal sync.
// Every line is one batch of changes; replaying all batches ordered by (ts, dev, seq) gives
// the current data, with the latest change winning for each transaction or setting.
// The desktop client implements the same format in src/finance/log.ts; keep both in step.

private val META_KEYS = listOf("accounts", "categories", "categoryDefinitions", "defaults", "sourceName", "templateSha256", "budgets", "recurring")

class LogFile(val name: String, val text: String)

class Batch(val ts: Long, val dev: String, val seq: Long, val ops: List<JSONObject>)

class ParsedLogs(val batches: List<Batch>, val clock: Long, val seq: Long, val ownNeedsNewline: Boolean)

/** Replayed Finance data; [finance] carries an empty template until the caller attaches the workbook. */
class FinanceState(val finance: Finance, val templateSha256: String)

private fun logInvalid(): Nothing =
    throw FinanceException("Finance log contains invalid data. Keep the files and restore a valid backup before editing.")

private fun JSONObject.long(key: String): Long = safeInteger(opt(key)) ?: logInvalid()

private fun sameJson(left: Any?, right: Any?): Boolean = when {
    left is Number && right is Number -> left.toDouble() == right.toDouble()
    left is JSONArray && right is JSONArray -> left.length() == right.length() && (0 until left.length()).all { sameJson(left.opt(it), right.opt(it)) }
    left is JSONObject && right is JSONObject -> left.length() == right.length() && left.keys().asSequence().all { right.has(it) && sameJson(left.opt(it), right.opt(it)) }
    else -> left == right
}

private fun validMeta(key: String, value: Any?) {
    if (value == JSONObject.NULL && key in listOf("defaults", "categoryDefinitions", "budgets", "recurring")) return
    when (key) {
        "accounts" -> {
            val names = HashSet<String>()
            for (account in accountsFromJson(value)) if (account.name.isEmpty() || !names.add(account.name)) logInvalid()
        }
        "categories" -> value.strings()
        "categoryDefinitions" -> definitionsFromJson(value)
        "defaults" -> defaultsFromJson(value)
        "budgets" -> validateFinance(Finance(listOf(Account("validation", "")), emptyList(), emptyList(), "", ByteArray(0), budgets = budgetsFromJson(value)))
        "recurring" -> validateRecurring(recurringFromJson(value))
        "sourceName", "templateSha256" -> if (value !is String) logInvalid()
        else -> logInvalid()
    }
}

private fun parseBatch(line: String): Batch {
    val json = try { strictJsonObject(line) } catch (_: FinanceException) { logInvalid() }
    if (safeInteger(json.opt("v")) != 1L) logInvalid()
    val dev = json.opt("dev") as? String ?: logInvalid()
    val opsJson = json.optJSONArray("ops") ?: logInvalid()
    if (dev.isEmpty()) logInvalid()
    val ops = List(opsJson.length()) { index ->
        val op = opsJson.optJSONObject(index) ?: logInvalid()
        when (op.opt("k")) {
            "reset" -> {}
            "tx" -> {
                val id = op.opt("id") as? String ?: logInvalid()
                val tx = op.opt("tx")
                if (id.isEmpty() || !(tx == JSONObject.NULL || (tx is JSONObject && tx.opt("id") == id))) logInvalid()
                if (tx is JSONObject) {
                    val row = transactionFromJson(tx)
                    if (!validDate(row.date) || row.cents == 0L || row.cents !in -MAX_SAFE..MAX_SAFE || row.account.isEmpty()) logInvalid()
                }
            }
            "meta" -> {
                val key = op.opt("key") as? String ?: logInvalid()
                if (key !in META_KEYS || !op.has("value")) logInvalid()
                validMeta(key, op.opt("value"))
            }
            else -> logInvalid()
        }
        op
    }
    return Batch(json.long("ts"), dev, json.long("seq"), ops)
}

/** Parses every log file. A final line without a newline is an interrupted write and is ignored. */
fun parseLogs(files: List<LogFile>, device: String): ParsedLogs {
    val seen = LinkedHashMap<String, Batch>()
    var clock = 0L
    var seq = 0L
    var ownNeedsNewline = false
    for (file in files) {
        val lines = file.text.split('\n')
        if (lines.last().isNotBlank() && file.name == "log-$device.jsonl") ownNeedsNewline = true
        for (line in lines.dropLast(1)) {
            if (line.isBlank()) continue
            val batch = parseBatch(line)
            val identity = "${batch.dev}\u0000${batch.seq}"
            val previous = seen[identity]
            if (previous != null && (previous.ts != batch.ts || !sameJson(JSONArray(previous.ops), JSONArray(batch.ops)))) {
                throw FinanceException("Finance logs contain conflicting batches from the same device. Both versions have been kept. Resolve the conflicting log copies or restore a valid backup before editing.")
            }
            if (previous == null) seen[identity] = batch
            clock = maxOf(clock, batch.ts)
            if (batch.dev == device) seq = maxOf(seq, batch.seq)
        }
    }
    return ParsedLogs(seen.values.toList(), clock, seq, ownNeedsNewline)
}

/** Replays batches into Finance data; returns null when Finance was never started. */
fun replayFinance(batches: List<Batch>): FinanceState? {
    val ordered = batches.sortedWith(compareBy<Batch> { it.ts }.thenBy { it.dev }.thenBy { it.seq })
    val rows = LinkedHashMap<String, JSONObject>()
    val meta = HashMap<String, Any?>()
    for (batch in ordered) for (op in batch.ops) {
        when (op.opt("k")) {
            "reset" -> { rows.clear(); meta.clear() }
            "tx" -> {
                val id = op.getString("id")
                val tx = op.opt("tx")
                if (tx is JSONObject) rows[id] = tx else rows.remove(id)
            }
            "meta" -> meta[op.getString("key")] = op.opt("value")
        }
    }
    fun present(key: String) = meta[key]?.takeIf { it != JSONObject.NULL }
    val accounts = present("accounts")?.let(::accountsFromJson)?.toMutableList() ?: mutableListOf()
    val transactions = rows.values.map(::transactionFromJson)
    if (accounts.isEmpty() && transactions.isEmpty()) return null
    // Concurrent edits on different devices can leave references that no longer line up.
    // Repair them without losing amounts: restore missing accounts and unlink broken transfers.
    val names = accounts.map { it.name }.toMutableSet()
    for (row in transactions) if (names.add(row.account)) accounts += Account(row.account, "")
    val groups = transactions.filter { it.transferId != null }.groupBy { it.transferId }
    val repaired = transactions.map { row ->
        val pair = row.transferId?.let { groups[it] }
        if (pair == null || (pair.size == 2 && pair[0].cents == -pair[1].cents && pair[0].account != pair[1].account && pair[0].date == pair[1].date)) row
        else row.copy(transferId = null)
    }
    val finance = Finance(
        accounts = accounts,
        transactions = repaired,
        categories = present("categories")?.strings() ?: emptyList(),
        sourceName = present("sourceName") as? String ?: "",
        template = ByteArray(0),
        defaults = present("defaults")?.let(::defaultsFromJson),
        categoryDefinitions = present("categoryDefinitions")?.let(::definitionsFromJson),
        budgets = present("budgets")?.let(::budgetsFromJson),
        recurring = present("recurring")?.let(::recurringFromJson),
    )
    return FinanceState(finance, present("templateSha256") as? String ?: "")
}

private fun metaValue(finance: Finance, key: String, templateSha256: String): Any? = when (key) {
    "accounts" -> finance.accounts
    "categories" -> finance.categories
    "categoryDefinitions" -> finance.categoryDefinitions
    "defaults" -> finance.defaults
    "sourceName" -> finance.sourceName
    "budgets" -> finance.budgets
    "recurring" -> finance.recurring
    else -> templateSha256
}

@Suppress("UNCHECKED_CAST")
private fun metaJson(value: Any?, key: String): Any = when (key) {
    "accounts" -> accountsToJson(value as List<Account>)
    "categories" -> JSONArray(value as List<String>)
    "categoryDefinitions" -> (value as List<FinanceCategory>?)?.let(::definitionsToJson) ?: JSONObject.NULL
    "defaults" -> (value as Defaults?)?.let(::defaultsToJson) ?: JSONObject.NULL
    "budgets" -> (value as List<Budget>?)?.let(::budgetsToJson) ?: JSONObject.NULL
    "recurring" -> (value as List<Recurring>?)?.let(::recurringToJson) ?: JSONObject.NULL
    else -> value as String
}

/** Operations that turn [base] into [next]. Without a base, the batch replaces all Finance data. */
fun diffFinance(base: FinanceState?, next: Finance, templateSha256: String): List<JSONObject> {
    val ops = ArrayList<JSONObject>()
    if (base == null) ops += JSONObject().put("k", "reset")
    for (key in META_KEYS) {
        if (key == "budgets" && base?.finance?.budgets == null && next.budgets == null) continue
        if (key == "recurring" && base?.finance?.recurring == null && next.recurring == null) continue
        val value = metaValue(next, key, templateSha256)
        if (base == null || metaValue(base.finance, key, base.templateSha256) != value) {
            ops += JSONObject().put("k", "meta").put("key", key).put("value", metaJson(value, key))
        }
    }
    val previous = base?.finance?.transactions?.associateBy { it.id } ?: emptyMap()
    val current = HashSet<String>()
    for (row in next.transactions) {
        current += row.id
        if (previous[row.id] != row) ops += JSONObject().put("k", "tx").put("id", row.id).put("tx", row.toJson())
    }
    for (id in previous.keys) if (id !in current) ops += JSONObject().put("k", "tx").put("id", id).put("tx", JSONObject.NULL)
    return ops
}

/**
 * This device's log and its last sequence without the changes that its own later changes replaced, or null when it is
 * small, would shrink by less than half, or would replay differently. Same rules as desktop's compactLog.
 */
fun compactLog(files: List<LogFile>, parsed: ParsedLogs, device: String, minimum: Int = 256_000): Pair<String, Long>? {
    val own = files.firstOrNull { it.name == "log-$device.jsonl" } ?: return null
    if (own.text.length < minimum || !own.text.endsWith('\n')) return null
    if (own.text.lineSequence().any { it.isNotBlank() && "\"dev\":${JSONObject.quote(device)}" !in it }) return null
    val ordered = parsed.batches.filter { it.dev == device }.sortedWith(compareBy<Batch> { it.ts }.thenBy { it.seq })
    // A transaction keeps its first version, which sets its place in the ledger, its last deletion and its last version.
    val kept = HashMap<String, JSONObject>()
    for (batch in ordered) for (op in batch.ops) when (op.opt("k")) {
        "reset" -> { kept.clear(); kept["reset"] = op }
        "meta" -> kept["meta ${op.getString("key")}"] = op
        else -> {
            val id = op.getString("id")
            if (op.opt("tx") !is JSONObject) { kept.remove("first $id"); kept["deleted $id"] = op } else kept.putIfAbsent("first $id", op)
            kept["last $id"] = op
        }
    }
    val keep = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<JSONObject, Boolean>()).apply { addAll(kept.values) }
    var next = parsed.seq
    val text = buildString {
        for (batch in ordered) {
            val ops = batch.ops.filter { it in keep }
            if (ops.isEmpty()) continue
            // A shortened batch gets a new number, so an old copy of this log can never conflict with it.
            val seq = if (ops.size == batch.ops.size) batch.seq else ++next
            append(JSONObject().put("v", 1).put("ts", batch.ts).put("dev", device).put("seq", seq).put("ops", JSONArray(ops)).toString()).append('\n')
        }
    }
    if (text.length > own.text.length / 2 || next > MAX_SAFE) return null
    val before = replayFinance(parsed.batches)
    val after = replayFinance(parseLogs(files.map { if (it === own) LogFile(own.name, text) else it }, device).batches)
    val same = before != null && after != null && before.templateSha256 == after.templateSha256 && before.finance.sourceName == after.finance.sourceName &&
        before.finance.accounts == after.finance.accounts && before.finance.transactions == after.finance.transactions &&
        before.finance.categories == after.finance.categories && before.finance.categoryDefinitions == after.finance.categoryDefinitions &&
        before.finance.defaults == after.finance.defaults && before.finance.budgets == after.finance.budgets && before.finance.recurring == after.finance.recurring
    return if (same) text to next else null
}

fun batchLine(device: String, clock: Long, seq: Long, ops: List<JSONObject>): Pair<String, Long> {
    if (clock !in -MAX_SAFE..MAX_SAFE || seq !in -MAX_SAFE..MAX_SAFE) logInvalid()
    val ts = maxOf(System.currentTimeMillis(), clock + 1)
    if (ts !in -MAX_SAFE..MAX_SAFE) logInvalid()
    val line = JSONObject().put("v", 1).put("ts", ts).put("dev", device).put("seq", seq).put("ops", JSONArray(ops)).toString()
    return "$line\n" to ts
}
