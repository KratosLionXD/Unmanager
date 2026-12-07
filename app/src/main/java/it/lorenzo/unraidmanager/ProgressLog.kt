package it.lorenzo.unraidmanager

/**
 * Traduce in testo i messaggi che Unraid manda alla finestra del browser durante l'aggiornamento.
 * Formato: TIPO\u0000campo1\u0000campo2 (addLog, addToID, progress; gli altri tipi non servono qui).
 */
class ProgressLog {
    private val lines = ArrayList<String>()
    private val rows = HashMap<String, Int>() // id del pezzo di immagine -> riga che si aggiorna
    private val status = HashMap<String, String>()

    private fun plain(html: String) = html
        .replace(Regex("(?s)<style.*?</style>"), "")
        .replace(Regex("<br[^>]*>|</legend>|</p>|</fieldset>"), "\n")
        .replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#039;", "'").replace("&amp;", "&")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun row(id: String, text: String) {
        val i = rows[id]
        if (i == null) { rows[id] = lines.size; lines.add(text) } else lines[i] = text
    }

    /** true se il testo da mostrare è cambiato. */
    @Synchronized
    fun accept(message: String): Boolean {
        val f = message.split('\u0000')
        when {
            f[0] == "addLog" && f.size > 1 -> { rows.clear(); return lines.addAll(plain(f[1])) }
            f[0] == "addToID" && f.size > 2 -> { status[f[1]] = plain(f[2]).joinToString(" "); row(f[1], "${f[1]}: ${status[f[1]]}") }
            f[0] == "progress" && f.size > 2 -> row(f[1], "${f[1]}: ${status[f[1]].orEmpty()} ${f[2].trim()}")
            else -> return false
        }
        return true
    }

    @Synchronized
    fun text() = lines.joinToString("\n")
}
