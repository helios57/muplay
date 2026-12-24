package io.github.helios57.nitrosonic.settings

/** What the button that opens a section's explanation says, and what it says once it is open. */
internal fun moreAboutLabel(open: Boolean): String = if (open) "Show less" else "More about this"

/** The same with the section's name: every section has this button. The tests find it by this. */
fun moreAboutDescription(about: String, open: Boolean = false): String = "${moreAboutLabel(open)}: $about"
