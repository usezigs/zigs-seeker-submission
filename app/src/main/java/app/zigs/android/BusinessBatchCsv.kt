package app.zigs.android

internal const val businessBatchCsvHeader = "label,asset,route,address,amount,recipientId"
internal const val maximumBusinessBatchCsv = 100_000

internal fun parseBusinessBatchCsv(text: String): List<BusinessBatchEntry> {
    require(text.length <= maximumBusinessBatchCsv) { "Split this CSV into smaller files." }
    val lines = businessCsvRecords(text)
    require(lines.firstOrNull()?.joinToString(",")?.removePrefix("\uFEFF") == businessBatchCsvHeader) {
        "Use the batch CSV column names and order."
    }
    require(lines.size in 2..101) { "Use between one and 100 payment rows." }
    return lines.drop(1).mapIndexed { index, cells ->
        require(cells.size == 6) { "CSV row ${index + 2} needs six columns." }
        val route = BusinessPaymentRoute.entries.firstOrNull { it.asset.symbol == cells[1] && it.wire == cells[2] }
        require(route != null) { "Check the asset and payment route in CSV row ${index + 2}." }
        BusinessBatchEntry(cells[0], route, cells[3], cells[4], cells[5].takeIf(String::isNotBlank))
    }
}

private fun businessCsvRecords(text: String): List<List<String>> {
    val result = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var quoted = false
    var closed = false
    var index = 0
    while (index <= text.length) {
        val ch = text.getOrNull(index) ?: '\n'
        if (quoted) {
            when {
                index == text.length -> throw WalletFlowError("A quoted CSV cell is unfinished.")
                ch == '"' && text.getOrNull(index + 1) == '"' -> {
                    cell.append('"')
                    index++
                }
                ch == '"' -> {
                    quoted = false
                    closed = true
                }
                else -> cell.append(ch)
            }
        } else if (ch == ',' || ch == '\n' || ch == '\r') {
            row.add(cell.toString())
            cell.setLength(0)
            closed = false
            if (ch != ',') {
                if (row.any(String::isNotEmpty)) result.add(row)
                row = mutableListOf()
                if (ch == '\r' && text.getOrNull(index + 1) == '\n') index++
            }
        } else if (ch == '"' && cell.isEmpty() && !closed) {
            quoted = true
        } else {
            require(!closed) { "Unexpected text after a quoted CSV cell." }
            cell.append(ch)
        }
        index++
    }
    return result
}
