package audiostems.app

import audiostems.api.Worker

/** The build for the store: no YouTube (Google Play does not accept YouTube downloaders). */
object Sources {
    val read: ((String) -> Pair<String, String>)? = null
    val fetch: audiostems.api.Fetch? = null
}
