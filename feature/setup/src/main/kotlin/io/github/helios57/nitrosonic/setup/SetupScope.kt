package io.github.helios57.nitrosonic.setup

import javax.inject.Qualifier

/**
 * The scope [ServerSection]'s sign-out and [LibrariesSection]'s answers run on.
 *
 * Its own qualifier rather than a shared application scope, for the reason `@CastPickerScope` is
 * its own: a scope named by two features is a scope neither of them can reason about the lifetime
 * of. Both writes are made by a gesture that may leave the screen, and must not be lost with it.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SetupScope
