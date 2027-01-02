package org.vehicoule.engine.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.flow.first
import org.vehicoule.api.Codes
import org.vehicoule.api.Cover
import org.vehicoule.api.Creator
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.Kind
import org.vehicoule.api.Preferences
import org.vehicoule.api.Shelf
import org.vehicoule.api.Source
import org.vehicoule.api.Universe
import org.vehicoule.engine.LocalEngine
import org.vehicoule.engine.Tags
import org.vehicoule.engine.itemId
import org.vehicoule.engine.library.book
import org.vehicoule.engine.library.film
import org.vehicoule.engine.library.person
import org.vehicoule.engine.library.track
import org.vehicoule.engine.makeList
import org.vehicoule.engine.plugins.CataloguePluginSpec
import org.vehicoule.engine.plugins.SigningKey
import org.vehicoule.engine.plugins.makePluginJs
import org.vehicoule.engine.plugins.serveCatalogue
import org.vehicoule.engine.sharing.Phone
import org.vehicoule.engine.sharing.install
import org.vehicoule.engine.sharing.ok

internal fun gunzip(bytes: ByteArray): String =
    GZIPInputStream(ByteArrayInputStream(bytes)).readBytes().decodeToString()

internal fun gzip(text: String): ByteArray = gzip { it.write(text.encodeToByteArray()) }

internal fun gzip(write: (GZIPOutputStream) -> Unit): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use(write)
    return out.toByteArray()
}

/** A track as a plugin gives it. */
internal fun online(
    id: String,
    title: String,
    durationMs: Long? = 201_000,
    by: String = "Ana Ferreira",
    isrc: String? = null,
    plugin: String = "north",
): Item {
    val source = Source(plugin, id)
    return track(
        itemId(source).value,
        title,
        listOf(Creator(by)),
        durationMs = durationMs,
        cover = Cover("https://$plugin.example/$id.jpg"),
        codes = Codes(isrc = isrc),
        source = source,
    )
}

internal fun Phone.play(item: ItemId, startedAtMs: Long, playedMs: Long = 60_000) =
    sql(
        "INSERT INTO play(item_id, started_at_ms, played_ms) VALUES (?, ?, ?)",
        item.value,
        startedAtMs,
        playedMs,
    )

internal fun Phone.progress(
    item: ItemId,
    positionMs: Long?,
    percent: Int,
    at: Long,
    place: String? = null,
) =
    sql(
        "INSERT OR REPLACE INTO progress(item_id, position_ms, place, fraction, updated_at_ms) " +
            "VALUES (?, ?, ?, ? / 100.0, ?)",
        item.value,
        positionMs,
        place,
        percent,
        at,
    )

internal suspend fun LocalEngine.tracks(shelf: Shelf = Shelf.SAVED): List<Item> =
    library.shelf(shelf, Universe.MUSIC, setOf(Kind.TRACK)).first()

/** Rows that must never be in a backup hold the word `secret`. */
internal class Filled(
    val local: Item,
    val first: Item,
    val second: Item,
    val list: ItemId,
    val catalogueKey: String,
)

internal const val CatalogueUrl = "https://cat.example/catalogue.json"

/** A library with something in every table. */
internal suspend fun Phone.fill(): Filled {
    folders.put(
        "/secret-folder",
        "secret-artist/secret-01.mp3",
        Tags("Low Water", "Ana Ferreira", "Low Tide", durationMs = 140_000, isrc = "ZZNOR2600009"),
        cover = Cover("cover:secret-big", "cover:secret-small"),
    )
    val key = SigningKey()
    serveCatalogue(http, CatalogueUrl, "Cat", key, listOf(CataloguePluginSpec("north")))
    val first = online("t1", "Lumière", isrc = "ZZNOR2600001")
    val second = online("t2", "帰り道", 176_000, "藤井 春")
    val film = film("a-film", "The Lighthouse Keeper's Son").copy(year = 1998)
    val book = book("a-book", "雨の図書館", listOf(Creator("藤井 春"))).copy(count = 12)
    lateinit var local: Item
    var list = ItemId("")
    run {
        plugins.addCatalogue(CatalogueUrl).ok()
        plugins.install(plugins.available().plugins.single()).ok()
        install(
            makePluginJs(
                "south",
                body = "/* secret code */ async search() { return { items: [] }; }",
            ),
        )
        plugins.order(listOf("south", "north"))
        library.addFolder("/secret-folder", "Secret folder")
        local = tracks().single()
        library.like(local, true)
        library.like(first, true)
        library.save(listOf(second, film), true)
        library.finish(listOf(book), true)
        library.like(person("a-person", "Olof Lind"), true)
        list = library.makeList(Universe.MUSIC, "Evenings", listOf(first, local, first, second))
        library.makeList(Universe.VIDEO, "À revoir", listOf(film))
        library.pin(person("a-pinned-person", "Yasmine Adel"), true)
        library.pinList(list, true)
        settings.set(Preferences(language = "secret-language"))
    }
    play(first.id, 1_700_000_000_001)
    play(first.id, 1_700_000_100_001, 201_000)
    play(local.id, 1_700_000_200_001)
    progress(film.id, 1_234_567, 25, 1_700_000_300_001)
    progress(book.id, null, 50, 1_700_000_400_001, place = "chapter-3")
    sql("INSERT INTO merged(id, item_id) VALUES ('joined-id', ?)", first.id.value)
    sql("INSERT INTO source VALUES ('south', '77', ?, 'match')", first.id.value)
    sql("INSERT INTO source VALUES ('south', '80', ?, 'user')", second.id.value)
    sql("INSERT INTO unmatched VALUES (?, 'west', NULL, 1, 1700000500001)", second.id.value)
    sql("INSERT INTO download VALUES (?, 'done', NULL, 1700000600001)", second.id.value)
    sql(
        "INSERT INTO download_file VALUES (?, 0, 'secret-file.webm', 'media', 'audio/webm', NULL, " +
            "'secret-label', 'secret-etag', 5, 'secret-sha')",
        second.id.value,
    )
    sql(
        "INSERT INTO lyrics VALUES (?, 'secret-synced', 'secret-plain', 0, 1, 0, 0)",
        first.id.value,
    )
    sql("INSERT INTO page VALUES ('north', 'secret-place', 'secret-content', 1)")
    sql(
        "INSERT INTO item(id, universe, kind, title, sort_title) " +
            "VALUES ('queued', 'music', 'track', 'Secret queue', 'secret queue')",
    )
    sql("INSERT INTO queue_entry VALUES ('secret-entry', 'music', 'queued', 0, 0)")
    return Filled(local, first, second, list, key.publicKeyBase64)
}

private const val Asked =
    "SELECT item_id FROM mark WHERE coalesce(saved_at_ms, liked_at_ms, finished_at_ms) IS NOT NULL " +
        "UNION SELECT item_id FROM play UNION SELECT item_id FROM progress " +
        "UNION SELECT item_id FROM user_list_entry " +
        "UNION SELECT item_id FROM pin WHERE item_id IS NOT NULL"

/** With the albums and the artists these lead to. */
private const val Touched =
    "$Asked UNION SELECT parent_id FROM item WHERE id IN ($Asked) AND parent_id IS NOT NULL " +
        "UNION SELECT person_id FROM creator WHERE item_id IN ($Asked) AND person_id IS NOT NULL"

/** What the user has and did, without what belongs to one device. */
internal fun Phone.whatTheUserHas(): Map<String, List<String>> =
    mapOf(
            "items" to
                "SELECT json_array(id, universe, kind, section, title, sort_title, parent_title, number, " +
                    "group_number, count, year, duration_ms, CASE WHEN cover LIKE 'https:%' THEN cover END) " +
                    "FROM item WHERE id IN ($Touched)",
            "creators" to
                "SELECT json_array(item_id, position, name) FROM creator WHERE item_id IN ($Touched)",
            "codes" to
                "SELECT json_array(item_id, name, value) FROM code WHERE item_id IN ($Touched)",
            "marks" to
                "SELECT json_array(item_id, saved_at_ms, liked_at_ms, finished_at_ms) FROM mark " +
                    "WHERE coalesce(saved_at_ms, liked_at_ms, finished_at_ms) IS NOT NULL",
            "progress" to
                "SELECT json_array(item_id, position_ms, place, fraction, updated_at_ms) FROM progress",
            "plays" to "SELECT json_array(item_id, started_at_ms, played_ms) FROM play",
            "lists" to
                "SELECT json_array(id, universe, title, created_at_ms, updated_at_ms) FROM user_list",
            "entries" to
                "SELECT json_array(id, list_id, item_id, added_at_ms, row_number() OVER " +
                    "(PARTITION BY list_id ORDER BY position, id)) FROM user_list_entry",
            "pins" to "SELECT json_array(item_id, list_id) FROM pin",
            "sources" to
                "SELECT json_array(plugin_id, external_id, item_id, decided_by) FROM source " +
                    "WHERE item_id IN ($Touched)",
            "refused" to "SELECT json_array(item_id, plugin_id) FROM unmatched WHERE refused = 1",
            "joined" to "SELECT json_array(id, item_id) FROM merged WHERE item_id IN ($Touched)",
        )
        .mapValues { rows(it.value).sorted() }
