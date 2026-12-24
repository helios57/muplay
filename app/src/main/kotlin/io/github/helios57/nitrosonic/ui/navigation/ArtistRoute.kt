package io.github.helios57.nitrosonic.ui.navigation

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

/** One artist's page, as [libraryId] knows them: the server uses one artist id in all libraries. */
@Serializable
data class ArtistRoute(val libraryId: Int, val artistId: String) : NavKey
