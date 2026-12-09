package com.stbot

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context

class StBotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                RECORD_CHANNEL_ID,
                getString(R.string.recording_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.recording_channel_desc)
                setShowBadge(false)
            }
        )
    }

    companion object {
        const val RECORD_CHANNEL_ID = "recording"
    }
}
