package app.bilibilisave

import android.app.Application
import app.bilibilisave.di.ServiceLocator
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade

class BiliSaveApp : Application(), SingletonImageLoader.Factory {

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.init(this)
        ServiceLocator.ensureBackgroundFill()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { ServiceLocator.httpClient }))
            }
            .crossfade(true)
            .build()
}
