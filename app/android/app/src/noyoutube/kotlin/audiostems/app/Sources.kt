package audiostems.app

import audiostems.api.Worker

/** The build for the store: no YouTube (Google Play does not accept YouTube downloaders). */
object Sources {
    var preferred = "" // as the other build's
    val read: ((String) -> Pair<String, String>)? = null
    val fetch: audiostems.api.Fetch? = null
}
