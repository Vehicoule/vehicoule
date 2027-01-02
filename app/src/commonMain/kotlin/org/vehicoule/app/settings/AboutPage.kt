package org.vehicoule.app.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.app.lists.LocalActions
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.about
import org.vehicoule.app.res.about_why
import org.vehicoule.app.res.licences
import org.vehicoule.app.res.licences_why
import org.vehicoule.app.res.on_android
import org.vehicoule.app.res.on_mac
import org.vehicoule.app.res.public_domain
import org.vehicoule.app.res.source_code
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.block
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.open_in_new

private const val CODE = "github.com/Vehicoule/vehicoule"

/** The one place that says it: the build of each app reads this file too. */
@Composable
internal fun version(): String {
    val version by
        produceState("") { value = Res.readBytes("files/version.txt").decodeToString().trim() }
    return version
}

@Composable
internal fun AboutPage() {
    val places = LocalActions.current.places
    val links = LocalUriHandler.current
    val version = version()
    OpenedPage(places, stringResource(Res.string.about)) {
        item("app") {
            Column(
                Modifier.block().padding(bottom = 16.dp),
                Arrangement.spacedBy(4.dp),
            ) {
                Text("Vehicoule $version", style = MaterialTheme.typography.headlineSmall)
                Text(
                    stringResource(Res.string.about_why),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        item("code") {
            SettingRow(
                At(0, 2),
                stringResource(Res.string.source_code),
                CODE,
                end = { RowIcon(Design.drawable.open_in_new) },
            ) {
                try {
                    links.openUri("https://$CODE")
                } catch (_: IllegalArgumentException) {
                    // A phone without a browser: the address is there to read.
                }
            }
        }
        item("licences") {
            SettingRow(
                At(1, 2),
                stringResource(Res.string.licences),
                stringResource(Res.string.licences_why),
                leads = true,
            ) {
                places.open(LICENCES)
            }
        }
    }
}

/** What a licence asks to keep with the app: its whole text. Without a [title], there is none. */
internal enum class Licence(val title: String?, val read: suspend () -> ByteArray) {
    Apache("Apache 2.0", { Res.readBytes("files/licenses/apache.txt") }),
    Lgpl("LGPL 2.1", { Res.readBytes("files/licenses/lgpl.txt") }),
    Nucleus("MIT", { Res.readBytes("files/licenses/nucleus.txt") }),
    QuickJs("MIT", { Res.readBytes("files/licenses/quickjs.txt") }),
    CVector("MIT", { Res.readBytes("files/licenses/c_vector.txt") }),
    Skia("BSD", { Res.readBytes("files/licenses/skia.txt") }),
    Sqlite(null, { Res.readBytes("files/licenses/sqlite.txt") }),
    Bricolage("SIL OFL 1.1", { Design.readBytes("files/licenses/bricolage_grotesque.txt") }),
    GoogleSans("SIL OFL 1.1", { Design.readBytes("files/licenses/google_sans_flex.txt") }),
}

/** What others made and this app holds, [where] when it is in one of the two only. */
private class Part(val name: String, val licence: Licence, val where: StringResource? = null)

private val PARTS =
    listOf(
        Part("AccessKit", Licence.Apache, Res.string.on_mac),
        Part("AndroidX", Licence.Apache),
        Part("Bricolage Grotesque", Licence.Bricolage),
        Part("c-vector", Licence.CVector),
        Part("Coil", Licence.Apache),
        Part("Compose Multiplatform", Licence.Apache),
        Part("Google Sans Flex", Licence.GoogleSans),
        Part("Guava", Licence.Apache, Res.string.on_android),
        Part("jaudiotagger", Licence.Lgpl, Res.string.on_mac),
        Part("Kotlin", Licence.Apache),
        Part("Media3", Licence.Apache, Res.string.on_android),
        Part("mpv", Licence.Lgpl, Res.string.on_mac),
        Part("Nucleus", Licence.Nucleus, Res.string.on_mac),
        Part("OkHttp", Licence.Apache),
        Part("Okio", Licence.Apache),
        Part("QuickJS", Licence.QuickJs),
        Part("quickjs-kt", Licence.Apache),
        Part("Skia", Licence.Skia, Res.string.on_mac),
        Part("Skiko", Licence.Apache, Res.string.on_mac),
        Part("SQLDelight", Licence.Apache),
        Part("SQLite", Licence.Sqlite),
        Part("tao", Licence.Apache, Res.string.on_mac),
        Part("VorbisJava", Licence.Apache, Res.string.on_mac),
    )

@Composable
internal fun LicencesPage() {
    val places = LocalActions.current.places
    OpenedPage(places, stringResource(Res.string.licences)) {
        items(PARTS.size, { PARTS[it].name }) { i ->
            val part = PARTS[i]
            SettingRow(
                At(i, PARTS.size),
                part.name,
                listOfNotNull(
                        part.licence.title ?: stringResource(Res.string.public_domain),
                        part.where?.let { stringResource(it) },
                    )
                    .joinToString(),
                leads = true,
            ) {
                places.open("$LICENCES ${part.name}")
            }
        }
    }
}

/** The text of the licence of the part that is named at the end of [page]. */
@Composable
internal fun LicencePage(page: String) {
    val part = PARTS.firstOrNull { page == "$LICENCES ${it.name}" } ?: return LicencesPage()
    val text by
        produceState(emptyList<String>(), part) {
            value = paragraphs(part.licence.read().decodeToString())
        }
    OpenedPage(LocalActions.current.places, part.name) {
        items(text.size) { i ->
            Text(
                text[i],
                Modifier.block().padding(bottom = 16.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * These texts are cut for a wide screen: each paragraph is put back on one line, and goes to the
 * next where the phone wants.
 */
internal fun paragraphs(text: String): List<String> =
    text
        .lines()
        .map(String::trim)
        // Lines that are only drawn.
        .filterNot { it.isNotEmpty() && it.all { mark -> mark in "-=*" } }
        .fold(mutableListOf("")) { all, line ->
            val last = all.last()
            when {
                line.isEmpty() -> if (last.isNotEmpty()) all += ""
                last.isEmpty() -> all[all.lastIndex] = line
                // One name each.
                line.startsWith("Copyright (") -> all[all.lastIndex] = "$last\n$line"
                else -> all[all.lastIndex] = "$last $line"
            }
            all
        }
        .filter { it.isNotEmpty() }
