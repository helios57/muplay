package io.github.helios57.nitrosonic.book

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.helios57.nitrosonic.designsystem.component.FastScrollBar
import io.github.helios57.nitrosonic.designsystem.component.Message
import io.github.helios57.nitrosonic.designsystem.component.fastScrollBuckets
import io.github.helios57.nitrosonic.designsystem.component.listIndexOf
import io.github.helios57.nitrosonic.designsystem.component.offersFastScroll
import io.github.helios57.nitrosonic.designsystem.theme.BookVoice
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicIcons
import io.github.helios57.nitrosonic.designsystem.theme.NitrosonicSpacing
import io.github.helios57.nitrosonic.model.ShelfSort
import kotlinx.coroutines.launch

/**
 * The audiobook shelf: what the listener is part-way through, then everything else.
 *
 * **A shelf of objects rather than a list of strings**, which is the one job this screen has. Each
 * book is a card on its own surface with a rounded cover, its title above its author, and -- for a
 * book that has been started -- a thick progress bar in the audiobook colour with "how much is
 * left" beside it. Before this pass the rows were a cover, three `Text`s at three sizes and a
 * hairline indicator, all flush against the page, and the answer to "where am I in this" was a
 * sentence you had to read.
 *
 * The two headings are eyebrows: sentence case, `labelMedium`, wide tracking, in the muted colour,
 * over a hairline rule. **Not** `text.uppercase()` -- `Continue listening` and `Books` are this
 * feature's contract with its journeys (see `BookLabels.kt`), and transforming the string would
 * break every finder while a screen reader spelled the result out. Tracking buys the same effect
 * and changes no character.
 *
 * Split into a stateful entry point and a **stateless** `BookshelfContent`, the shape every screen
 * in this codebase uses, and here it is what would let a Compose test render the shelf without
 * Hilt. `internal` rather than `private` for exactly that reason -- see `PlayerScreen`.
 */
@Composable
fun BookshelfScreen(
  onBookClick: (String) -> Unit,
  onOpenPlayer: () -> Unit,
  modifier: Modifier = Modifier,
  viewModel: BookshelfViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  BookshelfContent(
    state = state,
    onBookClick = onBookClick,
    // Play first, then navigate -- the order `LibraryScreen` records for its own shuffle rows:
    // navigating away first is what lets `stateIn(WhileSubscribed)` drop the state the resume
    // is being read out of.
    onResume = { bookId ->
      viewModel.resume(bookId)
      onOpenPlayer()
    },
    onSort = viewModel::setSort,
    onFilter = viewModel::setFilter,
    coverArtUrl = viewModel::coverArtUrl,
    modifier = modifier,
  )
}

@Composable
internal fun BookshelfContent(
  state: BookshelfUiState,
  onBookClick: (String) -> Unit,
  onResume: (String) -> Unit,
  onSort: (ShelfSort) -> Unit,
  onFilter: (ShelfFilter) -> Unit,
  coverArtUrl: suspend (String, Int) -> String,
  modifier: Modifier = Modifier,
) {
  BookVoice {
    when (state) {
      BookshelfUiState.Loading -> Centred(modifier) { Message(text = LOADING_BOOKS_LABEL, loading = true) }
      BookshelfUiState.Empty -> Centred(modifier) { Message(text = NO_BOOKS_LABEL) }
      is BookshelfUiState.Content -> {
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val buckets = remember(state.indexLabels) { fastScrollBuckets(state.indexLabels) }
        val showsIndex = offersFastScroll(state.rest.size, buckets)
        Box(modifier = modifier.fillMaxSize()) {
          LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
              horizontal = NitrosonicSpacing.lg,
              vertical = NitrosonicSpacing.md,
            ),
            verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
          ) {
            // Every item has a key. The list holds on to the first one on screen by its key, so a
            // new order or filter leaves the control that asked for it under the finger.
            if (state.offersFilter) {
              item(key = "filter") { FilterChips(chosen = state.filter, onFilter = onFilter) }
            }
            // Both headers are conditional, and both conditions are real: a listener who has
            // started everything has no second group, and one who has started nothing has no
            // first. A header over an empty list is a heading for nothing.
            if (state.continueListening.isNotEmpty()) {
              item(key = "continue") { SectionHeader(CONTINUE_LISTENING_LABEL) }
              items(state.continueListening, key = { it.book.bookId }) { row ->
                BookRow(row, onBookClick, onResume, coverArtUrl)
              }
            }
            if (state.rest.isNotEmpty()) {
              item(key = "books") {
                SectionHeader(BOOKSHELF_TITLE) {
                  if (state.offersFilter) {
                    SortButton(
                      sort = state.sort,
                      onSort = onSort,
                      // The index lies over the right edge of the list, and this is there too.
                      modifier = if (showsIndex) Modifier.padding(end = NitrosonicSpacing.lg) else Modifier,
                    )
                  }
                }
              }
              items(state.rest, key = { it.book.bookId }) { row ->
                BookRow(row, onBookClick, onResume, coverArtUrl)
              }
            } else if (state.continueListening.isEmpty()) {
              // With the chips still above it, which are the way out.
              item(key = "nothing") { Message(text = NOTHING_IN_FILTER_LABEL) }
            }
          }
          // Over the second group only, and that is the whole shelf's order being honest about
          // itself: what is above it is ordered by when it was last heard. In `ShelfSort.RECENT`
          // the second group is A-Z too, up to the finished books at its end, which are ordered by
          // date -- `offersFastScroll` sees that and withdraws the bar. Sorted by title or author
          // it always holds.
          FastScrollBar(
            buckets = buckets,
            itemCount = state.rest.size,
            onBucketSelected = { bucket ->
              scope.launch {
                listState.scrollToItem(
                  listIndexOf(bucket, listState.layoutInfo.totalItemsCount, state.rest.size),
                )
              }
            },
            modifier = Modifier.align(Alignment.CenterEnd),
          )
        }
      }
    }
  }
}

/** Which books are on the shelf. Wraps, as `LibraryChips` does and for the same reason. */
@Composable
private fun FilterChips(chosen: ShelfFilter, onFilter: (ShelfFilter) -> Unit) {
  FlowRow(
    horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
    verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm),
    modifier = Modifier.fillMaxWidth(),
  ) {
    ShelfFilter.entries.forEach { filter ->
      FilterChip(
        selected = filter == chosen,
        onClick = { onFilter(filter) },
        label = { Text(filter.label) },
        colors = bookChipColors(),
      )
    }
  }
}

/** The order of the books under it. Says the order it is in, and opens the others. */
@Composable
private fun SortButton(sort: ShelfSort, onSort: (ShelfSort) -> Unit, modifier: Modifier = Modifier) {
  var open by remember { mutableStateOf(false) }
  Box(modifier = modifier) {
    TextButton(
      onClick = { open = true },
      modifier = Modifier.semantics { contentDescription = sortLabel(sort) },
    ) {
      Text(sort.label)
      Icon(
        NitrosonicIcons.ArrowDown,
        contentDescription = null,
        modifier = Modifier.padding(start = NitrosonicSpacing.xs).size(INLINE_GLYPH_DP.dp),
      )
    }
    DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
      ShelfSort.entries.forEach { choice ->
        DropdownMenuItem(
          text = { Text(choice.label) },
          onClick = {
            open = false
            onSort(choice)
          },
          modifier = Modifier.semantics { selected = choice == sort },
        )
      }
    }
  }
}

/**
 * Loading, and "no audiobooks yet", in the middle of an otherwise empty screen.
 *
 * The sentence is `:core:designsystem`'s [Message] now -- one component for every "nothing here",
 * "still loading" and "that did not work" in this app, rather than a bare `Text` per screen. What
 * stays here is the *vertical* centring: `Message` centres its own content horizontally and takes
 * no position on the page, so a caller that wants it in the middle of a full screen says so.
 */
@Composable
private fun Centred(modifier: Modifier, content: @Composable () -> Unit) {
  Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

/**
 * An eyebrow: sentence case, `labelMedium`'s wide tracking, muted -- **over the hairline rule this
 * file's own header has always described.**
 *
 * The rule did not exist. The KDoc above said "over a hairline rule" through two passes while
 * `SectionHeader` drew a `Text` and nothing else, which is exactly the drift this repository keeps
 * catching in its own comments: prose describing something absent reads, to the next person, as
 * something they have already got. Drawing it is the cheaper of the two fixes and the better one --
 * it is what makes `Continue listening` read as a division of the shelf rather than as one more
 * small grey line above a card.
 *
 * [Dp.Hairline] rather than `DividerDefaults.Thickness`: a true one-pixel line at any density, which
 * at `outlineVariant` is a seam rather than a border. A 1dp rule here reads as a table.
 */
@Composable
private fun SectionHeader(text: String, trailing: @Composable () -> Unit = {}) {
  Column(
    modifier = Modifier.padding(top = NitrosonicSpacing.lg, bottom = NitrosonicSpacing.sm),
    verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
          .weight(1f)
          .padding(start = NitrosonicSpacing.xs)
          // The two groups are what this screen is: a screen reader should be able to jump between
          // them the way a sighted listener jumps between the two rules.
          .semantics { heading() },
      )
      trailing()
    }
    HorizontalDivider(
      thickness = Dp.Hairline,
      color = MaterialTheme.colorScheme.outlineVariant,
    )
  }
}

@Composable
private fun BookRow(
  row: ShelfRow,
  onBookClick: (String) -> Unit,
  onResume: (String) -> Unit,
  coverArtUrl: suspend (String, Int) -> String,
) {
  val book = row.book
  // `Surface` for the card, and the click on the `Row` inside it rather than on the `Surface`
  // itself. That is a semantics decision, not a style one: `Surface(onClick = ...)` merges its
  // descendants, which would fold each row's title, author, time-left and `Resume` into one node
  // and change what every finder in `BookshelfContentTest` resolves to. `Modifier.clickable` does
  // not merge, so the tree this shelf presents is exactly the one it presented before the design
  // pass.
  Surface(
    shape = MaterialTheme.shapes.medium,
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    modifier = Modifier.fillMaxWidth(),
  ) {
    Row(
      modifier = Modifier
        .clickable { onBookClick(book.bookId) }
        .padding(NitrosonicSpacing.md),
      horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.md),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      BookCover(
        coverArtId = book.coverArtId,
        sizePx = COVER_THUMBNAIL_PX,
        // Null: the row already renders the title, and a cover carrying the same string would make
        // an `onNodeWithContentDescription` in a journey ambiguous and read the book out twice.
        // `MiniPlayer` makes the same call for the same reason.
        contentDescription = null,
        urlProvider = coverArtUrl,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.size(COVER_THUMBNAIL_DP.dp),
      )
      Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(NitrosonicSpacing.xs),
      ) {
        Text(
          text = book.title,
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = TITLE_LINES,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text = book.author,
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        // Only for a book that has been started. A progress bar at zero and "under a minute left"
        // on every unopened book turns the shelf into a wall of identical rectangles.
        if (book.hasStarted) {
          LinearProgressIndicator(
            // `.toFloat()`: `BookSummary.progressFraction` is a `Double`, and the plan's listing
            // passed it straight in. It is a Double because it is derived from two `Long`s and
            // narrowing at the source would lose the distinction between 0.0 and "not quite 0".
            progress = { book.progressFraction.toFloat() },
            color = MaterialTheme.colorScheme.tertiary,
            // `outlineVariant`, not `surfaceVariant`: see BookPlayerScreen's progress bar for the numbers.
            trackColor = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = NitrosonicSpacing.xs)
              .height(PROGRESS_HEIGHT_DP.dp),
          )
        }
        // On its own condition: a book marked as finished by hand was never started.
        row.remainingLabel?.let { remaining ->
          Row(horizontalArrangement = Arrangement.spacedBy(NitrosonicSpacing.sm)) {
            row.percentLabel?.let { ProgressText(it) }
            ProgressText(remaining)
          }
        }
      }
      // Not on a finished book: `Resume` there replays the last seconds of the last file. Its own
      // screen offers `Listen again` instead.
      if (book.hasStarted && !book.isFinished) {
        // Icon **and** text. The glyph is what makes the shelf scannable; the word is what a
        // journey finds and what makes the action unambiguous for anyone who has not met the
        // glyph before. `RESUME_LABEL` is unchanged and is still this button's text.
        FilledTonalButton(
          onClick = { onResume(book.bookId) },
          // `tertiaryContainer`, not `FilledTonalButton`'s default `secondaryContainer`. The
          // palette's thesis is that `primary`/`secondary` are the music voice and `tertiary` the
          // audiobook one; the most-pressed control on the audiobook shelf was speaking the wrong
          // one, purely because nobody had named a colour.
          colors = ButtonDefaults.filledTonalButtonColors(
            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
          ),
          contentPadding = PaddingValues(
            horizontal = NitrosonicSpacing.md,
            vertical = NitrosonicSpacing.sm,
          ),
        ) {
          Icon(
            NitrosonicIcons.Play,
            contentDescription = null,
            modifier = Modifier.size(INLINE_GLYPH_DP.dp),
          )
          Text(RESUME_LABEL, modifier = Modifier.padding(start = NitrosonicSpacing.sm))
        }
      }
    }
  }
}

@Composable
private fun ProgressText(text: String) {
  Text(
    text = text,
    style = MaterialTheme.typography.labelSmall,
    color = MaterialTheme.colorScheme.tertiary,
  )
}

/** What the shelf asks the server for. Matches `LibraryScreen`'s album thumbnails. */
private const val COVER_THUMBNAIL_PX = 128
private const val COVER_THUMBNAIL_DP = 64
private const val TITLE_LINES = 2
private const val PROGRESS_HEIGHT_DP = 5
private const val INLINE_GLYPH_DP = 16
