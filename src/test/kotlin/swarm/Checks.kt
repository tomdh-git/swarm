package swarm

import swarm.review.Checklist
import swarm.core.JSON
import swarm.core.ProcResult
import swarm.core.py
import swarm.providers.cli.Window
import swarm.providers.cli.nextTry
import swarm.providers.cli.readyAt
import swarm.providers.cli.soonestReset
import swarm.providers.opencode.AdaptiveThreads
import swarm.providers.opencode.KeyRotation
import swarm.providers.opencode.OpenCodeProviders
import swarm.review.Closes
import swarm.review.Gate
import swarm.review.GateResult
import swarm.review.ReportJudge
import swarm.review.UnitReport
import swarm.review.Verdict
import swarm.workers.ActivityLabels
import kotlinx.serialization.json.*
import kotlin.system.exitProcess

/**
 * Checks of the daemon's own decisions (what counts as a finished report, what the gate said, what a unit is doing, how providers are defined).
 * Plain program, no test library: `./gradlew check` runs it.
 */
private var failed = 0
private var passed = 0

internal fun <T> expect(what: String, actual: T, wanted: T) {
    if (actual == wanted) passed++ else {
        failed++
        println("FAIL $what: wanted $wanted, got $actual")
    }
}

private fun reports() {
    val done = "- [x] X1.ab.c01 LIFT CHUNK range 0x1..0x2 | DONE 2026-01-01 oc_U-EX1.ab.c01.md gate OK\n- [ ] X1.cd LIFT\n"
    expect("reopening", Checklist.reopenIn(done, "X1.ab.c01", "why"), "- [ ] X1.ab.c01 LIFT CHUNK range 0x1..0x2 | REOPENED why\n- [ ] X1.cd LIFT\n")
    expect("nothing to reopen", Checklist.reopenIn(done, "X1.cd", "why"), null)
    expect("a finished report", UnitReport.closes("## NEXT\nDONE\n## LIFTCHECK\nGATE OK 0x1\nCLOSES? YES\n"), Closes(Verdict.YES, true))
    expect("an unfinished report", UnitReport.closes("## NEXT\nstill reading the listing\n").done, false)
    expect("an explicit no", UnitReport.closes("## NEXT\nDONE\nCLOSES? NO the call at 0x10 is unknown\n").verdict, Verdict.NO)
    expect("the last verdict counts", UnitReport.closes("## NEXT\nDONE\nCLOSES? NO\nlater\nCLOSES? YES\n").verdict, Verdict.YES)
    expect("a DONE heading needs a yes", UnitReport.closes("## DONE\nCLOSES? NO\n").done, false)
    expect("their own GATE OK, no verdict", UnitReport.closes("## NEXT\nwritten\nGATE OK\n").done, true)
}

private fun finisher() {
    expect("no section", ReportJudge.hasUnresolved("## NEXT\nDONE\n"), false)
    expect("says none", ReportJudge.hasUnresolved("## UNRESOLVED CALL\nnone\n\nCLOSES? YES\n"), false)
    expect("names a call", ReportJudge.hasUnresolved("## UNRESOLVED CALL\n0x10 call rax\n\nCLOSES? NO\n"), true)
    expect("a leftover no with a passing check", ReportJudge.proven("LIFTCHECK OK\nCLOSES? NO\n"), "LIFTCHECK OK\n" + ReportJudge.PROVEN)
    expect("nothing to replace", ReportJudge.proven("LIFTCHECK OK\nCLOSES? YES\n"), null)
    expect("no check output, no proof", ReportJudge.proven("CLOSES? NO\n"), null)
}

private fun gate() {
    fun result(out: String, code: Int?) = Gate.classify(ProcResult(out, "boom", code)).result
    expect("pass", result("log\nGATE OK 0x1\n", 0) is GateResult.Passed, true)
    expect("fail", result("GATE FAIL 0x1: no source\n", 1) is GateResult.Failed, true)
    expect("no verdict is a crash, never a failure", result("Traceback\n", 1) is GateResult.Crashed, true)
    expect("a timeout is a crash", result("GATE OK 0x1\n", null) is GateResult.Crashed, true)
}

private fun doing() {
    fun describe(vararg pairs: Pair<String, String>) = ActivityLabels.describe(JsonObject(pairs.associate { it.first to JsonPrimitive(it.second) }))
    expect("gate", describe("command" to "python tools/ctx/gate.py 0x10").first, "running the gate")
    expect("edit", describe("path" to "a/b/sub_1.cpp", "oldString" to "x"), "editing" to "sub_1.cpp")
    expect("write", describe("filePath" to "C:\\x\\notes.md", "content" to "x"), "writing" to "notes.md")
    expect("search", describe("pattern" to "x").first, "searching")
    expect("the lifted source wins", ActivityLabels.file("cat sub_ab.cpp readme.md"), "sub_ab.cpp")
}

private fun resets() {
    val roomy = listOf(Window(40.0, 900))
    val short = listOf(Window(100.0, 500), Window(20.0, 9000))
    val both = listOf(Window(99.0, 500), Window(100.0, 800))
    expect("an account with room", readyAt(roomy), 0L)
    expect("only full windows are waited for", readyAt(short), 500L)
    expect("two full windows: the later one", readyAt(both), 800L)
    expect("the first account to come back", soonestReset(listOf(both, short), 100), 500L)
    expect("a passed or untold reset is not a time", soonestReset(listOf(short, listOf(Window(100.0, 0))), 600), null)
    expect("a reset sooner than the planned check", nextTry(0, 1_800_000, 60_000), 65_000L)
    expect("a later reset keeps the planned check", nextTry(0, 1_800_000, 9_000_000), 1_800_000L)
    expect("no reset told", nextTry(0, 1_800_000, null), 1_800_000L)
    expect("the wait an error asks for", KeyRotation.retryAfterMs("""quota {"error":{"type":"provider.free-limit","retryAfterMs":60255000}}"""), 60255000L)
    expect("an error that asks for none", KeyRotation.retryAfterMs("""{"error":{"type":"provider.quota"}}"""), null)
}

private fun doneReports() {
    fun done(text: String) = java.io.File.createTempFile("report", ".md").run { deleteOnExit(); writeText(text); swarm.core.ProjectFiles.isDone(this) }
    expect("DONE under the NEXT heading", done("## NEXT\nDONE\n"), true)
    expect("DONE on the NEXT heading line", done("## NEXT DONE - unit complete\n\n## FILES\n"), true)
    expect("a next step that is not done", done("## NEXT\n- run the gate, then write DONE\n"), false)
}

private fun kiloKeys() {
    val budget = swarm.providers.opencode.KiloBudget(perKey = 3)
    repeat(3) { budget.record("a", 1000L + it) }
    budget.record("b", 2000L)
    expect("a used key has no room", budget.room("a", 3000L), 0)
    expect("the key with the most room is tried first", budget.order(listOf("a", "b", "c"), 3000L), listOf("c", "b", "a"))
    expect("an hour later it has room again", budget.room("a", 1002L + 3_600_000L), 3)
    budget.limit("c", 3000L)
    expect("a key that said it is limited rests", budget.room("c", 4000L), 0)

    val target = swarm.providers.opencode.UnitTarget(start = 8)
    var now = 10_000_000L
    fun step(units: Int, perKeys: Int = 9) = target.update(now, units, perKeys, 290, 24).also { now += 180_000L }
    expect("it grows two at a time", step(4), 10)
    repeat(6) { step(10) }
    expect("up to what the keys feed", target.current, 17)
    expect("fewer keys, fewer units at once", step(17, 5), 9)
    target.backoff(now)
    expect("a limit the keys do not explain takes two off", target.current, 7)
    expect("and nothing is added for a while", step(7), 7)
}

private fun providers() {
    fun config(json: String) = OpenCodeProviders.definitions(JSON.parseToJsonElement(json).jsonObject, 4).map(OpenCodeProviders::build)
    expect("built in", config("{}").map { it.id }, listOf("kilo", "zen"))
    expect("MAXRUN sizes the default provider", config("{}").first().max, 4)
    val added = config("""{"opencode":[{"id":"zen","max":2},{"id":"x","provider":"xai","model":"m","max":5,"start":2,"stallS":9}]}""")
    expect("configured providers follow the built-in ones", added.map { it.id }, listOf("kilo", "zen", "x"))
    expect("an override keeps the other fields", added[1].let { Triple(it.max, it.model.providerID, it.limits is KeyRotation) }, Triple(2, "opencode", true))
    expect("a new provider is adaptive and paced", added[2].let { it.limits is AdaptiveThreads && it.paced }, true)
    expect("it starts at its start count", added[2].cap, 2)
    expect("its own stall time", added[2].stallMs, 9000L)
    expect("a provider without a model is refused", runCatching { config("""{"opencode":[{"id":"y","provider":"p"}]}""") }.isFailure, true)
    expect("an unknown policy is refused", runCatching { config("""{"opencode":[{"id":"y","provider":"p","model":"m","limits":"magic"}]}""") }.isFailure, true)
    val trial = config("""{"opencode":[{"id":"kilo","abModel":"other","abPct":100}]}""").first()
    expect("a trial takes whole-function items", trial.modelFor("U-EX1.abc").id to trial.arm("U-EX1.abc"), "other" to "kilo-ab")
    expect("and nothing else", trial.modelFor("U-EQ1").id, "kilo-auto/free")
}

fun main() {
    reports()
    finisher()
    gate()
    doing()
    providers()
    resets()
    doneReports()
    kiloKeys()
    mcp()
    println("$passed passed, $failed failed")
    exitProcess(if (failed == 0) 0 else 1)
}
