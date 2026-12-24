package io.github.helios57.nitrosonic.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** One folder of playlists, see `PlaylistFolders`. A key for each, as [FolderRoute] has. */
@Serializable
data class PlaylistFolderRoute(val path: String) : NavKey
