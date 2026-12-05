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
        // `ensureBackgroundFill()` is deliberately NOT called here. It uses `force = true`
        // (ExistingWorkPolicy.REPLACE) to break a work request out of a long backoff, but this
        // process may itself have been started *by* WorkManager to run PrefetchWorker: replacing
        // the unique work from Application.onCreate then cancels the very worker we were launched
        // for, and no video is ever downloaded in that process. The force-nudge now happens from
        // MainActivity.onActivityCreated, i.e. only when a user actually opens the app.
        //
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
