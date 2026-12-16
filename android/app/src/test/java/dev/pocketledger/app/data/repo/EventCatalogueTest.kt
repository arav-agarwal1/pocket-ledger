package dev.pocketledger.app.data.repo

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/**
 * `EventRepository.CATALOGUE` against `docs/SPEC.md` §10, read from the document itself.
 *
 * **This test exists because the drift it checks for is silent and did real damage.**
 * `EventRepository` asserts each event's props match the catalogue exactly and drops a mismatch;
 * §10 is best-effort, so nothing surfaces. `export_generated` was emitted with `format` against a
 * catalogue entry declaring no props, and every one of those events was discarded from phase 9
 * until 2026-08-04 — with no crash, no log a merchant could see, and no number anywhere that would
 * have looked wrong rather than merely low.
 *
 * Reading the spec rather than restating it is the point. A second hand-maintained list would drift
 * from the first in exactly the way this is meant to catch.
 */
@DisplayName("§10 event catalogue")
class EventCatalogueTest {
    private val documented: Map<String, Set<String>> by lazy { readCatalogueFromTrd() }

    @Test
    @DisplayName("the app's catalogue matches §10's table exactly")
    fun catalogueMatchesTheTrd() {
        // `restore_prompt_shown` is §10's one server-side event: `bootstrap/probe` writes it for
        // the matched account, unauthenticated, and it never travels through the app's pipeline.
        val expected = documented - SERVER_EMITTED
        assertEquals(expected.keys, EventRepository.CATALOGUE.keys)
        expected.forEach { (name, props) ->
            assertEquals(props, EventRepository.CATALOGUE[name], "$name has the wrong props")
        }
    }

    /**
     * The regression itself, named.
     *
     * Both call sites pass `format`, `EventRepository` rejects anything else, and the catalogue is
     * what decides which of the two is right.
     */
    @Test
    @DisplayName("export_generated carries the format it is emitted with")
    fun exportGeneratedCarriesFormat() {
        assertEquals(setOf("format"), EventRepository.CATALOGUE["export_generated"])
    }

    @Test
    @DisplayName("the events added on 2026-08-04 are all present")
    fun theNewEventsArePresent() {
        listOf(
            "shop_renamed",
            "customer_updated",
            "customer_duplicate_warned",
            "customer_sort_changed",
            "owner_name_changed",
            "owner_photo_changed",
            "photo_removed",
            "analytics_consent_changed",
            "tips_shown",
            "tips_step_view",
            "tips_completed",
            "tips_skipped",
        ).forEach { name ->
            assertTrue(name in EventRepository.CATALOGUE, "$name is missing from the catalogue")
        }
    }

    /**
     * Parses §10's markdown table.
     *
     * The rows are `| \`name\` | \`prop\`, \`prop\` |`, and an em dash in the props column means
     * "none". A prop cell may carry a parenthetical describing the allowed values — `source`
     * (`typed` / `contact_picker`) — which is documentation of the value, not a second prop, so
     * everything from the first `(` is dropped.
     */
    private fun readCatalogueFromTrd(): Map<String, Set<String>> {
        // The working directory is the Gradle module by default and the repository root under some
        // runners. `LocaleResourceParityTest` resolves its resources the same way and for the same
        // reason — a test that only passes from one of the two is a test nobody trusts.
        val trd =
            sequenceOf(
                File("../../docs/SPEC.md"),
                File("../docs/SPEC.md"),
                File("docs/SPEC.md"),
            ).first(File::isFile)
        val lines = trd.readLines()
        val start = lines.indexOfFirst { it.startsWith("## 10.") }
        require(start >= 0) { "§10 not found in docs/SPEC.md" }
        val end = lines.drop(start + 1).indexOfFirst { it.startsWith("## ") }.let { start + 1 + it }

        return lines
            .subList(start, end)
            .filter { it.startsWith("| `") }
            .associate { row ->
                val cells = row.trim('|', ' ').split('|').map(String::trim)
                cells[0].trim('`') to parseProps(cells[1])
            }
    }

    private fun parseProps(cell: String): Set<String> {
        if (cell.isEmpty() || cell == "—") return emptySet()
        return cell
            .split(',')
            .map { it.substringBefore('(').trim().trim('`') }
            .filter(String::isNotEmpty)
            .toSet()
    }

    private companion object {
        val SERVER_EMITTED = setOf("restore_prompt_shown")
    }
}
