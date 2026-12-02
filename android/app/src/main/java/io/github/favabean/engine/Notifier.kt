package io.github.favabean.engine

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import io.github.favabean.FavaApp
import io.github.favabean.MainActivity
import io.github.favabean.R
import io.github.favabean.data.Character
import io.github.favabean.data.Msg
import io.github.favabean.data.Store
import io.github.favabean.data.splitLines
import java.io.File

/** Notifications façon messagerie : photo du perso, ses messages, réponse directe depuis la notif. */
class Notifier(private val app: FavaApp) {
    companion object {
        // Le son fait partie du canal : changer le son = nouveau canal
        const val CHANNEL = "messages-v1"
        const val CHANNEL_SILENT = "messages-silent-v1"
        const val KEY_REPLY = "reply"
        const val EXTRA_CHAT = "chat"
    }

    private val nm = NotificationManagerCompat.from(app)

    fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val sound = Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${app.packageName}/${R.raw.notification}")
        val withSound = NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Messages des personnages"
            setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_COMMUNICATION_INSTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            enableVibration(true)
        }
        val silent = NotificationChannel(CHANNEL_SILENT, "Messages (sans son)", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
        }
        val m = app.getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(withSound)
        m.createNotificationChannel(silent)
    }

    private fun notifId(charId: String) = charId.hashCode()

    fun cancel(charId: String) = nm.cancel(notifId(charId))

    private fun roundAvatar(file: File?): Bitmap? {
        file ?: return null
        val src = BitmapFactory.decodeFile(file.path) ?: return null
        val size = 192
        val side = minOf(src.width, src.height)
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        val l = (src.width - side) / 2
        val t = (src.height - side) / 2
        canvas.drawBitmap(src, Rect(l, t, l + side, t + side), Rect(0, 0, size, size), paint)
        return out
    }

    private fun person(c: Character) = Person.Builder().setName(c.name).setKey(c.id).apply {
        roundAvatar(c.pfp)?.let { setIcon(IconCompat.createWithBitmap(it)) }
    }.build()

    private fun me() = Person.Builder().setName(Store.userName.ifBlank { "Moi" }).setKey("me").apply {
        roundAvatar(Store.userPfp)?.let { setIcon(IconCompat.createWithBitmap(it)) }
    }.build()

    /** Un perso a écrit et on ne regarde pas sa conversation. */
    fun messageReceived(conv: Conversation, msg: Msg) {
        if (app.isViewing(conv.id)) return
        show(conv)
    }

    /** Notification de la conversation : les derniers messages non lus du perso. */
    fun show(conv: Conversation, silent: Boolean = false) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val c = conv.character
        val who = person(c)
        val style = NotificationCompat.MessagingStyle(me())
        // Les bulles reçues depuis ton dernier message (au plus 6)
        val lastUser = conv.history.indexOfLast { it.isUser }
        val recent = conv.history.drop(lastUser + 1).filter { !it.isUser }
        val lines = recent.flatMap { m -> splitLines(m.text).map { it to (m.time * 1000).toLong() } }.takeLast(6)
        if (lines.isEmpty() && !silent) return
        for ((text, t) in lines) style.addMessage(text, t, who)
        if (silent) conv.history.lastOrNull { it.isUser }?.let { style.addMessage(it.text, (it.time * 1000).toLong(), null as Person?) }

        val open = PendingIntent.getActivity(app, notifId(c.id),
            Intent(app, MainActivity::class.java).putExtra(EXTRA_CHAT, c.id).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val replyIntent = PendingIntent.getBroadcast(app, notifId(c.id) + 1,
            Intent(app, NotificationActions::class.java).setAction("reply").putExtra(EXTRA_CHAT, c.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val readIntent = PendingIntent.getBroadcast(app, notifId(c.id) + 2,
            Intent(app, NotificationActions::class.java).setAction("read").putExtra(EXTRA_CHAT, c.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val reply = NotificationCompat.Action.Builder(R.drawable.ic_notification, "Répondre", replyIntent)
            .addRemoteInput(RemoteInput.Builder(KEY_REPLY).setLabel("Message").build())
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setAllowGeneratedReplies(true)
            .build()
        val read = NotificationCompat.Action.Builder(R.drawable.ic_notification, "Marquer comme lu", readIntent)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()

        val n = NotificationCompat.Builder(app, if (silent || !Store.sound) CHANNEL_SILENT else CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setColor(0xFF0B6BDE.toInt())
            .setStyle(style)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(silent)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .addAction(reply)
            .addAction(read)
            .apply { roundAvatar(c.pfp)?.let { setLargeIcon(it) } }
            .build()
        try {
            nm.notify(notifId(c.id), n)
        } catch (_: SecurityException) {
        }
    }
}

/** Boutons des notifications : réponse directe et « Marquer comme lu ». */
class NotificationActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as FavaApp
        val id = intent.getStringExtra(Notifier.EXTRA_CHAT) ?: return
        val conv = app.convs[id] ?: return
        when (intent.action) {
            "reply" -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.KEY_REPLY)?.toString()?.trim()
                if (!text.isNullOrEmpty()) {
                    conv.send(text)
                    conv.markRead()
                    app.notifier.show(conv, silent = true) // la notif montre ta réponse, sans re-sonner
                    // L'appli peut être fermée : un travail en arrière-plan attend la réponse du perso
                    androidx.work.WorkManager.getInstance(context).enqueue(
                        androidx.work.OneTimeWorkRequestBuilder<BackgroundWorker>().build())
                }
            }
            "read" -> conv.markRead()
        }
    }
}
