package uk.tvguide

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.util.Log
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * An "On now" row on the TV's home screen: what's on now on your favourite channels (or the
 * first channels in the guide). Choosing a programme opens it in the right app.
 */
object HomeRow {
    private const val TAG = "TvGuideHomeRow"
    private const val MAX_ITEMS = 15

    fun update(context: Context, channels: List<GuideChannel>) {
        val prefs = Prefs(context)
        try {
            if (!prefs.homeRow) {
                remove(context)
                return
            }
            val helper = PreviewChannelHelper(context)
            var id = prefs.homeRowChannelId
            if (id == -1L || helper.getPreviewChannel(id) == null) {
                val channel = PreviewChannel.Builder()
                    .setDisplayName("On now")
                    .setDescription("What's on now on your channels")
                    .setAppLinkIntent(Intent(context, MainActivity::class.java))
                    .setLogo(logo(context))
                    .setInternalProviderId("on_now")
                    .build()
                id = helper.publishChannel(channel)
                prefs.homeRowChannelId = id
                TvContractCompat.requestChannelBrowsable(context, id)
            }
            context.contentResolver.delete(TvContractCompat.buildPreviewProgramsUriForChannel(id), null, null)

            val now = System.currentTimeMillis()
            val picks = channels.filter { it.favourite }.ifEmpty { channels }.filter { it.options.isNotEmpty() }
            picks.take(MAX_ITEMS).forEachIndexed { i, ch ->
                val p = ch.programmeAt(now) ?: return@forEachIndexed
                val builder = PreviewProgram.Builder()
                    .setChannelId(id)
                    .setType(TvContractCompat.PreviewPrograms.TYPE_EVENT)
                    .setTitle(p.title)
                    .setDescription("${ch.name}  ·  ${Times.range(p.start, p.end)}")
                    .setLive(true)
                    .setWeight(MAX_ITEMS - i)
                    .setInternalProviderId(ch.key)
                    .setIntent(watchIntent(context, ch.key))
                    .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_16_9)
                p.imageUrl?.let { builder.setPosterArtUri(Uri.parse(it)) }
                helper.publishPreviewProgram(builder.build())
            }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't update the home screen row", e)
        }
    }

    fun remove(context: Context) {
        val prefs = Prefs(context)
        val id = prefs.homeRowChannelId
        if (id == -1L) return
        try {
            PreviewChannelHelper(context).deletePreviewChannel(id)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't remove the home screen row", e)
        }
        prefs.homeRowChannelId = -1L
    }

    /** Opens the guide, which then starts [channelKey] in its app. */
    fun watchIntent(context: Context, channelKey: String) =
        Intent(context, MainActivity::class.java)
            .setAction("uk.tvguide.WATCH.$channelKey")
            .putExtra(MainActivity.EXTRA_WATCH, channelKey)

    /** Keeps the row up to date while the guide isn't open. */
    fun schedule(context: Context) {
        val work = PeriodicWorkRequestBuilder<HomeRowWorker>(30, TimeUnit.MINUTES).build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork("home-row", ExistingPeriodicWorkPolicy.KEEP, work)
    }

    private fun logo(context: Context): Bitmap {
        val d = context.getDrawable(R.drawable.ic_launcher)!!
        val bmp = Bitmap.createBitmap(216, 216, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, 216, 216)
        d.draw(Canvas(bmp))
        return bmp
    }
}

class HomeRowWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!Prefs(applicationContext).homeRow) return Result.success()
        return try {
            val (channels, _) = GuideLoader(applicationContext).load()
            HomeRow.update(applicationContext, channels)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }
}
