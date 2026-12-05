package app.solco.music

import android.app.Application
import app.solco.music.service.SolcoMediaListenerService
import app.solco.music.service.SolcoSyncJobService
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy

class SolcoApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        SolcoMediaListenerService.requestRebindIfNeeded(this, forceToggle = false)
        SolcoSyncJobService.schedule(this)
    }

    override fun newImageLoader(): ImageLoader {
        return ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.28)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_img_cache"))
                    .maxSizeBytes(120L * 1024L * 1024L)
                    .build()
            }
            .memoryCachePolicy(CachePolicy.ENABLED)
            .diskCachePolicy(CachePolicy.ENABLED)
            .crossfade(180)
            .respectCacheHeaders(false)
            .build()
    }
}
