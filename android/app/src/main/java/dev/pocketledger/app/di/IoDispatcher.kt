package dev.pocketledger.app.di

import javax.inject.Qualifier

/**
 * Disk and Play services work. Qualified rather than bound bare, so that phase 3's Room writes and
 * phase 4's sync can be given a different dispatcher without silently rebinding this one.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher
