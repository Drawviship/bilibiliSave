package app.bilibilisave.data

import android.content.Context
import android.content.SharedPreferences
import app.bilibilisave.core.model.Account
import app.bilibilisave.core.model.NavData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/**
 * Persists the signed-in account and exposes it as a [StateFlow] so both the settings screen and
 * the login screen can react to login/logout without polling.
 *
 * The account object is only a *cache* of `/x/web-interface/nav`: the cookie jar is the source of
 * truth. When the two disagree (e.g. the session expired server-side), [refresh] wins.
 */
object AccountStore {

    private lateinit var prefs: SharedPreferences

    private val _account = MutableStateFlow(Account())
    val account: StateFlow<Account> = _account.asStateFlow()

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences("bili_account", Context.MODE_PRIVATE)
        prefs.getString(KEY_ACCOUNT, null)?.let { raw ->
            runCatching { json.decodeFromString<Account>(raw) }.getOrNull()?.let { _account.value = it }
        }
    }

    val current: Account get() = _account.value

    fun save(account: Account) {
        _account.value = account
        prefs.edit().putString(KEY_ACCOUNT, json.encodeToString(Account.serializer(), account)).apply()
    }

    /** Folds a fresh `nav` response into the store. */
    fun updateFromNav(nav: NavData) {
        if (!nav.isLogin || nav.mid <= 0) {
            clear()
            return
        }
        save(
            Account(
                mid = nav.mid,
                uname = nav.uname,
                face = nav.face,
                level = nav.level,
                vip = nav.vipStatus > 0,
                loggedInAt = current.loggedInAt.takeIf { it > 0 && current.mid == nav.mid }
                    ?: (System.currentTimeMillis() / 1000),
            ),
        )
    }

    fun clear() {
        _account.value = Account()
        prefs.edit().remove(KEY_ACCOUNT).apply()
    }

    private const val KEY_ACCOUNT = "account_v1"
}
