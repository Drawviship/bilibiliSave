package app.bilibilisave

import android.app.Application
import app.bilibilisave.core.net.NetworkMonitor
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
        NetworkMonitor.init(this)
        ServiceLocator.ensureBackgroundFill()
        // Evicted bytes and playback-only writes otherwise pile up invisibly, making "已用" on
        // the cache screen disagree with what the list can actually play or free.
        ServiceLocator.scheduleCacheMaintenance()
        // The cookie jar may already hold a valid session; refresh the profile/level in the
        // background so the settings screen shows the account instead of "未登录".
        ServiceLocator.refreshAccount()
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { ServiceLocator.httpClient }))
            }
            .crossfade(true)
            .build()
}
