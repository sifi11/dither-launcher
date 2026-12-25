package dev.sifi11.ditherlauncher

import dev.sifi11.ditherlauncher.home.Card
import dev.sifi11.ditherlauncher.home.CardLink
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class CardTest {
    @Test fun everyLinkIsKeptInOrder() {
        val args = listOf("news", "--link", "https://a.example/x One: a story", "--title", "News", "--link=https://b.example Two")
        assertEquals(listOf(CardLink("https://a.example/x", "One: a story"), CardLink("https://b.example", "Two")), CardLink.fromArgs(args))
    }

    @Test fun noLinksIsNotTheSameAsClearingThem() {
        assertNull(CardLink.fromArgs(listOf("news", "--title", "News")))
        assertEquals(emptyList<CardLink>(), CardLink.fromArgs(listOf("news", "--link", "")))
    }

    @Test fun aLinkNeedsAUrl() {
        assertEquals(CardLink("https://a.example", "https://a.example"), CardLink.parse("https://a.example"))
        assertThrows(IllegalArgumentException::class.java) { CardLink.parse("Just text") }
    }

    @Test fun aSavedCardComesBackTheSame() {
        val card = Card("news", "News", links = listOf(CardLink("https://a.example", "One")), refresh = "news.sh", updated = 5)
        assertEquals(card, Card.fromJson(JSONObject(card.toJson().toString())))
        val old = JSONObject("""{"id":"a","title":"A","body":"","updated":1}""")
        assertEquals(Card("a", "A", updated = 1), Card.fromJson(old))
    }
}
