package sbs.moxtu.app

import android.app.Application
import androidx.room.Room
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.GifDecoder
import coil.decode.ImageDecoderDecoder
import okhttp3.OkHttpClient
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

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(OkHttpClient.Builder().followSslRedirects(false).build())
        .components {
            if (android.os.Build.VERSION.SDK_INT >= 28) add(ImageDecoderDecoder.Factory()) else add(GifDecoder.Factory())
        }
        .crossfade(true)
        .build()
}
