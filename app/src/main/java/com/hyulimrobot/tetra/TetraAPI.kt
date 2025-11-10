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
            // LogCat의 과도한 출력을 방지하기 위해 스캔 중에는 로깅을 비활성화합니다.
            httpLoggingInterceptor.level = HttpLoggingInterceptor.Level.NONE

            return OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .addInterceptor(httpLoggingInterceptor)
                .build()
        }
    }
}
