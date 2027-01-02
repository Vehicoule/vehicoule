package org.vehicoule.app.lists

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.vehicoule.api.Item
import org.vehicoule.api.Kind
import org.vehicoule.app.pictures.Cover
import org.vehicoule.app.res.Res
import org.vehicoule.app.res.question_found
import org.vehicoule.app.res.question_none
import org.vehicoule.app.res.questions
import org.vehicoule.app.res.questions_count
import org.vehicoule.app.res.questions_done
import org.vehicoule.app.settings.Alone
import org.vehicoule.app.settings.At
import org.vehicoule.app.settings.SettingRow
import org.vehicoule.app.settings.group
import org.vehicoule.app.shell.OpenedPage
import org.vehicoule.app.shell.block
import org.vehicoule.app.shell.blockColors
import org.vehicoule.app.shell.nothing
import org.vehicoule.design.res.Res as Design
import org.vehicoule.design.res.check

internal const val QUESTIONS = "questions"

/**
 * Items that nothing installed can open, and whose match is not sure: one at a time. What is
 * answered is remembered, and the next one comes.
 */
@Composable
internal fun QuestionsPage() {
    val actions = LocalActions.current
    val all by actions.library.questions.collectAsState()
    val question = all.firstOrNull()
    val id = question?.item?.id
    // The second touch of a fast one would answer a question nobody has read.
    var ready by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        delay(400)
        ready = true
    }
    OpenedPage(actions.places, stringResource(Res.string.questions)) {
        if (question == null)
            return@OpenedPage nothing(Design.drawable.check) {
                stringResource(Res.string.questions_done)
            }
        val answer = { choice: Item? ->
            if (ready) {
                ready = false
                actions.answer(question.item, choice) { ready = true }
            }
        }
        val count = question.choices.size
        group(
            "yours",
            { pluralStringResource(Res.plurals.questions_count, all.size, all.size) },
            top = 0.dp,
        )
        item("yours $id") { Found(Alone, question.item, null) }
        group("found", { stringResource(Res.string.question_found) })
        items(count, { "found $id $it" }) { i ->
            Found(At(i, count + 1), question.choices[i]) { answer(question.choices[i]) }
        }
        item("none $id") {
            SettingRow(At(count, count + 1), stringResource(Res.string.question_none)) {
                answer(null)
            }
        }
    }
}

/** What tells two versions of a track apart: who made it, its album and its length. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Found(at: At, item: Item, onClick: (() -> Unit)?) {
    val cover =
        @Composable {
            Cover(
                item.cover,
                if (item.kind == Kind.PERSON) CircleShape else MaterialTheme.shapes.medium,
                Modifier.size(56.dp),
                iconOf(item.kind),
            )
        }
    val about =
        @Composable {
            Text(
                listOfNotNull(item.by, item.parent?.title, item.durationMs?.let(::wholeTime))
                    .joinToString(" · "),
            )
        }
    val title =
        @Composable {
            Text(item.title, style = MaterialTheme.typography.bodyLargeEmphasized)
        }
    if (onClick == null)
        ListItem(
            modifier = Modifier.block(),
            shapes = at.shapes,
            leadingContent = cover,
            supportingContent = about,
            colors = blockColors(),
        ) {
            title()
        }
    else
        SegmentedListItem(
            onClick,
            at.shapes,
            Modifier.block(),
            leadingContent = cover,
            supportingContent = about,
            colors = blockColors(),
        ) {
            title()
        }
}
