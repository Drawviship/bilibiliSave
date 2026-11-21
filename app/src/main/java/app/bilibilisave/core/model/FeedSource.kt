package app.bilibilisave.core.model

/**
 * Which recommendation feed the user wants.
 *
 * The two sources are genuinely different pipelines on Bilibili's side and return different
 * cards, so switching actually changes what you see — it is not a cosmetic toggle.
 */
enum class FeedSource(val storageValue: String, val label: String) {
    PC("pc", "PC / 网页端"),
    APP("app", "移动端 App");

    companion object {
        fun fromStorage(value: String?): FeedSource =
            if (value == APP.storageValue) APP else PC
    }
}
