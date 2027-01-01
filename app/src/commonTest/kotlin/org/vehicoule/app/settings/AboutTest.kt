package org.vehicoule.app.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class AboutTest {
    @Test
    fun `a licence goes to the next line where the screen wants`() {
        val text =
            """
            The name

            Copyright (c) 2017 One
            Copyright (c) 2018 Two

            -----------------
               Free of charge, to any
               person.


            The end
            """
                .trimIndent()
        assertEquals(
            listOf(
                "The name",
                "Copyright (c) 2017 One\nCopyright (c) 2018 Two",
                "Free of charge, to any person.",
                "The end",
            ),
            paragraphs(text),
        )
    }
}
