package org.vehicoule.engine.plugins

import org.vehicoule.engine.Http
import org.vehicoule.engine.Reply
import org.vehicoule.engine.Request

/**
 * Only https, only [hosts] (`*.example.org` covers its subdomains), and the same again after each
 * redirect. Anything else is [org.vehicoule.engine.HttpFailed.Reason.BLOCKED].
 */
internal class GuardedHttp(private val http: Http, private val hosts: List<String>) : Http {
    override suspend fun send(request: Request): Reply = TODO()
}
