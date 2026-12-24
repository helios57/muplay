package io.github.helios57.nitrosonic.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import io.github.helios57.nitrosonic.castpicker.CastButton
import io.github.helios57.nitrosonic.castpicker.CastPickerSheet
import io.github.helios57.nitrosonic.castpicker.CastViewModel
import io.github.helios57.nitrosonic.book.BookPlayerScreen
import io.github.helios57.nitrosonic.book.BookScreen
import io.github.helios57.nitrosonic.book.BookshelfScreen
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.library.AlbumScreen
import io.github.helios57.nitrosonic.library.ArtistScreen
import io.github.helios57.nitrosonic.library.FolderScreen
import io.github.helios57.nitrosonic.library.LibraryScreen
import io.github.helios57.nitrosonic.library.PlaylistEditDialogs
import io.github.helios57.nitrosonic.library.PlaylistEditViewModel
import io.github.helios57.nitrosonic.library.PlaylistScreen
import io.github.helios57.nitrosonic.library.PlaylistsScreen
import io.github.helios57.nitrosonic.library.folderTitle
import io.github.helios57.nitrosonic.player.MiniPlayer
import io.github.helios57.nitrosonic.player.PlayerScreen
import io.github.helios57.nitrosonic.player.QUEUE_UNDO_LABEL
import io.github.helios57.nitrosonic.player.QUEUE_VIEW_LABEL
import io.github.helios57.nitrosonic.player.QueueFeedbackViewModel
import io.github.helios57.nitrosonic.player.QueueScreen
import io.github.helios57.nitrosonic.requests.IntegrationsPresenceViewModel
import io.github.helios57.nitrosonic.requests.IntegrationsRoute
import io.github.helios57.nitrosonic.requests.IntegrationsScreen
import io.github.helios57.nitrosonic.requests.RequestsRoute
import io.github.helios57.nitrosonic.requests.RequestsScreen
import io.github.helios57.nitrosonic.settings.SettingsScreen
import io.github.helios57.nitrosonic.setup.SetupRoute
import io.github.helios57.nitrosonic.setup.SetupScreen
import io.github.helios57.nitrosonic.ui.navigation.AlbumRoute
import io.github.helios57.nitrosonic.ui.navigation.ArtistRoute
import io.github.helios57.nitrosonic.ui.navigation.BookPlayerRoute
import io.github.helios57.nitrosonic.ui.navigation.BookRoute
import io.github.helios57.nitrosonic.ui.navigation.BookshelfRoute
import io.github.helios57.nitrosonic.ui.navigation.FolderRoute
import io.github.helios57.nitrosonic.ui.navigation.LibraryRoute
import io.github.helios57.nitrosonic.ui.navigation.PlayerRoute
import io.github.helios57.nitrosonic.ui.navigation.PlaylistFolderRoute
import io.github.helios57.nitrosonic.ui.navigation.PlaylistRoute
import io.github.helios57.nitrosonic.ui.navigation.WaveEditorRoute
import io.github.helios57.nitrosonic.ui.navigation.WavesRoute
import io.github.helios57.nitrosonic.ui.navigation.leave
import io.github.helios57.nitrosonic.ui.navigation.open
import io.github.helios57.nitrosonic.ui.navigation.openFromPlayer
import io.github.helios57.nitrosonic.ui.navigation.showPlayer
import io.github.helios57.nitrosonic.waves.WaveEditorScreen
import io.github.helios57.nitrosonic.waves.WavesScreen
import io.github.helios57.nitrosonic.ui.navigation.PlaylistsRoute
import io.github.helios57.nitrosonic.ui.navigation.QueueRoute
import io.github.helios57.nitrosonic.ui.navigation.SettingsRoute
import kotlinx.coroutines.flow.collectLatest

/**
 * The app's root composable: it decides where the app opens from stored state, then hands that
 * start key to a Navigation 3 back stack (`androidx.navigation3`, not Navigation Compose).
 *
 * Deciding the start destination is product behaviour first — before it, every launch landed on
 * setup, which made the stored credentials pointless — and, second, it is what lets a Tier 2
 * journey reach the library screen from *either* starting state with one helper, so the emulator
 * suite has no hidden dependence on which journey ran before it.
 */
@Composable
fun NitrosonicApp(
  modifier: Modifier = Modifier,
  viewModel: StartDestinationViewModel = hiltViewModel(),
) {
  val start by viewModel.startDestination.collectAsStateWithLifecycle()

  when (start) {
    StartDestination.Loading -> Unit
    StartDestination.Setup -> NitrosonicNavigation(SetupRoute, modifier)
    StartDestination.Library -> NitrosonicNavigation(LibraryRoute, modifier)
  }
}

/**
 * `onBack` pops the back stack explicitly — `NavDisplay` invokes it for both a system
 * predictive-back gesture and a plain back press, so wiring it is what makes predictive back
 * actually do something rather than merely being enabled at the manifest level (see
 * `AndroidManifest.xml`'s `enableOnBackInvokedCallback`). Spec §7 requires it and, until
 * `BrowseJourneyTest.backFromAnAlbumReturnsToTheLibraryRatherThanLeavingTheApp`, nothing asserted
 * it: replacing this lambda with `{}` left every test in both tiers green while the back gesture
 * closed the app from the album screen.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NitrosonicNavigation(
  start: NavKey,
  modifier: Modifier,
  playerDestinationViewModel: PlayerDestinationViewModel = hiltViewModel(),
) {
  val backStack = rememberNavBackStack(start)

  // **Which player opens is decided here, from `PlaybackState.isAudiobook`, and nowhere else.**
  // `:feature:book` and `:feature:player` do not depend on each other -- a feature-to-feature edge
  // is how two screens stop being able to change independently -- so `:app` is the only place that
  // can hold both keys, and this is the only expression in the app that reads `isAudiobook`.
  val isAudiobook by playerDestinationViewModel.isAudiobook.collectAsStateWithLifecycle()
  val openPlayer = { backStack.showPlayer(if (isAudiobook) BookPlayerRoute else PlayerRoute) }

  // **And corrected here once the session has answered**, which is the half that was missing.
  //
  // Every caller of `openPlayer` starts playback and opens the player in the same tap --
  // `viewModel.resume(); onOpenPlayer()` -- and the first of those two launches a coroutine. So
  // `isAudiobook` above is still describing whatever was playing *before* the tap, and the player
  // that opens is the previous item's. Measured on a device by `AudiobookResumeJourneyTest`: from a
  // cold session, tapping a book opened `PlayerScreen` (no chapters, no speed, no sleep timer), and
  // tapping a music track straight afterwards opened `BookPlayerScreen`, which renders
  // "Nothing playing" and has no transport at all -- with the mini player hidden underneath it,
  // because `NitrosonicApp` hides it on both player screens. The audiobook player was, in practice,
  // unreachable.
  //
  // A **swap of the top entry**, not a push and not a pop-then-push: the player destination shows
  // whatever the session is playing (that is why both keys are `data object`s), so the choice
  // between the two has to follow the session for the same reason the screen's contents do. It
  // fires only when a player is already on top, so navigating anywhere else is untouched, and it is
  // idempotent -- the arms are mutually exclusive and each one removes its own trigger.
  LaunchedEffect(isAudiobook) {
    val index = backStack.lastIndex
    when (backStack.lastOrNull()) {
      PlayerRoute -> if (isAudiobook) backStack[index] = BookPlayerRoute
      BookPlayerRoute -> if (!isAudiobook) backStack[index] = PlayerRoute
      else -> Unit
    }
  }

  // **One `CastViewModel`, hoisted here**, and handed to both the button and the sheet rather than
  // left to each of them to resolve for itself. `hiltViewModel()` answers against the nearest
  // `ViewModelStoreOwner`, and a `NavDisplay` entry brings its own -- so a button inside the player
  // entry and a sheet hosted out here would be two view models, two discovery passes, and a sheet
  // that never learned which speaker the button was pointing at.
  // Plan 7 Task 10. **Whether the requests destination may be on the back stack.** Its two lines live in
  // `:feature:requests` rather than in this module so that they are gated on the fast tier; see
  // `IntegrationsPresenceViewModel`.
  val presenceViewModel: IntegrationsPresenceViewModel = hiltViewModel()
  val anyIntegrationConfigured by presenceViewModel.anyConfigured.collectAsStateWithLifecycle()

  val castViewModel: CastViewModel = hiltViewModel()
  val castDeviceName by castViewModel.connectedDeviceName.collectAsStateWithLifecycle()
  // `rememberSaveable`, so a rotation with the picker open does not close it. The search is started
  // from the effect below rather than from the tap, so a restored `true` starts one too -- a
  // restored sheet over a view model that was never opened would render nothing at all.
  var pickerOpen by rememberSaveable { mutableStateOf(false) }

  LaunchedEffect(pickerOpen) {
    if (pickerOpen) castViewModel.open() else castViewModel.close()
  }

  // The requests screen of somebody who runs neither service is a screen for a feature they do not
  // have, and forgetting the last integration is done from the integrations screen -- which can have
  // the requests screen still underneath it. `null` is "not known yet", which is no reason to take a screen away.
  LaunchedEffect(anyIntegrationConfigured, RequestsRoute in backStack) {
    if (anyIntegrationConfigured == false) backStack.removeAll { it == RequestsRoute }
  }

  if (pickerOpen) {
    CastPickerSheet(onDismiss = { pickerOpen = false }, viewModel = castViewModel)
  }

  // Which section the bar lights, and whether there is any chrome at all. Both read the whole back
  // stack rather than only its top, so a player or the settings screen pushed from a section does
  // not move the highlight off it -- see `selectedTab`.
  val onScreen = backStack.lastOrNull()
  val onPlayer = onScreen == PlayerRoute || onScreen == BookPlayerRoute
  val tab = selectedTab(backStack)

  // **"Add to queue" is the one control here whose whole point is that nothing you can see
  // changes.** Without a line of confirmation it is indistinguishable from a tap that missed, so
  // every edit the queue editor actually made is reported once, with a way to go and look at it --
  // which is also how a user finds the queue screen without first opening the player.
  //
  // Hosted here rather than in a screen because the edit is started from four different screens
  // and lands in one timeline; a snackbar per screen would be four of them. `Scaffold` puts it
  // above the bottom bar, so it never covers the mini player it is talking about.
  val queueFeedback: QueueFeedbackViewModel = hiltViewModel()
  val snackbarHostState = remember { SnackbarHostState() }
  LaunchedEffect(queueFeedback) {
    // The latest edit only: a second tap replaces the message about the first instead of waiting
    // behind it.
    queueFeedback.messages.collectLatest { message ->
      val result = snackbarHostState.showSnackbar(
        message = message.text,
        // No offer to go to the queue while it is already on screen: a control that does nothing is
        // worse than no control. Taking an edit back is offered wherever it can be.
        actionLabel = when {
          message.undo != null -> QUEUE_UNDO_LABEL
          backStack.lastOrNull() == QueueRoute -> null
          else -> QUEUE_VIEW_LABEL
        },
        withDismissAction = true,
        // Said, because a snackbar with an action otherwise stays until somebody dismisses it.
        duration = SnackbarDuration.Long,
      )
      // `open` does nothing when the queue is on top: the snackbar outlives the frame it was posted
      // from, and the user can get there by other means while it is up.
      if (result == SnackbarResult.ActionPerformed) {
        val undo = message.undo
        if (undo != null) queueFeedback.undo(undo) else backStack.open(QueueRoute)
      }
    }
  }

  // A speaker that failed while the picker is closed. Opening the picker withdraws the notice, and
  // with it this effect and its snackbar: the sheet says the same thing itself.
  val castNotice by castViewModel.notice.collectAsStateWithLifecycle()
  LaunchedEffect(castNotice) {
    val message = castNotice ?: return@LaunchedEffect
    snackbarHostState.showSnackbar(
      message = message,
      withDismissAction = true,
      duration = SnackbarDuration.Long,
    )
    castViewModel.noticeShown()
  }

  // One for all screens, for the reason the queue's messages are hosted here: a song is added to a
  // playlist from five of them, and there is one sheet.
  val playlistEditor: PlaylistEditViewModel = hiltViewModel()
  LaunchedEffect(playlistEditor) {
    playlistEditor.messages.collectLatest { message ->
      snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
    }
  }
  LaunchedEffect(playlistEditor) {
    playlistEditor.deleted.collect { id -> backStack.removeAll { it == PlaylistRoute(id) } }
  }
  PlaylistEditDialogs(playlistEditor)

  Scaffold(
    modifier = modifier,
    snackbarHost = { SnackbarHost(snackbarHostState) },
    topBar = {
      // **Only on a section's own screens**, not on album, book, player or settings -- those four
      // draw their own headers, and a second title bar above one is two answers to "where am I".
      // A nested folder is the exception that proves it: it has no header of its own, and its own
      // name is the only thing that says which folder is open.
      val folder = (onScreen as? FolderRoute)?.path ?: (onScreen as? PlaylistFolderRoute)?.path
      val sectionRoot = onScreen == LibraryRoute || onScreen == PlaylistsRoute ||
        onScreen == BookshelfRoute || onScreen == WavesRoute || folder != null
      if (tab != null && sectionRoot) {
        TopAppBar(
          title = {
            // `folderTitle`, not a second copy of its arithmetic: the same title is computed
            // inside `folderContent` from the listing, and two derivations of one string drift.
            Text(text = if (folder != null) folderTitle(folder) else tab.label)
          },
          navigationIcon = {
            // Only inside a folder -- `offersBackUp` owns that decision and is held to it on the
            // JVM tier. It is the one screen this bar draws that has somewhere above it *and* no
            // header of its own, so before this a user three folders deep could see no way out of
            // them. System back always worked; nothing on the screen said so.
            if (offersBackUp(onScreen)) {
              IconButton(onClick = { onScreen?.let(backStack::leave) }) {
                Icon(
                  imageVector = NitrosonicIcons.ArrowBack,
                  contentDescription = BACK_LABEL,
                  modifier = Modifier.size(NitrosonicSpacing.xl),
                )
              }
            }
          },
          actions = {
            CastButton(onClick = { pickerOpen = true }, viewModel = castViewModel)
            // Out of the library screen's button row, where it sat between Refresh and a card
            // opening the bookshelf. Settings is not a library action and never was.
            IconButton(onClick = { backStack.open(SettingsRoute) }) {
              Icon(
                imageVector = NitrosonicIcons.Settings,
                contentDescription = SETTINGS_LABEL,
                modifier = Modifier.size(NitrosonicSpacing.xl),
              )
            }
          },
        )
      }
    },
    bottomBar = {
      // **Around the `NavDisplay`, not inside a destination.** A mini player that lived in the
      // library entry would be torn down and rebuilt on every navigation, and would simply not
      // exist on the album screen -- so the one control that gets a user back to what is playing
      // would vanish exactly where they went looking for it.
      //
      // Hidden on the player screen itself: a mini player under a full player is two controls for
      // one thing, and the top one wins by accident.
      //
      // `MiniPlayer` renders nothing at all when nothing is playing, so this bar takes no space
      // before the first track -- that decision is the composable's, not this call site's.
      //
      // Hidden on **both** player screens. The audiobook player is a second full player, so the
      // "two controls for one thing, and the top one wins by accident" the paragraph above
      // describes applies to it identically.
      //
      // The navigation bar sits **under** the mini player, so the bar the thumb rests on is the one
      // that never changes and the now-playing strip floats above it. Both are hidden on a player
      // screen: that screen is the destination, and a bar offering to leave it competes with its
      // own back gesture.
      Column {
        if (!onPlayer) {
          MiniPlayer(onOpenPlayer = { openPlayer() })
        }
        if (tab != null && !onPlayer) {
          NavigationBar {
            TopLevelDestination.entries.forEach { destination ->
              NavigationBarItem(
                selected = destination == tab,
                onClick = {
                  // Rebuilt, not pushed -- see `stackFor`. Re-tapping the section you are already
                  // in returns to its root, which is what every other Android app does and is the
                  // only way back out of six nested folders in one tap.
                  backStack.clear()
                  stackFor(destination).forEach(backStack::add)
                },
                // A handle for the journeys, and a necessary one rather than a convenience.
                // `NavigationBarItem` sets `Selected` and carries its label as text, which is
                // exactly the shape `StoreScreenshotsTest` uses to find the library chips and to
                // read the browse list -- so without a way to tell a tab from a chip, four tabs
                // become four libraries and four album titles. See `NAV_TAB_TAG_PREFIX`.
                modifier = Modifier.testTag(NAV_TAB_TAG_PREFIX + destination.name),
                icon = {
                  Icon(
                    imageVector = destination.icon,
                    contentDescription = null,
                    modifier = Modifier.size(NitrosonicSpacing.xl),
                  )
                },
                label = { TabLabel(destination.label) },
              )
            }
          }
        }
      }
    },
  ) { padding ->
    NavDisplay(
      backStack = backStack,
      onBack = { backStack.removeLastOrNull() },
      modifier = Modifier.padding(padding),
      entryProvider = entryProvider {
        entry<SetupRoute> {
          SetupScreen(
            onSetupComplete = {
              // Replace rather than push: going "back" into setup after finishing it would offer
              // to re-enter credentials the app already has.
              backStack.clear()
              backStack.open(LibraryRoute)
            },
          )
        }
        entry<LibraryRoute> {
          LibraryScreen(
            onAlbumClick = { albumId -> backStack.open(AlbumRoute(albumId)) },
            onOpenPlayer = { openPlayer() },
            onOpenArtist = { library, artist -> backStack.open(ArtistRoute(library, artist)) },
            onAddToPlaylist = playlistEditor::askWhere,
            onBookClick = { bookId -> backStack.open(BookRoute(bookId)) },
          )
        }
        // `route.albumId`, not the brief's parameterless `AlbumScreen()`: Task 9's own fix round
        // established that Navigation 3 populates no `SavedStateHandle` argument for a `NavKey`'s
        // properties, so the key's id is passed as an ordinary parameter. See `AlbumScreen`'s doc.
        entry<AlbumRoute> { route ->
          AlbumScreen(
            albumId = route.albumId,
            onBack = { backStack.leave(route) },
            onOpenPlayer = { openPlayer() },
            onOpenArtist = { library, artist -> backStack.open(ArtistRoute(library, artist)) },
            onAddToPlaylist = playlistEditor::askWhere,
          )
        }
        entry<ArtistRoute> { route ->
          ArtistScreen(
            libraryId = route.libraryId,
            artistId = route.artistId,
            onBack = { backStack.leave(route) },
            onOpenAlbum = { backStack.open(AlbumRoute(it)) },
            onOpenBook = { backStack.open(BookRoute(it)) },
            onOpenPlayer = { openPlayer() },
            onAddToPlaylist = playlistEditor::askWhere,
          )
        }
        entry<PlayerRoute> {
          PlayerScreen(
            onBack = { backStack.leave(PlayerRoute) },
            onOpenQueue = { backStack.open(QueueRoute) },
            onOpenAlbum = { albumId -> backStack.openFromPlayer(AlbumRoute(albumId)) },
            onOpenArtist = { libraryId, artistId ->
              backStack.openFromPlayer(ArtistRoute(libraryId, artistId))
            },
            castDeviceName = castDeviceName,
            castButton = {
              CastButton(onClick = { pickerOpen = true }, viewModel = castViewModel)
            },
          )
        }
        // Pushed on top of the player rather than replacing it, so back returns to what is
        // playing. The mini player is deliberately visible underneath -- `onPlayer` above is false
        // for this route -- because the queue is the one screen where "what is playing right now" and "what
        // plays next" are two different questions a user is holding at the same time.
        entry<QueueRoute> { QueueScreen(onBack = { backStack.leave(QueueRoute) }) }
        // These three bodies are each **one statement on one line**, which is a coverage decision
        // and not a style one. `:app`'s only floor is a BUNDLE LINE 0.90 over merged JVM +
        // instrumented data, and nothing navigates to these three destinations until Plan 4 Task
        // 10's journeys exist -- so every line inside these lambdas is a line that floor counts
        // and cannot cover. The `entry<...>` lines themselves run on every composition and are
        // fine; it is only the bodies. See the note on `:app`'s entry in the root build script.
        // Folders. One entry serves every depth -- the key carries the path -- so descending is a
        // push and the system back gesture is what walks back up. See `FolderRoute`.
        entry<FolderRoute> { route ->
          FolderScreen(
            path = route.path,
            onOpenFolder = { backStack.open(FolderRoute(it)) },
            onOpenPlayer = { openPlayer() },
            onAddToPlaylist = playlistEditor::askWhere,
          )
        }
        entry<PlaylistsRoute> {
          PlaylistsScreen(
            folder = "",
            onOpenFolder = { backStack.open(PlaylistFolderRoute(it)) },
            onOpenPlaylist = { backStack.open(PlaylistRoute(it)) },
            onNewPlaylist = { playlistEditor.askNewName(emptyList()) },
          )
        }
        entry<PlaylistFolderRoute> { route ->
          PlaylistsScreen(
            folder = route.path,
            onOpenFolder = { backStack.open(PlaylistFolderRoute(it)) },
            onOpenPlaylist = { backStack.open(PlaylistRoute(it)) },
            onNewPlaylist = { playlistEditor.askNewName(emptyList(), route.path) },
          )
        }
        entry<PlaylistRoute> { route ->
          PlaylistScreen(
            playlistId = route.playlistId,
            onBack = { backStack.leave(route) },
            onOpenPlayer = { openPlayer() },
            onAddToPlaylist = playlistEditor::askWhere,
            editor = playlistEditor,
          )
        }
        entry<BookshelfRoute> {
          BookshelfScreen(onBookClick = { backStack.open(BookRoute(it)) }, onOpenPlayer = { openPlayer() })
        }
        // `route.bookId`, for the reason `entry<AlbumRoute>` above passes `route.albumId`:
        // Navigation 3 populates no `SavedStateHandle` argument from a key's own properties.
        entry<BookRoute> { route ->
          BookScreen(
            bookId = route.bookId,
            onBack = { backStack.leave(route) },
            onOpenPlayer = { openPlayer() },
          )
        }
        entry<BookPlayerRoute> {
          BookPlayerScreen(
            onBack = { backStack.leave(BookPlayerRoute) },
            castDeviceName = castDeviceName,
            castButton = {
              CastButton(onClick = { pickerOpen = true }, viewModel = castViewModel)
            },
          )
        }
        entry<WavesRoute> { WavesScreen(onEdit = { backStack.open(WaveEditorRoute(it)) }) }
        // A duplicate replaces the editor it was made from rather than stacking on it: back from the
        // copy goes to the list, which now shows both.
        entry<WaveEditorRoute> { route ->
          WaveEditorScreen(
            profileId = route.profileId,
            onDone = { backStack.leave(route) },
            onOpen = { id ->
              backStack.leave(route)
              backStack.open(WaveEditorRoute(id))
            },
          )
        }
        entry<SettingsRoute> {
          SettingsScreen(
            onBack = { backStack.leave(SettingsRoute) },
            onNavigate = { key ->
              // **`SetupRoute` is a restart, not a push**, and `:app` is the only thing that can
              // make it one -- a section composed inside `:feature:settings` is handed
              // `(NavKey) -> Unit` and nothing else, which is the point of that slot.
              //
              // `ServerSection` reaches here after signing out, i.e. after the credentials the
              // library and player screens underneath are built on have been destroyed. Pushing
              // setup on top of them would leave a back gesture landing on a browse screen with no
              // server, and a restored back stack would do the same without any gesture at all.
              if (key == SetupRoute) {
                backStack.clear()
                backStack.open(SetupRoute)
              } else {
                backStack.open(key)
              }
            },
          )
        }
        // Plan 7 Task 10. Always registered: a user has to be able to turn the feature on, and this
        // screen is the only thing that can. It is reached from the one always-present settings row,
        // which `:feature:requests` contributes into `:feature:settings`'s slot -- so nothing here
        // names it and deleting that module takes the row away with it.
        entry<IntegrationsRoute> { IntegrationsScreen(onBack = { backStack.leave(IntegrationsRoute) }) }
        // **Always registered, and taken off the back stack when nothing is configured** -- by the
        // effect above. It used to be registered only then, and `NavDisplay` throws for a key
        // without an entry: coming back to this screen after the system had killed the process was a
        // crash, because the back stack is restored before the store has said what is configured.
        // Until the effect runs, a user without an integration sees only the screen's header.
        entry<RequestsRoute> {
          RequestsScreen(
            onBack = { backStack.leave(RequestsRoute) },
            onOpenAlbum = { backStack.open(AlbumRoute(it)) },
          )
        }
      },
    )
  }
}

/** The top bar's settings control. Its own name, because the icon carries no text. */
private const val SETTINGS_LABEL = "Settings"

/**
 * The top bar's back control, on a nested folder.
 *
 * `internal` and not private: `:app`'s journeys find it by this name, and a retyped copy in a test
 * goes on passing after the bar stops saying it -- the mechanism `AlbumScreen`'s `NOT_FOUND_LABEL`
 * records at length. "Up" rather than "Back" because that is what it does: it climbs one folder,
 * which on a nested path is not always where the user came from.
 */
internal const val BACK_LABEL = "Up one folder"

/**
 * A tab's name, on one line whatever the text size. Five of them share the width of a phone, and past
 * [MAX_TAB_FONT_SCALE] the longest broke inside the word and its neighbours touched.
 */
@Composable
private fun TabLabel(text: String) {
  val density = LocalDensity.current
  val capped = Density(density.density, density.fontScale.coerceAtMost(MAX_TAB_FONT_SCALE))
  CompositionLocalProvider(LocalDensity provides capped) {
    Text(text = text, maxLines = 1, softWrap = false)
  }
}

private const val MAX_TAB_FONT_SCALE = 1.2f

/**
 * The prefix on every navigation bar tab's test tag, followed by the [TopLevelDestination] name.
 *
 * `internal` so `:app`'s own instrumented tests can filter the bar out of a text or `Selected`
 * sweep. This is the navigation bar's version of `MiniPlayer`'s `"Now playing"` content
 * description: chrome that sits on every browse screen and carries text of its own, which any
 * matcher over the screen underneath will otherwise read as content. `JourneyNavigation`'s
 * `notTheMiniPlayer` records what that costs when it is missing.
 */
internal const val NAV_TAB_TAG_PREFIX = "nav:tab:"
