package com.bilimuse.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.bilimuse.app.data.BiliClient
import com.bilimuse.app.data.DemoCdn
import com.bilimuse.app.data.DemoCdnInterceptor
import com.bilimuse.app.data.LyricsRepository
import com.bilimuse.app.data.SessionStore
import com.bilimuse.app.data.SettingsStore
import com.bilimuse.app.data.StreamRegistry
import com.bilimuse.app.data.createProviderClient
import com.bilimuse.app.data.update.GitHubUpdater
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** 进程内单例：共享连接池、网络客户端、登录态、已解析音轨缓存。 */
class AppContainer(context: Application) {
    val sharedHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    val sessionStore = SessionStore(context)
    val settingsStore = SettingsStore(context)
    val bili = BiliClient(sessionStore, httpClient = BiliClient.createClient(sharedHttpClient))
    val updater = GitHubUpdater(context, httpClient = sharedHttpClient)
    val lrclibClient: OkHttpClient = LyricsRepository.createLrclibClient(sharedHttpClient)
    val providerClient: OkHttpClient = createProviderClient(sharedHttpClient)

    val demoCdn = DemoCdn(File(context.cacheDir, "bilimuse"))

    val mediaClient = StreamRegistry.createMediaClient(DemoCdnInterceptor(demoCdn), sharedHttpClient)

    val registry = StreamRegistry(
        bili = bili,
        demoCdn = demoCdn,
        mediaClient = mediaClient,
        settingsProvider = { settingsStore.settings.value },
    )
}

class BiliMuseApp : Application(), ImageLoaderFactory {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }

    /**
     * 全局图片交叉淡入：封面、头像等远程图片切换时不再硬切。
     * 播放页 / 迷你条自己还会做一层「旧封面淡出、新封面浮入」的叠化。
     */
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient { container.sharedHttpClient }
        .crossfade(220)
        .build()
}
