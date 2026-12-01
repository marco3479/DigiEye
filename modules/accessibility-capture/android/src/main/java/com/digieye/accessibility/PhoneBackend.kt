package com.digieye.accessibility

import android.content.Context
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.Response
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.encodeUtf8
import java.net.URLEncoder
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

internal class PhoneBackend(context: Context) {
    private val assets = context.assets
    private val diagnostics = Interceptor { chain ->
        val id = java.util.UUID.randomUUID().toString()
        val log = DebugErrors.get(context)
        val session = log.currentSession
        val builder = chain.request().newBuilder().header("X-DigiEye-Request-ID", id)
        if (session.isNotEmpty()) builder.header("X-DigiEye-Session-ID", session)
        val request = builder.build()
        // Operation names are controlled by this app. URLs, headers and bodies may contain private data.
        val op = request.url.queryParameter("op") ?: request.url.pathSegments.last()
        val prefix = "Backend $op · request $id"
        try {
            chain.proceed(request).also { response ->
                if (!response.isSuccessful) log.append(session, "$prefix · HTTP ${response.code}")
            }
        } catch (e: java.io.IOException) {
            val causes = generateSequence<Throwable>(e) { it.cause }.take(4).joinToString(" → ") { it.javaClass.simpleName }
            log.append(session, "$prefix · $causes")
            throw e
        }
    }
    private val baseUrl: String
    private val http: OkHttpClient
    private val cloudOrigin: String?
    private val cloudHttp = OkHttpClient.Builder().addInterceptor(diagnostics).readTimeout(125, TimeUnit.SECONDS)
        .callTimeout(130, TimeUnit.SECONDS).followRedirects(false).build()

    init {
        val builder = OkHttpClient.Builder().addInterceptor(diagnostics).readTimeout(125, TimeUnit.SECONDS)
            .callTimeout(130, TimeUnit.SECONDS).followRedirects(false)
        cloudOrigin = if (assets.list("").orEmpty().contains("play-phone")) {
            assets.open("play-phone/cloud-origin").bufferedReader().use { it.readText().trim() }
        } else if ("cloud-origin" in assets.list("home-phone").orEmpty()) {
            assets.open("home-phone/cloud-origin").bufferedReader().use { it.readText().trim().ifEmpty { null } }
        } else null
        if (assets.list("")?.contains("home-phone") == true) {
            val origin = assets.open("home-phone/origin").bufferedReader().use { it.readText().trim() }
            require(origin.matches(Regex("https://[0-9.]+:[0-9]+")))
            baseUrl = "$origin/phone"
            val cert = assets.open("home-phone/ca.crt").use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                load(null)
                setCertificateEntry("DigiEye home", cert)
            }
            val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
            val manager = trust.trustManagers.filterIsInstance<X509TrustManager>().single()
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(manager), null) }
            builder.sslSocketFactory(tls.socketFactory, manager)
        } else {
            baseUrl = "http://127.0.0.1:8787"
        }
        http = builder.build()
    }
    fun execute(path: String, body: RequestBody, token: String, name: String): Response {
        val cloud = cloudOrigin
        val useCloud = cloud != null && (path in cloudActions || path in serviceActions ||
            (path == "transcribe" && body.contentLength() in 1..4_000_000L))
        val builder = Request.Builder().post(body).header("X-DigiEye-Phone-Tools","5")
        val client = if (useCloud) {
            val route = when (path) {
                "history" -> "/api/archive"
                in serviceActions -> "/api/services"
                else -> "/api/voice"
            }
            val endpoint = (cloud + route).toHttpUrl().newBuilder().addQueryParameter("op",if (path == "history") "phone" else path).build()
            val bearer = scopedToken(token)
            builder.url(endpoint).header("Authorization","Bearer $bearer")
                .header("X-DigiEye-Name",URLEncoder.encode(name,"UTF-8"))
            cloudHttp
        } else {
            require(!token.startsWith("cloud:")) { "This operation is unavailable on the cloud service." }
            val operation = if (path == "status") "history" else path
            builder.url("$baseUrl/$operation").header("Authorization","Bearer $token")
            http
        }
        return try { client.newCall(builder.build()).execute() }
        catch (e: java.io.IOException) {
            if (useCloud) throw java.io.IOException("Could not connect to DigiEye online. Check Wi-Fi or mobile data.", e)
            throw e
        }
    }

    private fun scopedToken(token:String) = if(token.startsWith("cloud:")) token.removePrefix("cloud:")
        else "digieye-vercel-voice-v1".encodeUtf8().hmacSha256(token.encodeUtf8()).hex()

    val online: Boolean get() = cloudOrigin != null

    fun uploadMemo(file: java.io.File, token: String): Response {
        val url = (requireNotNull(cloudOrigin) + "/api/services").toHttpUrl()
        val bearer = scopedToken(token)
        val base = url.newBuilder().addQueryParameter("id",java.util.UUID.randomUUID().toString())
            .addQueryParameter("size",file.length().toString()).build()
        fun send(op: String, part: Int?, bytes: ByteArray): Response {
            val target = base.newBuilder().addQueryParameter("op",op)
            if (part != null) target.addQueryParameter("part",part.toString())
            val request = Request.Builder().url(target.build()).header("Authorization","Bearer $bearer")
                .post(bytes.toRequestBody("application/octet-stream".toMediaType())).build()
            return cloudHttp.newCall(request).execute()
        }
        file.inputStream().buffered().use { input ->
            var remaining = file.length()
            var index = 0
            val stream = java.io.DataInputStream(input)
            while (remaining > 0) {
                val chunk = ByteArray(minOf(3000000L,remaining).toInt())
                stream.readFully(chunk)
                val response = send("memo-part",index++,chunk)
                if (!response.isSuccessful) return response
                response.close()
                remaining -= chunk.size
            }
        }
        return send("memo-finish",null,byteArrayOf())
    }

    private val serviceActions = setOf("script","coding","connect","provider")
    private val cloudActions = setOf("status", "session", "session-continue", "session-after-memo",
        "session-after-memo-es", "history", "lookup", "speech", "review-reply")

}
