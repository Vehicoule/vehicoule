package org.vehicoule.app.demo

import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import org.vehicoule.api.Answer
import org.vehicoule.api.Details
import org.vehicoule.api.Download
import org.vehicoule.api.DownloadStatus
import org.vehicoule.api.Entry
import org.vehicoule.api.EntryId
import org.vehicoule.api.Folder
import org.vehicoule.api.FolderState
import org.vehicoule.api.Item
import org.vehicoule.api.ItemId
import org.vehicoule.api.ItemList
import org.vehicoule.api.Kind
import org.vehicoule.api.Library
import org.vehicoule.api.Marks
import org.vehicoule.api.Pin
import org.vehicoule.api.Played
import org.vehicoule.api.Problem
import org.vehicoule.api.Question
import org.vehicoule.api.Reason
import org.vehicoule.api.Received
import org.vehicoule.api.Row
import org.vehicoule.api.Shared
import org.vehicoule.api.Shelf
import org.vehicoule.api.Sort
import org.vehicoule.api.Suggestion
import org.vehicoule.api.Suggestions
import org.vehicoule.api.Universe
import org.vehicoule.api.UserList

/** Likes and lists work and are forgotten when the app closes. */
internal class DemoLibrary(
    samples: Boolean,
    private val downloads: Flow<Map<ItemId, Download>>,
) : Library {
    private class MadeList(
        val id: ItemId,
        val universe: Universe,
        val title: String,
        val entries: List<Entry>,
    )

    private var made = 0
    private val lists =
        MutableStateFlow(
            if (!samples) emptyList()
            else
                listOf(
                    MadeList(
                        ItemId("list-sunday"),
                        Universe.MUSIC,
                        "Dimanche matin",
                        // One of each album, and the first one again at the end.
                        (DemoItems.tracks.filter { it.number == 2 } + DemoItems.tracks[1]).map(
                            ::entry,
                        ),
                    ),
                ),
        )
    private val link = Shared.Link("https://vehicoule.github.io/#demo")

    override val marks =
        MutableStateFlow(Marks(saved = DemoItems.all.mapTo(mutableSetOf()) { it.id }))
    override val folders =
        MutableStateFlow(
            if (!samples) emptyList()
            else
                listOf(
                    Folder("music", "Musique", FolderState.READY, 1_799),
                    Folder("card", "Carte SD", FolderState.SCANNING, 412, found = 2_036),
                    Folder("old", "Vieux disque", FolderState.ACCESS_LOST, 84),
                ),
        )
    override val questions =
        MutableStateFlow(
            if (!samples) emptyList()
            else DemoItems.tracks.take(2).map { Question(it, DemoItems.tracks.drop(7).take(3)) },
        )

    override fun shelf(
        shelf: Shelf,
        universe: Universe,
        kinds: Set<Kind>,
        sort: Sort,
    ): Flow<List<Item>> =
        combine(marks, downloads) { marks, downloads ->
            val shown =
                DemoItems.all.filter {
                    it.universe == universe &&
                        (kinds.isEmpty() || it.kind in kinds) &&
                        when (shelf) {
                            Shelf.SAVED -> it.id in marks.saved
                            Shelf.LIKED -> it.id in marks.liked
                            Shelf.DOWNLOADED -> downloads[it.id]?.status == DownloadStatus.DONE
                            Shelf.DOWNLOADING ->
                                downloads[it.id].let {
                                    it != null && it.status != DownloadStatus.DONE
                                }
                            Shelf.PEOPLE -> it.kind == Kind.PERSON
                            else -> true
                        }
                }
            when (sort) {
                Sort.ADDED -> shown
                Sort.TITLE -> shown.sortedBy { it.title }
                Sort.CREATOR -> shown.sortedBy { it.creators.firstOrNull()?.name }
            }
        }

    override fun suggestions(universe: Universe, dayMs: Long): Flow<Suggestions> =
        marks.map { marks ->
            val albums = DemoItems.albums.filter { it.id in marks.saved }
            val tracks = DemoItems.tracks.filter { it.id in marks.saved }
            if (universe != Universe.MUSIC || albums.size < 4) return@map Suggestions()
            fun from(start: Int) = tracks.drop(start) + tracks.take(start)
            Suggestions(
                Suggestion(Reason.NEVER_PLAYED, albums.take(1)),
                listOf(
                    Suggestion(Reason.DECADE, from(6).take(25), decade = 2010),
                    Suggestion(Reason.PERSON, from(18).take(30), from = DemoItems.persons.first()),
                    Suggestion(Reason.NEVER_PLAYED, from(30).take(22)),
                    Suggestion(Reason.LIKED, from(42).take(40)),
                ),
                listOf(
                    Suggestion(Reason.SAME_PEOPLE, albums.drop(1).take(5), from = albums[0]),
                    Suggestion(Reason.NOW, tracks.filter { it.number == 2 }),
                    Suggestion(Reason.PEOPLE, DemoItems.persons),
                    Suggestion(Reason.ADDED, albums.takeLast(6)),
                    Suggestion(Reason.FORGOTTEN, tracks.filter { it.number == 5 }),
                ),
            )
        }

    override suspend fun search(text: String, universe: Universe, kinds: Set<Kind>, limit: Int) =
        DemoItems.all
            .filter {
                it.universe == universe &&
                    (kinds.isEmpty() || it.kind in kinds) &&
                    it.says(text.trim())
            }
            .sortedBy { !it.title.startsWith(text.trim(), ignoreCase = true) }
            .take(limit)

    private fun Item.says(text: String) =
        (creators.map { it.name } + title).any { it.contains(text, ignoreCase = true) }

    override suspend fun searchLists(text: String, universe: Universe) =
        lists(universe).first().filter { it.title.contains(text.trim(), ignoreCase = true) }

    override fun details(item: Item): Flow<Details> {
        val byThem = { other: Item -> other.creators.any { it.person == item.id } }
        val inside =
            if (item.kind == Kind.PERSON) DemoItems.tracks.filter(byThem)
            else DemoItems.tracks.filter { it.parent?.id == item.id }
        val others =
            if (item.kind == Kind.PERSON) DemoItems.albums.filter(byThem)
            else DemoItems.all.filter { it.kind == item.kind && it.id != item.id }
        // A person's albums have no title: the screen names them.
        val title = if (item.kind == Kind.PERSON) "" else "Also"
        return flowOf(Details(item, content = ItemList(inside), rows = listOf(Row(title, others))))
    }

    override suspend fun save(items: List<Item>, saved: Boolean) = done {
        val ids = items.map { it.id }.toSet()
        marks.update { it.copy(saved = if (saved) it.saved + ids else it.saved - ids) }
    }

    override suspend fun like(item: Item, liked: Boolean) = done {
        // A heart keeps it too. Taking the heart back does not take it out of the library.
        if (liked && item.kind != Kind.PERSON) save(listOf(item), true)
        marks.update { it.copy(liked = if (liked) it.liked + item.id else it.liked - item.id) }
    }

    override suspend fun finish(items: List<Item>, finished: Boolean) = done {
        val ids = items.map { it.id }.toSet()
        marks.update { it.copy(finished = if (finished) it.finished + ids else it.finished - ids) }
    }

    override fun lists(universe: Universe): Flow<List<UserList>> = lists.map { all ->
        all.filter { it.universe == universe }
            .map {
                UserList(
                    it.id,
                    it.universe,
                    it.title,
                    it.entries.size,
                    it.entries.mapNotNull { entry -> entry.item.cover }.take(4),
                )
            }
    }

    override fun entries(list: ItemId): Flow<List<Entry>> = lists.map { all ->
        all.find { it.id == list }?.entries.orEmpty()
    }

    override fun listsWith(item: ItemId): Flow<Set<ItemId>> = lists.map { all ->
        all.filter { list -> list.entries.any { it.item.id == item } }.map { it.id }.toSet()
    }

    override suspend fun createList(
        universe: Universe,
        title: String,
        items: List<Item>,
    ): Answer<ItemId> {
        val list = MadeList(ItemId("list-${made++}"), universe, title, items.map(::entry))
        lists.update { it + list }
        return Answer.Ok(list.id)
    }

    override suspend fun renameList(list: ItemId, title: String) = done {
        change(list) { MadeList(it.id, it.universe, title, it.entries) }
    }

    override suspend fun deleteList(list: ItemId) = done {
        lists.update { all -> all.filter { it.id != list } }
    }

    override suspend fun addToList(list: ItemId, items: List<Item>) = done {
        edit(list) { it + items.map(::entry) }
    }

    override suspend fun removeFromList(entries: Set<EntryId>) = done {
        lists.value.forEach { list -> edit(list.id) { all -> all.filter { it.id !in entries } } }
    }

    override suspend fun moveInList(entry: EntryId, before: EntryId?) = done {
        lists.value.forEach { list ->
            edit(list.id) { all ->
                val moved = all.find { it.id == entry } ?: return@edit all
                val others = all - moved
                val at = others.indexOfFirst { it.id == before }.takeIf { it >= 0 } ?: others.size
                others.take(at) + moved + others.drop(at)
            }
        }
    }

    private val pinned = MutableStateFlow(DemoItems.albums.take(2).map { it.id })

    override fun pins(universe: Universe): Flow<List<Pin>> =
        combine(pinned, lists(universe)) { all, lists ->
            all.mapNotNull { id ->
                DemoItems.all.find { it.id == id && it.universe == universe }?.let(Pin::OfItem)
                    ?: lists.find { it.id == id }?.let(Pin::OfList)
            }
        }

    override suspend fun pin(item: Item, pinned: Boolean) = pinList(item.id, pinned)

    override suspend fun pinList(list: ItemId, pinned: Boolean) = done {
        this.pinned.update { if (pinned) (it + list).distinct() else it - list }
    }

    override fun history(universe: Universe): Flow<List<Played>> {
        val now = Clock.System.now().toEpochMilliseconds()
        return flowOf(
            DemoItems.all
                .filter { it.universe == universe && it.kind != Kind.ALBUM }
                .mapIndexed { i, item -> Played(item, now - i * 3_600_000L) },
        )
    }

    override suspend fun clearHistory(universe: Universe) = done {}

    override suspend fun addFolder(location: String, name: String) = done {}

    override suspend fun removeFolder(location: String) = done {
        folders.update { all -> all.filter { it.location != location } }
    }

    override suspend fun scan() = done {}

    override suspend fun answer(item: ItemId, choice: Item?) = done {
        questions.update { all -> all.filter { it.item.id != item } }
    }

    override suspend fun cover(address: String) = Answer.Failed(Problem.NOT_FOUND)

    override fun textOf(item: Item) = item.id.value

    override fun itemFrom(text: String) = DemoItems.all.find { it.id.value == text }

    override fun letterOf(title: String) = title.take(1).uppercase()

    override suspend fun share(item: Item) = Answer.Ok(link)

    override suspend fun shareList(list: ItemId) = Answer.Ok(link)

    override suspend fun receive(link: String): Answer<Received> =
        when (link) {
            "album" -> Answer.Ok(Received(null, listOf(DemoItems.albums[1])))
            "list" -> Answer.Ok(Received("Dimanche soir", DemoItems.tracks.take(12)))
            else -> Answer.Failed(Problem.NOT_FOUND)
        }

    override suspend fun receive(file: ByteArray): Answer<Received> =
        Answer.Failed(Problem.NOT_FOUND)

    private inline fun done(change: () -> Unit): Answer<Unit> = Answer.Ok(change())

    private fun entry(item: Item) = Entry(EntryId("list-entry-${made++}"), item)

    private fun edit(list: ItemId, change: (List<Entry>) -> List<Entry>) =
        change(list) { MadeList(it.id, it.universe, it.title, change(it.entries)) }

    private fun change(list: ItemId, change: (MadeList) -> MadeList) = lists.update { all ->
        all.map { if (it.id == list) change(it) else it }
    }
}
