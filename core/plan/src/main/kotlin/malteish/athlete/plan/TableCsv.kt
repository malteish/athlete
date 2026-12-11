package malteish.athlete.plan

import java.math.BigDecimal

/*
 * Selected table rows as CSV (spec 3.8, 4; format in docs/formats/table-csv.md). The file states its units, time
 * base, filter and how gaps are written, so it can be read without the app.
 */

data class TableColumn(val name: String, val unit: String? = null) {
    /** Header cell: `name [unit]`, or just the name for a column without unit. */
    val header: String get() = if (unit.isNullOrEmpty()) name else "$name [$unit]"
}

/** A table as shown in the app: one value per column, null for a missing value. */
data class DataTable(
    /** Short identifier of the view, e.g. `weekly-volumes`. */
    val view: String,
    val columns: List<TableColumn>,
    val rows: List<List<String?>>,
    /** How time is given, e.g. "local date (yyyy-MM-dd) in the time zone of each session". */
    val timeBase: String,
    /** Which rows are included and what was left out, in words. */
    val filter: String,
    /** What a gap is in this table and how it appears. */
    val gaps: String,
) {
    init {
        require(rows.all { it.size == columns.size }) { "every row needs one value per column" }
    }

    fun select(indices: Collection<Int>): DataTable = copy(rows = rows.filterIndexed { i, _ -> i in indices })
}

object TableCsv {
    const val FORMAT = "athlete-table-csv/1"

    /** First characters that make a spreadsheet read a cell as a formula. */
    private const val FORMULA_START = "=+-@\t\r"

    /**
     * UTF-8 text, comma separated, decimal point, `\n` line ends. Metadata lines start with `#`; the first line that
     * does not is the header. A missing value is an empty cell.
     */
    fun write(table: DataTable): String = buildString {
        fun meta(key: String, value: String) = append("# ").append(key).append(": ").append(value.replace('\n', ' ')).append('\n')
        meta("format", FORMAT)
        meta("view", table.view)
        meta("time base", table.timeBase)
        meta("filter", table.filter)
        meta("gaps", table.gaps)
        meta("missing value", "empty cell")
        append(table.columns.joinToString(",") { cell(it.header) }).append('\n')
        for (row in table.rows) append(row.joinToString(",") { cell(it) }).append('\n')
    }

    private fun cell(raw: String?): String {
        if (raw == null) return ""
        val value = guardFormula(raw)
        return if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' || it == '#' }) "\"" + value.replace("\"", "\"\"") + "\"" else value
    }

    /**
     * Text that a spreadsheet would run as a formula gets a leading apostrophe; numbers such as -1.5 stay as they are.
     * Shared with the strength CSV export.
     */
    fun guardFormula(raw: String): String =
        if (raw.isNotEmpty() && raw[0] in FORMULA_START && raw.toBigDecimalOrNull() == null) "'$raw" else raw

    /** A number as written in tables: decimal point, no exponent, no trailing zeros, at most [decimals] places. */
    fun number(value: Double?, decimals: Int = 2): String? {
        if (value == null || value.isNaN() || value.isInfinite()) return null
        return BigDecimal.valueOf(value).setScale(decimals, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    }
}
