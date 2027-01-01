package org.vehicoule.engine.plugins

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.vehicoule.api.Answer
import org.vehicoule.api.Available
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
import org.vehicoule.api.Problem
import org.vehicoule.engine.Database
import org.vehicoule.engine.Http
import org.vehicoule.engine.db.Tables

internal class CatalogueSource(val url: String, val key: String)

internal fun initialCatalogues(ours: OurCatalogue?): List<Catalogue> =
    ours?.let { listOf(Catalogue(it.url, it.name, ours = true)) }.orEmpty()

internal fun Tables.loadCatalogues(ours: OurCatalogue?): List<Catalogue> {
    val out = ArrayList<Catalogue>()
    ours?.let { out += Catalogue(it.url, it.name, ours = true) }
    for (row in pluginQueries.catalogues().executeAsList()) {
        if (ours != null && row.url == ours.url) continue
        out += Catalogue(row.url, row.name, ours = false)
    }
    return out
}

internal suspend fun availablePlugins(
    database: Database,
    http: Http,
    signatures: Signatures,
    sources: List<CatalogueSource>,
): Available {
    val installedFrom = database.use {
        pluginQueries.pluginCatalogues().executeAsList().associate { it.id to it.catalogue }
    }
    val results = coroutineScope {
        sources
            .map { source ->
                async { source.url to fetchCatalogue(http, signatures, source.url, source.key) }
            }
            .awaitAll()
    }
    val problems = LinkedHashMap<String, Problem>()
    val chosen = LinkedHashMap<String, AvailablePlugin>()
    for ((url, answer) in results) {
        if (answer is Answer.Failed) problems[url] = answer.problem
        val catalogue = (answer as? Answer.Ok)?.value ?: continue
        for (entry in catalogue.entries) {
            val id = entry.manifest.id
            // Installed from a file or from another catalogue, it cannot be replaced by this one.
            if (id in installedFrom && installedFrom[id] != catalogue.url) continue
            if (id !in chosen) chosen[id] = entry.toAvailable(catalogue.url)
        }
    }
    return Available(chosen.values.toList(), problems)
}
