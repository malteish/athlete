package malteish.athlete.strength

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import malteish.athlete.plan.Catalog
import malteish.athlete.plan.CatalogAbility
import malteish.athlete.plan.InMemoryPlanRepository
import malteish.athlete.plan.PlanExchange
import malteish.athlete.plan.PreviewResult

/** The synthetic plan of the stage 3 device test imports on a fresh installation (built-in references only). */
class AcceptancePlanTest {
    private val file = File("../../docs/acceptance-files/stage-3-plan.json")

    @Test
    fun `acceptance plan imports against the built-in catalogue`() {
        val abilities = listOf("aerobic-base", "max-strength", "strength-endurance", "pulling", "grip", "carrying", "jumping", "mobility", "technique")
            .map { CatalogAbility("athlete:$it", it) }
        val catalog = Catalog(exercises = Catalogue(emptyList()).planCatalog("en"), abilities = abilities)
        val result = PlanExchange(InMemoryPlanRepository(), { catalog }).preview(file.readText())
        assertTrue(result is PreviewResult.Ready, "rejected: ${(result as? PreviewResult.Rejected)?.errors}")
    }
}
