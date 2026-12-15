package audiostems.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.SystemClock

/**
 * The song the page plays, for the lock screen, the notification shade and a headset's buttons: Android's
 * WebView keeps navigator.mediaSession to itself, so the page reports to [Media] and this service shows it. As a
 * media-playback foreground service it also keeps the app playing with the screen off.
 */
object Media {
    @Volatile var title = ""
    @Volatile var playing = false
    @Volatile var position = 0.0
    @Volatile var duration = 0.0
    @Volatile var rate = 1.0
    /** The page's handler for an action from the system: play, pause, seekto (with seconds), seekbackward, seekforward. */
    @Volatile var act: ((String, Double) -> Unit)? = null

    @Volatile var running: PlaybackService? = null
    @Volatile var open = false // a song is open in the page

    /** A running service is told directly: Android may refuse to start one again from the background (screen
     *  locked). None runs until the song first plays. */
    fun update(context: Context) {
        open = true
        val service = running
        if (service != null) service.mainExecutor.execute(service::show)
        else if (playing) context.startForegroundService(Intent(context, PlaybackService::class.java))
    }

    /** A service being started must reach startForeground first (else Android ends the app): it stops itself then. */
    fun stop() {
        open = false
        running?.let { it.mainExecutor.execute(it::stopSelf) }
    }
}

class PlaybackService : Service() {
    private lateinit var session: MediaSession

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val words = Projects.dictionary(this)
        fun translate(text: String) = words.optString(text, text)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, translate("Playback"), NotificationManager.IMPORTANCE_LOW))
        session = MediaSession(this, "AudioStems").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = act("play")
                override fun onPause() = act("pause")
                override fun onStop() = act("pause")
                override fun onSeekTo(position: Long) = act("seekto", position / 1000.0)
                override fun onRewind() = act("seekbackward")
                override fun onFastForward() = act("seekforward")
                override fun onSkipToPrevious() = act("seekto", 0.0)
            })
            setSessionActivity(PendingIntent.getActivity(this@PlaybackService, 0, Intent(this@PlaybackService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            isActive = true
        }
        Media.running = this
    }

    private fun act(action: String, seconds: Double = 0.0) {
        Media.act?.invoke(action, seconds)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        show()
        if (!Media.open) stopSelf()
        return START_NOT_STICKY
    }

    fun show() {
        val state = PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
            .setState(if (Media.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                (Media.position * 1000).toLong(), if (Media.playing) Media.rate.toFloat() else 0f, SystemClock.elapsedRealtime())
            .build()
        session.setPlaybackState(state)
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, Media.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Audio Stems").putLong(MediaMetadata.METADATA_KEY_DURATION, (Media.duration * 1000).toLong()).build())
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(Media.title).setContentIntent(open).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken)).build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        startForeground(NOTIFICATION, notification, type)
    }

    override fun onDestroy() {
        Media.running = null
        session.release()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "playback"
        const val NOTIFICATION = 2
    }
}
