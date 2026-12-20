package app.homing.map

import android.content.Context
import okhttp3.OkHttpClient
import org.maplibre.android.MapLibre
import org.maplibre.android.module.http.HttpRequestUtil
import java.io.IOException

/**
 * The map is drawn entirely from the file on the phone. Now that Homing has internet access (for Tor),
 * this makes sure the map library can never use it: every web request it attempts fails at once.
 */
object MapNetwork {
    fun block(context: Context) {
        // MapLibre must be initialised first: its network code looks up the app context as soon as it's touched.
        MapLibre.getInstance(context)
        val refuseEverything = OkHttpClient.Builder()
            .addInterceptor { throw IOException("Homing's map never uses the internet") }
            .build()
        HttpRequestUtil.setOkHttpClient(refuseEverything)
    }
}
