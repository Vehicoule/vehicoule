package org.vehicoule.engine.plugins

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.vehicoule.api.Answer
import org.vehicoule.api.AvailablePlugin
import org.vehicoule.api.Catalogue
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
): Answer<List<AvailablePlugin>> {
    if (sources.isEmpty()) return Answer.Ok(emptyList())
    val installedByCatalogue = database.use {
        pluginQueries.pluginCatalogues().executeAsList().associate { it.id to it.catalogue }
    }
    val results = coroutineScope {
        sources
            .map { source ->
                async { fetchCatalogue(http, signatures, source.url, source.key) }
            }
            .awaitAll()
    }
    val ok = results.filterIsInstance<Answer.Ok<VerifiedCatalogue>>().map { it.value }
    if (ok.isEmpty()) {
        return results.filterIsInstance<Answer.Failed>().first()
    }
    val chosen = LinkedHashMap<String, AvailablePlugin>()
    for (catalogue in ok) for (entry in catalogue.entries) {
        val id = entry.manifest.id
        val before = chosen[id]
        val isItsOwn = installedByCatalogue[id] == catalogue.url
        if (before == null || isItsOwn && before.catalogue != catalogue.url) {
            chosen[id] = entry.toAvailable(catalogue.url)
        }
    }
    return Answer.Ok(chosen.values.toList())
}
