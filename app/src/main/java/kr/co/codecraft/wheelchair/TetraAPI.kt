package kr.co.codecraft.wheelchair

import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Call
import retrofit2.Retrofit
import retrofit2.http.*
import java.lang.Exception
import java.lang.RuntimeException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.*

interface TetraAPI{

    @GET("/info")
    fun healthCheck(): Call<Void>

    companion object{
        fun create(ip: String, port: Int): TetraAPI{
            val BASE_URL = "http://$ip:$port"

            val httpLoggingInterceptor = HttpLoggingInterceptor()
            httpLoggingInterceptor.level = HttpLoggingInterceptor.Level.BODY


//            val client = OkHttpClient.Builder()
//                .connectTimeout(100, TimeUnit.MILLISECONDS)
//                .readTimeout(100, TimeUnit.MILLISECONDS)
//                .writeTimeout(100, TimeUnit.MILLISECONDS)
////                .addInterceptor(headerInterceptor)
//                .addInterceptor(httpLoggingInterceptor)
//                .build()


            return Retrofit.Builder()
                .baseUrl(BASE_URL)
//                .client(client)
                .client(getUnsafeOkHttpClient())
//                .addConverterFactory(GsonConverterFactory.create())
                .build()
                .create(TetraAPI::class.java)
        }

        private fun getUnsafeOkHttpClient(): OkHttpClient {
            return try {
                // Create a trust manager that does not validate certificate chains
                val trustAllCerts = arrayOf<TrustManager>(
                    object : X509TrustManager {
                        @Throws(CertificateException::class)
                        override fun checkClientTrusted(
                            chain: Array<X509Certificate?>?,
                            authType: String?
                        ) {
                        }

                        @Throws(CertificateException::class)
                        override fun checkServerTrusted(
                            chain: Array<X509Certificate?>?,
                            authType: String?
                        ) {
                        }

                        override fun getAcceptedIssuers(): Array<X509Certificate?>? {
                            return arrayOf()
                        }
                    }
                )

                // Install the all-trusting trust manager
                val sslContext = SSLContext.getInstance("SSL")
                sslContext.init(null, trustAllCerts, SecureRandom())
                // Create an ssl socket factory with our all-trusting manager
                val sslSocketFactory = sslContext.socketFactory
                val trustManagerFactory: TrustManagerFactory =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                trustManagerFactory.init(null as KeyStore?)
                val trustManagers: Array<TrustManager> =
                    trustManagerFactory.trustManagers
                check(!(trustManagers.size != 1 || trustManagers[0] !is X509TrustManager)) {
                    "Unexpected default trust managers:" + trustManagers.contentToString()
                }

                val trustManager =
                    trustManagers[0] as X509TrustManager


                val builder = OkHttpClient.Builder()
                builder.sslSocketFactory(sslSocketFactory, trustManager)
                builder.hostnameVerifier(HostnameVerifier { _, _ -> true })
                builder.connectTimeout(500, TimeUnit.MILLISECONDS)
                builder.readTimeout(500, TimeUnit.MILLISECONDS)
                builder.writeTimeout(500, TimeUnit.MILLISECONDS)
                builder.build()
            } catch (e: Exception) {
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



}