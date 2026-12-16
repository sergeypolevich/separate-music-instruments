package audiostems.app

import audiostems.api.Worker
import audiostems.youtube.NoAudio
import audiostems.youtube.Unsupported
import audiostems.youtube.YouTube
import java.io.IOException

/** YouTube songs and links (left out of a build for the store: -Pyoutube=false builds src/noyoutube instead). */
object Sources {
    var preferred = "audio/webm" // the iPhone app sets a type it can open

    val read: ((String) -> Pair<String, String>)? = { line ->
        try {
            YouTube.normalize(line).let { it.kind to it.value }
        } catch (e: Unsupported) {
            throw IllegalArgumentException(e.message)
        }
    }

    /** The desktop's messages: a search failing or finding nothing, no audio stream, a download failing. */
    val fetch: audiostems.api.Fetch? = { project, folder, progress ->
        val youtube = YouTube(preferred)
        val value = project.getString("input_value")
        val id = if (project.getString("input_type") == "video_url") YouTube.videoId(value) else {
            val found = try { youtube.search(value) } catch (e: IOException) { throw Worker.FetchFailed("Video search failed", true, e) }
            found.firstOrNull()?.id ?: throw Worker.FetchFailed("No source candidates found", false)
        }
        try {
            val (title, file) = youtube.download(id, folder, progress)
            Worker.Fetched(id, title, file)
        } catch (e: NoAudio) {
            throw Worker.FetchFailed("Video has no audio-only stream", false, e)
        }
    }
}
