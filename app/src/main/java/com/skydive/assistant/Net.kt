package com.skydive.assistant

import okhttp3.OkHttpClient

/** One pool of connections for every online call, so an open one is used again. */
object Net {
    val base = OkHttpClient()
}
