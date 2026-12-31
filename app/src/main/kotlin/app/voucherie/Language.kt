package app.voucherie

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The language of the app: that of the phone, unless the user has chosen another one.
 *
 * From Android 13 on, the phone remembers the choice, and offers it in its own settings as well. On older phones, the
 * activity and everything that shows text outside of it (see [localized]) have to be told.
 */
object Language {
    /** Those with a folder of texts (values-de), also to be listed in res/xml/locales_config.xml. The first is used if none fits. */
    val AVAILABLE = listOf("en", "de")

    /** The chosen one, or null for that of the phone. */
    fun chosen(context: Context): String? =
        if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java).applicationLocales.takeIf { !it.isEmpty }?.get(0)?.language
        else Settings(context).language

    fun choose(activity: Activity, language: String?) {
        if (Build.VERSION.SDK_INT >= 33) { // which also restarts the activity
            activity.getSystemService(LocaleManager::class.java).applicationLocales = language?.let { LocaleList(locale(activity, it)) } ?: LocaleList.getEmptyLocaleList()
        } else {
            Settings(activity).language = language
            applyDefault(activity)
            activity.recreate()
        }
    }

    /** The phone's own language and region, whatever was chosen for the app. */
    fun ofPhone(context: Context): Locale =
        (if (Build.VERSION.SDK_INT >= 33) context.getSystemService(LocaleManager::class.java).systemLocales else Resources.getSystem().configuration.locales)
            .takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()

    /** Dates and numbers follow the default of the process. */
    fun applyDefault(context: Context) {
        if (Build.VERSION.SDK_INT < 33) Locale.setDefault(override(context)?.locales?.get(0) ?: ofPhone(context))
    }

    /** Keeps the choice when a phone is upgraded to Android 13. */
    fun handOver(context: Context) {
        if (Build.VERSION.SDK_INT < 33) return
        val settings = Settings(context)
        val language = settings.language ?: return
        context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList(locale(context, language))
        settings.language = null
    }

    /** What has to be different from the phone's configuration, or null if nothing. */
    fun override(context: Context): Configuration? {
        if (Build.VERSION.SDK_INT >= 33) return null
        val language = Settings(context).language ?: return null
        return Configuration().apply { setLocales(LocaleList(locale(context, language))) }
    }

    /** With the region of the phone: it decides how dates are written, and about "ss" or "ß". */
    private fun locale(context: Context, language: String) = Locale(language, ofPhone(context).country)
}

/** For texts outside of the activity, such as notifications. */
fun Context.localized(): Context = Language.override(this)?.let(::createConfigurationContext) ?: this
