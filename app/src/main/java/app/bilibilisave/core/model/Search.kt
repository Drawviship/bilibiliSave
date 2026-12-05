package app.bilibilisave.core.model

/**
 * One page of search results.
 *
 * Search hits become plain [FeedItem]s so the existing grid card, the player and the prefetch
 * queue all accept them unchanged. The endpoint itself pages by number, so the page number has to
 * travel with the results.
 */
data class SearchPage(
    val videos: List<FeedItem> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
)

/** One uploader hit from `search_type=bili_user`. */
data class SearchUser(
    val mid: Long = 0,
    val name: String = "",
    val sign: String = "",
    val fans: Long = 0,
    val videos: Long = 0,
    val face: String? = null,
    val level: Int = 0,
)

data class SearchUserPage(
    val users: List<SearchUser> = emptyList(),
    val page: Int = 1,
    val hasMore: Boolean = false,
)

/** A trending search term; [keyword] is what gets submitted, [showName] is what is displayed. */
data class Hotword(
    val keyword: String,
    val showName: String,
    val heat: Long = 0,
)

/**
 * Removes the `<em class="keyword">…</em>` markup the search endpoint embeds in titles and names.
 *
 * The app shows a plain two-line title, so the highlight is stripped rather than rendered — but it
 * has to be stripped *and* HTML-unescaped: titles routinely carry `&quot;` and `&amp;`, which
 * would otherwise show up literally in the grid.
 */
fun stripSearchHighlight(raw: String): String {
    if (raw.indexOf('<') < 0 && raw.indexOf('&') < 0) return raw
    val withoutTags = raw.replace(HIGHLIGHT_TAG, "")
    return withoutTags
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
}

private val HIGHLIGHT_TAG = Regex("</?em[^>]*>")
