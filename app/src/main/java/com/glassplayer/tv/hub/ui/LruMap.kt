package com.glassplayer.tv.hub.ui

import java.util.Collections

/** Thread-safe map that drops its least recently used entry beyond [maxSize]. */
internal fun <K, V> lruMap(maxSize: Int, onEvict: (V) -> Unit = {}): MutableMap<K, V> =
    Collections.synchronizedMap(object : LinkedHashMap<K, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean {
            if (size <= maxSize) return false
            onEvict(eldest.value)
            return true
        }
    })
