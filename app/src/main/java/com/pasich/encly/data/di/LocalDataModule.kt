package com.pasich.encly.data.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import com.pasich.encly.core.di.ApplicationContext
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn

private val Context.dataStore by preferencesDataStore(
    name = "my_notes_settings",
    // Settings only, none of them secret: an unreadable file starts over with the defaults, not with a crash.
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

@ContributesTo(AppScope::class)
@BindingContainer
object LocalDataModule {

    @Provides
    @SingleIn(AppScope::class)
    fun provideDataStore(@ApplicationContext context: Context): DataStore<Preferences> = context.dataStore
}
