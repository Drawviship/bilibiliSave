package app.bilibilisave.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Recent search terms, newest first.
 *
 * Deliberately local-only and unlogged: search history is one of the more personal things this
 * app can hold, and it never needs to leave the device. Kept in SharedPreferences (a handful of
 * short strings) rather than a file snapshot — there is nothing worth recovering on corruption.
 */
object SearchHistory {

    private const val PREFS = "bili_search"
    private const val KEY_LIST = "history_v1"

    /** Enough to fill the landing screen without turning it into a log of everything typed. */
    private const val MAX_ENTRIES = 20

    /** Android's `SharedPreferences` string-set carries no order, so the list is a JSON array. */
    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs == null) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        }
    }

    fun recent(): List<String> {
        val raw = prefs?.getString(KEY_LIST, null) ?: return emptyList()
        return raw.split('\u0001').filter { it.isNotBlank() }
    }

    fun record(keyword: String) {
        val term = keyword.trim()
        if (term.isBlank()) return
        val updated = (listOf(term) + recent().filter { it != term }).take(MAX_ENTRIES)
        prefs?.edit()?.putString(KEY_LIST, updated.joinToString("\u0001"))?.apply()
    }

    fun remove(keyword: String) {
        val updated = recent().filter { it != keyword }
        prefs?.edit()?.putString(KEY_LIST, updated.joinToString("\u0001"))?.apply()
    }

    fun clear() {
        prefs?.edit()?.remove(KEY_LIST)?.apply()
    }
}
