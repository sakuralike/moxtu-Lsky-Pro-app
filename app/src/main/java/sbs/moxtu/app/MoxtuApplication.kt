package sbs.moxtu.app

import android.app.Application
import androidx.room.Room
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import okhttp3.OkHttpClient
import java.io.IOException
import sbs.moxtu.app.data.AppDatabase
import sbs.moxtu.app.data.AppStore
import sbs.moxtu.app.upload.UploadCoordinator

class MoxtuApplication : Application(), ImageLoaderFactory {
    val store by lazy { AppStore(this) }
    val database by lazy { Room.databaseBuilder(this, AppDatabase::class.java, "moxtu.db").build() }
    val uploads by lazy { UploadCoordinator(this) }

    override fun onCreate() {
        super.onCreate()
        uploads.recover()
    }

    override fun newImageLoader(): ImageLoader = createAppImageLoader(this, allowHttp = false)
}

internal fun createAppImageLoader(context: android.content.Context, allowHttp: Boolean): ImageLoader = ImageLoader.Builder(context)
        .okHttpClient(OkHttpClient.Builder()
            .followSslRedirects(false)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (request.url.scheme != "https" && !allowHttp) throw IOException("已阻止未授权的 HTTP 图片请求")
                chain.proceed(request)
            }
            .build())
        .components {
            if (android.os.Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
        }
        .crossfade(true)
        .build()
