package com.hyulimrobot.tetra

import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.GET
import java.util.concurrent.TimeUnit

data class RobotInfo(
    val version: String?,
    val model: String?
)

/** 멀티관제(TetraFleetManagement) 상태 확인 응답 */
data class FleetHealth(
    val status: String?
) {
    val isOk get() = status == "ok"
}

interface TetraAPI {

    @GET("info")
    fun healthCheck(): Call<RobotInfo>

    @GET("api/health")
    fun fleetHealthCheck(): Call<FleetHealth>

    companion object {
        fun create(ip: String, port: Int, useHttps: Boolean = false): TetraAPI {
            val protocol = if (useHttps) "https" else "http"
            val baseUrl = "$protocol://$ip:$port/"

            return Retrofit.Builder()
                .baseUrl(baseUrl)
                .addConverterFactory(GsonConverterFactory.create())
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
