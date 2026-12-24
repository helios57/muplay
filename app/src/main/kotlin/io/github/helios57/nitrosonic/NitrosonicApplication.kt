package io.github.helios57.nitrosonic

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import dagger.hilt.android.HiltAndroidApp
import io.github.helios57.nitrosonic.database.PlacesImport
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Builds Coil's image loader explicitly rather than relying on service-loader discovery of the
 * network fetcher: a missing fetcher fails as "the image just never appears", which is the
 * hardest possible failure to diagnose from a screenshot.
 */
@HiltAndroidApp
class NitrosonicApplication : Application(), SingletonImageLoader.Factory {

  @Inject lateinit var placesImport: PlacesImport

  /** At every start until it has worked once, which costs one question to the package manager. */
  override fun onCreate() {
    super.onCreate()
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch { placesImport.importOnce() }
  }

  private val covers by lazy { OkHttpClient.Builder().addInterceptor(ImagesOnly).build() }

  override fun newImageLoader(context: PlatformContext): ImageLoader =
    ImageLoader.Builder(context)
      .components { add(OkHttpNetworkFetcherFactory(callFactory = { covers })) }
      .build()
}
