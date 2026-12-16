package com.az.cmusic.player

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import android.widget.RemoteViews
import android.widget.TextView

class PlaybackService : Service() {
    companion object {
        var instance: PlaybackService? = null
        const val ACTION_PLAY = "com.az.cmusic.PLAY"
        const val ACTION_PAUSE = "com.az.cmusic.PAUSE"
        const val ACTION_NEXT = "com.az.cmusic.NEXT"
        const val ACTION_PREV = "com.az.cmusic.PREV"
    }

    private var session: MediaSession? = null
    private var noisyReceiver: BroadcastReceiver? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        Prefs.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("playback", "播放", NotificationManager.IMPORTANCE_LOW))
        session = MediaSession(this, "CMusic").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() { Player.resumeCurrent() }
                override fun onPause() { if (Player.playing) Player.toggle() }
                override fun onSkipToNext() { Player.next() }
                override fun onSkipToPrevious() { Player.prev() }
                override fun onSeekTo(pos: Long) { Player.seek(pos / 1000.0) }
            })
            isActive = true
        }
        noisyReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                Player.onAudioNoisy()
            }
        }
        registerReceiver(noisyReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        startForeground(1, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> Player.resumeCurrent()
            ACTION_PAUSE -> if (Player.playing) Player.toggle()
            ACTION_NEXT -> Player.next()
            ACTION_PREV -> Player.prev()
        }
        updateNotification()
        return START_STICKY
    }

    override fun onDestroy() {
        noisyReceiver?.let { try { unregisterReceiver(it) } catch (e: Exception) { } }
        session?.release()
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun actionIntent(action: String, code: Int): PendingIntent {
        val intent = Intent(this, PlaybackService::class.java).setAction(action)
        return PendingIntent.getService(this, code, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun buildNotification(): Notification {
        val cur = Player.song
        val openIntent = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, "playback")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(cur?.title ?: "C Music")
            .setContentText(
                listOf(cur?.artist ?: "", Player.currentLyric)
                    .filter { it.isNotEmpty() }.joinToString(" · "))
            .setContentIntent(openIntent)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(Player.playing)
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_previous, "上一首",
                actionIntent(ACTION_PREV, 1)).build())
            .addAction(Notification.Action.Builder(
                if (Player.playing) android.R.drawable.ic_media_pause
                else android.R.drawable.ic_media_play,
                if (Player.playing) "暂停" else "播放",
                actionIntent(if (Player.playing) ACTION_PAUSE else ACTION_PLAY, 2)).build())
            .addAction(Notification.Action.Builder(
                android.R.drawable.ic_media_next, "下一首",
                actionIntent(ACTION_NEXT, 3)).build())
            .setStyle(Notification.MediaStyle()
                .setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(0, 1, 2))
        Player.coverBitmap?.let { builder.setLargeIcon(it) }
        return builder.build()
    }

    fun updateNotification() {
        val cur = Player.song
        session?.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, cur?.title ?: "C Music")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, cur?.artist ?: "")
            .putString(MediaMetadata.METADATA_KEY_ALBUM, cur?.album ?: "")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, (Player.duration * 1000).toLong())
            .apply { Player.coverBitmap?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
            .build())
        session?.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO)
            .setState(
                if (Player.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                (Player.position * 1000).toLong(), 1f)
            .build())
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(1, buildNotification())
    }
}

class LyricsWidgetProvider : AppWidgetProvider() {
    companion object {
        fun updateAll(ctx: Context) {
            try {
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, LyricsWidgetProvider::class.java))
                for (id in ids) updateOne(ctx, mgr, id)
            } catch (e: Exception) { }
        }

        fun updateOne(ctx: Context, mgr: AppWidgetManager, id: Int) {
            Prefs.init(ctx)
            val views = RemoteViews(ctx.packageName, R.layout.widget_lyrics)
            val cur = Player.song
            if (!Player.desktopLyrics) {
                views.setTextViewText(R.id.widget_title, "C Music")
                views.setTextViewText(R.id.widget_artist, "")
                views.setTextViewText(R.id.widget_lyric, "桌面歌词已关闭")
                views.setTextViewText(R.id.widget_next, "")
            } else {
                views.setTextViewText(R.id.widget_title, cur?.title ?: "C Music")
                views.setTextViewText(R.id.widget_artist, cur?.artist ?: "")
                views.setTextViewText(R.id.widget_lyric,
                    Player.currentLyric.ifEmpty { if (cur == null) "桌面歌词" else "♪" })
                views.setTextViewText(R.id.widget_next, Player.nextLyric)
            }
            val open = PendingIntent.getActivity(ctx, 0,
                Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(R.id.widget_title, open)
            mgr.updateAppWidget(id, views)
        }
    }

    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Prefs.init(ctx)
        for (id in ids) updateOne(ctx, mgr, id)
    }
}

class FloatingLyricsService : Service() {
    companion object { var instance: FloatingLyricsService? = null }

    private var wm: WindowManager? = null
    private var textView: TextView? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        wm = getSystemService(WindowManager::class.java)
        val tv = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
            setBackgroundColor(0x66000000)
            setPadding(28, 14, 28, 14)
            gravity = Gravity.CENTER
        }
        textView = tv
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= 26)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 120
        }
        try { wm?.addView(tv, params) } catch (e: Exception) { stopSelf() }
        update()
    }

    fun update() {
        val tv = textView ?: return
        val lyric = Player.currentLyric
        val cur = Player.song
        tv.text = when {
            !Player.floatingLyrics -> ""
            lyric.isNotEmpty() -> lyric
            cur != null -> "${cur.title} · ${cur.artist}"
            else -> ""
        }
        tv.visibility = if (tv.text.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
    }

    override fun onDestroy() {
        textView?.let { try { wm?.removeView(it) } catch (e: Exception) { } }
        if (instance === this) instance = null
        super.onDestroy()
    }
}
