package com.dslrsync.app

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate

/**
 * Context whose resources follow the in-app language. Activities get it from AppCompat; this is
 * for code outside an activity (notifications from the download service). On Android 13+ the
 * system applies the per-app language everywhere, so the context is returned as is.
 */
fun Context.localized(): Context {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return this
    val locales = AppCompatDelegate.getApplicationLocales()
    if (locales.isEmpty) return this
    val config = Configuration(resources.configuration)
    config.setLocales(LocaleList.forLanguageTags(locales.toLanguageTags()))
    return createConfigurationContext(config)
}
