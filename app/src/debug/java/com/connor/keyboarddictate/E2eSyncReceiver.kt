package com.connor.keyboarddictate

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Debug-only e2e hook: configures the sync server the way the Settings
 * screen would, so scenarios can point the app at the throwaway CouchDB
 * container without walking the UI. Never merged into the release APK
 * (it lives in src/debug and is declared only in the debug manifest).
 *
 *   adb shell am broadcast -a $PKG.SET_SYNC \
 *     --es url http://127.0.0.1:15984 --es user e2e \
 *     --es password e2e-sync-pw --es db float-dictate-e2e
 */
class E2eSyncReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val url = intent.getStringExtra("url") ?: return
        val user = intent.getStringExtra("user") ?: return
        val password = intent.getStringExtra("password") ?: return
        val db = intent.getStringExtra("db") ?: SettingsStore.DEFAULT_COUCH_DB
        val appContext = context.applicationContext
        SettingsStore(appContext).saveCouch(url, user, password, db)
        // Kick one sync round so the scenario does not have to wait for the
        // next ON_RESUME trigger; the scenarios poll afterwards.
        Templates.sync(appContext)
        WordReplacements.sync(appContext)
        android.util.Log.i("KeyboardDictate", "e2e: sync server configured")
    }
}
