package com.nahinzaman.pulsebattery.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            // Only resumes if the user previously turned the option ON AND notification permission is granted
            ScreenDrainStore.ensureInitialized(ctx)
        }
    }
}
