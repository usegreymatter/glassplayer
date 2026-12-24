package com.glassplayer.tv.hub.data

import android.os.Handler
import android.os.Looper
import java.io.File
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Where a store's follower runs. It belongs to the listening store, so announcing needs no Android. */
internal fun interface FollowerThread {
    fun run(follower: () -> Unit)

    companion object {
        /** On the announcing thread, at once: a store with no screen behind it. */
        val Caller = FollowerThread { follower -> follower() }

        /** On the main thread, at once when already there. */
        val Main = FollowerThread { follower ->
            val main = Looper.getMainLooper()
            if (Looper.myLooper() == main) follower() else Handler(main).post(follower)
        }
    }
}

/*
 * The active profile and the profile index are device-wide, but each activity has its own store and view model.
 * Every change one store makes is announced to the others over the same index.
 */
internal object ProfileChanges {
    private class Member(val index: String, val store: WeakReference<ProfileStore>)

    private val members = ArrayList<Member>()
    private val _revision = MutableStateFlow(0L)

    /** Moves on every announced change and on [revalidate]: whatever holds a copy of the viewer reads it again. */
    val revision: StateFlow<Long> = _revision

    fun revalidate() = _revision.update { it + 1 }

    /** Held weakly: a store nobody else holds stops hearing. */
    @Synchronized
    fun join(index: File, store: ProfileStore) {
        members.removeAll { it.store.get().let { held -> held == null || held === store } }
        members.add(Member(index.absolutePath, WeakReference(store)))
    }

    fun announce(index: File, source: ProfileStore) {
        revalidate()
        val others = synchronized(this) {
            members.filter { it.index == index.absolutePath }.mapNotNull { it.store.get() }.filter { it !== source }
        }
        others.forEach { store -> store.onOtherChange?.let { store.followerThread.run(it) } }
    }
}
