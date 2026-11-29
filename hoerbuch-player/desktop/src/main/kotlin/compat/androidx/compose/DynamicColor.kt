package androidx.compose.material3

import android.content.Context

/** Android 12's wallpaper colours do not exist on the desktop (the setting is hidden there). */
fun dynamicDarkColorScheme(context: Context): ColorScheme = darkColorScheme()

fun dynamicLightColorScheme(context: Context): ColorScheme = lightColorScheme()
