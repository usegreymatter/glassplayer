package com.glassplayer.phone.ui

import com.glassplayer.phone.data.ContinueItem
import com.glassplayer.phone.data.LibraryRepository

class ContinueWatchingViewModel(library: LibraryRepository) :
    LoadViewModel<List<ContinueItem>>(library::continueWatching)
