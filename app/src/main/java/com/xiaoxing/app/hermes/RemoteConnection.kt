package com.xiaoxing.app.hermes

import org.json.JSONObject
import java.io.Closeable

/** An operation captures this client; it can never follow a later environment selection. */
internal class RemoteConnection(
    val environment: Environment,
    token: String,
    cookies: String,
    credentials: (String) -> Unit,
) : Closeable {
    val submissionScope = SubmissionPolicy.identity(environment, token)
    private val api = if (environment.protocol == ConnectionProtocol.API_SERVER) HermesApi(environment.baseUrl, token) else null
    val dashboard = if (environment.protocol == ConnectionProtocol.DASHBOARD)
        DashboardClient(environment.baseUrl, token, cookies, environment.profile, credentials) else null

    fun request(method: String, path: String, body: JSONObject? = null, key: String? = null): JSONObject =
        api?.request(method, "/" + path.trimStart('/'), body, key)
            ?: dashboard!!.request(method, path, body)

    // Server titles must be unique. Never use a fixed label or the first message as a title.
    fun createSession(): JSONObject = if (dashboard != null) {
        rpc("session.create", JSONObject().put("source", "tui"))
    } else request("POST", "api/sessions", JSONObject()).getJSONObject("session")

    fun rpc(method: String, params: JSONObject = JSONObject()): JSONObject = dashboard!!.rpc(method, params)
    fun stream(run: String, seq: Long, event: (String, JSONObject) -> Unit) = api!!.stream(run, seq, event)
    override fun close() { api?.close(); dashboard?.close() }
    fun isDashboardConnected(): Boolean = dashboard?.isConnected == true
}
