package io.github.helios57.nitrosonic.media

import android.content.Context
import android.net.ConnectivityManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** What the phone can spare for audio the listener did not ask for by name. */
interface PhoneConditions {

  /** Connected, over something that does not cost by the megabyte. */
  fun isUnmetered(): Boolean

  /** Free space where the offline cache lives. */
  fun usableBytes(): Long
}

class AndroidPhoneConditions @Inject constructor(
  @ApplicationContext private val context: Context,
) : PhoneConditions {

  // Android answers "metered" when there is no connection at all, which is the answer wanted here.
  override fun isUnmetered(): Boolean =
    context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false

  override fun usableBytes(): Long = context.filesDir.usableSpace
}
