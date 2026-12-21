package com.glassplayer.tv.hub.versions

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration

/** The label language of the UI locale in [context]; what [joinMeta] and the version labels key off. */
internal fun labelLangOf(context: Context): LabelLang =
    LabelLang.of(context.resources.configuration.locales.get(0)?.toLanguageTag())

/** [listSeparator] for code that has the display [locale] but no Context (track labels, sheet rows, settings values). */
internal fun listSeparatorFor(locale: java.util.Locale, wide: Boolean = false): String =
    listSeparator(LabelLang.of(locale.toLanguageTag()), wide)

/** [labelLangOf] for composables; follows the configuration, so a locale change recomposes the meta lines. */
@Composable
internal fun rememberLabelLang(): LabelLang =
    LabelLang.of(LocalConfiguration.current.locales.get(0)?.toLanguageTag())

/** [VersionLabels.countText] for [n] in the current UI label language (Arabic gets the LTR-isolated numeral). */
@Composable
internal fun rememberCountText(n: Int): String = VersionLabels.countText(n, rememberLabelLang())

/** Player launch subtitle: season+episode tags (plus title if present) joined, else the episode title, else null. */
internal fun episodeSubtitleLine(seasonTag: String?, episodeTag: String?, epTitle: String?, lang: LabelLang): String? =
    if (seasonTag != null && episodeTag != null) joinMeta(listOfNotNull(seasonTag, episodeTag, epTitle), lang) else epTitle
