package com.glassplayer.tv.hub.ui

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.glassplayer.tv.R
import com.glassplayer.tv.hub.data.StreamingProvider
import com.glassplayer.tv.hub.versions.LabelLang
import com.glassplayer.tv.hub.versions.labelLangOf
import com.glassplayer.tv.hub.voice.SceneTimeLabels
import java.util.Locale

/** Localised text for view model code (toasts, status and error messages), where there is no Compose scope. */
internal fun HubViewModel.str(@StringRes id: Int, vararg args: Any?): String =
    if (args.isEmpty()) appContext.getString(id) else appContext.getString(id, *args)

/**
 * Replies to a phone are built in English whatever the TV shows: the server translates them into that
 * phone's language ([com.glassplayer.tv.hub.data.LanPageArabic]), and it only translates from English.
 */
internal fun phoneReplyContext(context: Context): Context =
    context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) })

internal fun HubViewModel.phoneStr(@StringRes id: Int, vararg args: Any?): String =
    phoneReplyContext(appContext).let { if (args.isEmpty()) it.getString(id) else it.getString(id, *args) }

/** Separator-aware label language of the UI locale, for meta lines built in view model code. */
internal fun HubViewModel.metaLang(): LabelLang = labelLangOf(appContext)

/** Plural whose only format argument is the count itself. */
internal fun HubViewModel.plural(@PluralsRes id: Int, count: Int): String =
    appContext.resources.getQuantityString(id, count, count)

/** Service brand names stay as they are; only the "All" entry is app wording. */
internal fun HubViewModel.providerName(provider: StreamingProvider): String =
    if (provider == StreamingProvider.ALL) str(R.string.home_nav_all) else provider.displayName

/** Localised wording for the scene resolver's deterministic time jumps, read when a jump is resolved. */
internal fun sceneTimeLabels(context: Context): SceneTimeLabels = SceneTimeLabels(
    start = { context.getString(R.string.home_scene_start) },
    halfway = { context.getString(R.string.home_scene_halfway, it) },
    jumpTo = { context.getString(R.string.home_scene_jump_to, it) }
)
