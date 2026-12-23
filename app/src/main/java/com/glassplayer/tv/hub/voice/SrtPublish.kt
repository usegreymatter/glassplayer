package com.glassplayer.tv.hub.voice

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

/** Publishes [text] to [outputFile] through a `<name>.tmp` sibling handed to [move]. */
internal fun publishSrt(
    text: String,
    outputFile: File,
    move: (source: File, target: File, atomic: Boolean) -> Unit = ::moveSrt
) {
    outputFile.parentFile?.let { parent ->
        if (!parent.exists()) parent.mkdirs()
    }
    val tmpFile = File(outputFile.parentFile, "${outputFile.name}.tmp")
    tmpFile.writeText(text, StandardCharsets.UTF_8)
    try {
        move(tmpFile, outputFile, true)
    } catch (_: IOException) {
        outputFile.writeText(text, StandardCharsets.UTF_8)
        tmpFile.delete()
    }
}

/** Renames [source] onto [target]. [atomic] is not yet honoured. */
internal fun moveSrt(source: File, target: File, atomic: Boolean) {
    if (!source.renameTo(target)) throw IOException("Could not rename ${source.name} to ${target.name}")
}
