package uk.tvguide

import android.content.Context
import android.util.Log
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.work.WorkManager

/**
 * Version 1.0.13 put an "On now" row on the home screen, but Google TV doesn't show rows from
 * other apps. This removes what that version left behind.
 */
object HomeRow {
    fun cleanUp(context: Context) {
        val sp = context.getSharedPreferences("tvguide", Context.MODE_PRIVATE)
        if (sp.getBoolean("home_row_cleaned", false)) return
        try {
            WorkManager.getInstance(context).cancelUniqueWork("home-row")
            val id = sp.getLong("home_row_id", -1L)
            if (id != -1L) PreviewChannelHelper(context).deletePreviewChannel(id)
        } catch (e: Exception) {
            Log.w("TvGuide", "Couldn't remove the old home screen row", e)
        }
        sp.edit().remove("home_row").remove("home_row_id").putBoolean("home_row_cleaned", true).apply()
    }
}
