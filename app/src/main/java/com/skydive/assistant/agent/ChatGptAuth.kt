package com.skydive.assistant.agent

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.skydive.assistant.data.Secrets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * "Sign in with ChatGPT" for open-source apps: the user's own plan instead of an API key.
 * https://developers.openai.com/siwc/token-sharing-open-source/sign-in
 * A public client with PKCE, so there is no secret in the app.
 */
class ChatGptAuth(context: Context) {
    private val app = context.applicationContext
    private val store = Secrets(app, "skynomad_chatgpt")
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

    val signedIn: Boolean get() = store.get("refresh_token") != null

    fun signOut() {
        // The host id and client id stay, so signing in again reuses the same registration.
        listOf("access_token", "refresh_token", "id_token", "expires_at").forEach { store.put(it, null) }
    }

    /** Opens the browser and waits for it to come back to this phone. Throws with a readable message. */
    suspend fun signIn() = withContext(Dispatchers.IO) {
        val verifier = random()
        val state = random()
        val nonce = random()
        val hostId = store.get("host_id") ?: "urn:uuid:${UUID.randomUUID()}".also { store.put("host_id", it) }
        val clientId = store.get("client_id")
        // The listener must be up before the browser opens. Only the port may differ between sign-ins.
        val server = runCatching { ServerSocket(1455, 1, InetAddress.getByName("127.0.0.1")) }
            .getOrElse { ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")) }
        server.use {
            val redirect = "http://127.0.0.1:${server.localPort}/auth/callback"
            val url = Uri.parse("$ISSUER/api/accounts/authorize").buildUpon().apply {
                appendQueryParameter("client_id", clientId ?: "dynamic_agent_client")
                appendQueryParameter("ext_agent_host_id", hostId)
                if (clientId == null) appendQueryParameter("agent_name_hint", "Skynomad")
                appendQueryParameter("response_type", "code")
                appendQueryParameter("redirect_uri", redirect)
                appendQueryParameter("scope", "openid profile email offline_access resource.invoke $PLAN_SCOPE")
                appendQueryParameter("resource", RESOURCE)
                appendQueryParameter("state", state)
                appendQueryParameter("nonce", nonce)
                appendQueryParameter("code_challenge_method", "S256")
                appendQueryParameter("code_challenge", challenge(verifier))
            }.build()
            app.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

            val back = awaitCallback(server)
            require(back.getQueryParameter("state") == state) { "Sign-in answer didn't match. Try again." }
            back.getQueryParameter("error")?.let { error("ChatGPT sign-in was not allowed ($it).") }
            val issued = back.getQueryParameter("client_id") ?: clientId ?: error("Sign-in didn't finish. Try again.")
            require(clientId == null || issued == clientId) { "Sign-in answered for another app. Try again." }
            val code = back.getQueryParameter("code") ?: error("Sign-in didn't finish. Try again.")

            val tokens = token(
                "grant_type" to "authorization_code", "client_id" to issued, "code" to code,
                "code_verifier" to verifier, "redirect_uri" to redirect, "resource" to RESOURCE
            )
            verifyIdToken(tokens.getString("id_token"), issued, nonce)
            require(PLAN_SCOPE in tokens.optString("scope").split(' ')) { "This ChatGPT account didn't allow plan use." }
            store.put("client_id", issued)
            save(tokens)
        }
    }

    private fun awaitCallback(server: ServerSocket): Uri {
        val until = System.currentTimeMillis() + 5 * 60_000L
        while (true) {
            server.soTimeout = (until - System.currentTimeMillis()).toInt().coerceAtLeast(1)
            server.accept().use { socket ->
                socket.soTimeout = 5_000
                val path = socket.getInputStream().bufferedReader().readLine()?.split(' ')?.getOrNull(1).orEmpty()
                val found = path.startsWith("/auth/callback")
                val page = if (found) "Done. Go back to Skynomad." else ""
                socket.getOutputStream().write(
                    "HTTP/1.1 ${if (found) "200 OK" else "404 Not Found"}\r\nContent-Type: text/plain\r\nContent-Length: ${page.length}\r\nConnection: close\r\n\r\n$page".toByteArray()
                )
                if (found) return Uri.parse("http://127.0.0.1$path")
            }
        }
    }

    /** A token that is good for at least another minute. Blocking: call off the main thread. */
    @Synchronized
    fun accessToken(): String {
        val current = store.get("access_token")
        if (current != null && System.currentTimeMillis() < (store.get("expires_at")?.toLongOrNull() ?: 0L) - 60_000L) return current
        val refresh = store.get("refresh_token") ?: error("HTTP 401: Sign in with ChatGPT in Skynomad's settings.")
        val tokens = try {
            token(
                "grant_type" to "refresh_token", "client_id" to store.get("client_id").orEmpty(),
                "refresh_token" to refresh, "resource" to RESOURCE
            )
        } catch (e: IllegalStateException) {
            // An expired or already used refresh token: only signing in again helps.
            if (e.message.orEmpty().startsWith("HTTP 4")) error("HTTP 401: ${e.message}")
            throw e
        }
        save(tokens)
        return tokens.getString("access_token")
    }

    /** The models this plan offers, best first as the service lists them. */
    suspend fun models(): List<String> = withContext(Dispatchers.IO) {
        val request = Request.Builder().url("$RESOURCE/models").header("Authorization", "Bearer ${accessToken()}").build()
        val list = JSONObject(send(request)).getJSONArray("models")
        (0 until list.length()).map { list.getJSONObject(it) }
            .filter { it.optString("visibility") == "list" }
            .map { it.getString("slug") }
    }

    private fun save(tokens: JSONObject) {
        store.put("access_token", tokens.getString("access_token"))
        store.put("expires_at", (System.currentTimeMillis() + tokens.getLong("expires_in") * 1000).toString())
        tokens.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { store.put("refresh_token", it) }
        tokens.optString("id_token").takeIf { it.isNotEmpty() }?.let { store.put("id_token", it) }
    }

    private fun token(vararg form: Pair<String, String>): JSONObject {
        val body = FormBody.Builder().apply { form.forEach { add(it.first, it.second) } }.build()
        return JSONObject(send(Request.Builder().url("$ISSUER/api/accounts/oauth/token").post(body).build()))
    }

    private fun send(request: Request): String = http.newCall(request).execute().use { resp ->
        val body = resp.body?.string().orEmpty()
        // The body of a token error holds no tokens, only the reason.
        if (!resp.isSuccessful) error("HTTP ${resp.code}: ${body.take(200)}")
        body
    }

    private fun verifyIdToken(jwt: String, clientId: String, nonce: String) {
        val parts = jwt.split('.')
        require(parts.size == 3) { "Bad sign-in token." }
        fun decode(s: String) = Base64.getUrlDecoder().decode(s)
        val header = JSONObject(String(decode(parts[0])))
        val claims = JSONObject(String(decode(parts[1])))
        require(header.optString("alg") == "RS256") { "Bad sign-in token." }
        val config = JSONObject(send(Request.Builder().url("$ISSUER/.well-known/openid-configuration").build()))
        val keys = JSONObject(send(Request.Builder().url(config.getString("jwks_uri")).build())).getJSONArray("keys")
        val jwk = (0 until keys.length()).map { keys.getJSONObject(it) }.firstOrNull { it.optString("kid") == header.optString("kid") }
            ?: error("Unknown sign-in key.")
        val key = KeyFactory.getInstance("RSA").generatePublic(
            RSAPublicKeySpec(BigInteger(1, decode(jwk.getString("n"))), BigInteger(1, decode(jwk.getString("e"))))
        )
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(key)
        signature.update("${parts[0]}.${parts[1]}".toByteArray())
        require(signature.verify(decode(parts[2]))) { "Bad sign-in signature." }
        val audience = claims.optJSONArray("aud")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: listOf(claims.optString("aud"))
        require(
            claims.optString("iss") == ISSUER && clientId in audience && claims.optString("nonce") == nonce &&
                claims.optLong("exp") * 1000 > System.currentTimeMillis()
        ) { "Bad sign-in token." }
    }

    private fun random(): String = base64(ByteArray(32).also { SecureRandom().nextBytes(it) })

    companion object {
        private const val ISSUER = "https://auth.openai.com"
        const val RESOURCE = "https://api.openai.com/v1"
        private const val PLAN_SCOPE = "chatgpt.tokens.use.direct"

        private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

        /** PKCE S256. */
        fun challenge(verifier: String): String = base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
    }
}
