package com.hyulimrobot.tetra

import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.http.*
import java.util.concurrent.TimeUnit

interface TetraAPI{

    @GET("/info")
    fun healthCheck(): Call<Void>

    companion object{
        fun create(ip: String, port: Int): TetraAPI{
            val baseUrl = "http://$ip:$port"

            return Retrofit.Builder()
                .baseUrl(baseUrl)
                .client(getOkHttpClient())
                .build()
                .create(TetraAPI::class.java)
        }

        private fun getOkHttpClient(): OkHttpClient {
            val httpLoggingInterceptor = HttpLoggingInterceptor()
            httpLoggingInterceptor.level = HttpLoggingInterceptor.Level.BODY

            return OkHttpClient.Builder()
                .connectTimeout(500, TimeUnit.MILLISECONDS)
                .readTimeout(500, TimeUnit.MILLISECONDS)
                .writeTimeout(500, TimeUnit.MILLISECONDS)
                .addInterceptor(httpLoggingInterceptor)
                .build()
        }
    }
}
