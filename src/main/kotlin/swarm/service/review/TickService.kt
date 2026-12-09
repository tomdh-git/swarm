package swarm.service.review

import java.io.File
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import swarm.client.gate.GateClient
import swarm.model.review.GateResult
import swarm.model.review.CachedGate
import swarm.model.review.ItemId
import swarm.model.review.TickOutcome
import swarm.model.review.UnitReport
import swarm.model.review.Verdict
import swarm.repository.checklist.ChecklistRepository
import swarm.repository.project.ProjectFileRepository
import swarm.repository.review.NativeSourceRepository
import swarm.repository.review.TickCacheRepository
import swarm.support.Logger
import swarm.support.Settings
import toolkit.files.TextFile
import swarm.support.exec
import toolkit.text.head
import toolkit.text.hex
import swarm.support.py

/**
 * Deciding one checklist item. A finished job's item is ticked only after the program check for its kind passes here:
 * the machine check is the review.
 */
class TickService {
    private val itemLocks = ConcurrentHashMap<String, Mutex>()

    /** ticked since the last report anyone asked for, so ticks the daemon made on its own are still reported once */
    val unreported = java.util.concurrent.ConcurrentLinkedQueue<String>()

    /** one decision at a time per item: a pass, a finished job and its finish handler all touch the same report */
    suspend fun <T> locked(itemId: String, block: suspend () -> T): T =
        itemLocks.getOrPut(itemId) { Mutex() }.withLock { block() }

    // ---- entry points ----

    /** check one item right after its job finished */
    suspend fun tickOne(itemId: String): TickOutcome {
        val outcome = decide(itemId)
        if (outcome is TickOutcome.Ticked) {
            unreported.add(outcome.id)
            Logger.say("TICKED", outcome.id)
            if (outcome.expand) expandPlans()
        }
        if (outcome is TickOutcome.Failed) Logger.note("TICK-FAIL", "U-E$itemId", outcome.why)
        return outcome
    }

    suspend fun decide(itemId: String): TickOutcome = locked(itemId) {
        if (itemId !in ChecklistRepository.openIds()) return@locked TickOutcome.Skipped
        val report = UnitReport.file(itemId)
        if (!report.exists()) return@locked TickOutcome.Skipped

        val claim = UnitReport.closes(TextFile.read(report, CodingErrorAction.IGNORE))
        // a missing CLOSES line is judged by the check alone; an explicit NO is never ticked
        if (!claim.done || claim.verdict == Verdict.NO) return@locked TickOutcome.Skipped

        when (val item = ItemId.parse(itemId)) {
            is ItemId.Lift -> checkFunction(item, report)
            is ItemId.Chunk -> checkChunk(item, report)
            is ItemId.Plan -> checkPlan(item)
            is ItemId.Other -> TickOutcome.NeedsLook(itemId)
        }
    }

    /** a ticked item that turned out not to work: open it again and tell the next worker why */
    suspend fun reopen(itemId: String, why: String): Boolean = locked(itemId) {
        val item = ItemId.parse(itemId)
        val reason = why.replace('\n', ' ').replace('|', '/').head(300)
        if (!ChecklistRepository.reopen(item, "${LocalDate.now()}: $reason")) return@locked false

        ProjectFileRepository.archivePrevOutput(item.unit, UnitReport.file(itemId))
        writeHint(
            itemId,
            "This item was ticked before but does not work, so it is open again. The source exists: fix it, do not " +
                "start over unless it is unusable. What fails: $reason\n",
        )
        unreported.remove(itemId)
        Logger.say("REOPENED", itemId, reason)
        true
    }

    /** new chunk items from validated plans */
    suspend fun expandPlans() {
        ChecklistRepository.exclusive { withContext(Dispatchers.IO) { py("tools/native_checklist_gen.py", "--expand") } }
    }

    // ---- the checks, by kind of item ----

    private suspend fun checkFunction(item: ItemId.Lift, report: File): TickOutcome {
        val (passed, why) = compile(item, item.rva, item.gateArg, report)
        if (passed && ChecklistRepository.tick(item, note(item.raw, "gate OK"))) return TickOutcome.Ticked(item.raw)
        return TickOutcome.Failed(item.raw, why.head(200))
    }

    private suspend fun checkPlan(item: ItemId.Plan): TickOutcome {
        if (!ChunkPlanService.isValid(ChecklistRepository.text(), item)) return TickOutcome.NeedsLook(item.raw)
        if (!ChecklistRepository.tick(item, note(item.raw, "chunk plan validated"))) return TickOutcome.Skipped
        return TickOutcome.Ticked(item.raw, expand = true)
    }

    /** a chunk needs its range covered, enough source lines, and a passing compile */
    private suspend fun checkChunk(item: ItemId.Chunk, report: File): TickOutcome {
        val range = ChecklistRepository.text().rangeOf(item.raw, "range")
        val coverage = range?.let {
            withContext(Dispatchers.IO) {
                exec(listOf("python", "tools/sigs/liftcheck.py", "--range", item.rva, it.start, it.end), Settings.GATE_TIMEOUT_MS)
            }
        }
        if (coverage != null && coverage.code == null) return TickOutcome.Failed(item.raw, "liftcheck did not finish")

        val covered = coverage?.code == 0
        var tooThin = if (covered) withContext(Dispatchers.IO) { NativeSourceRepository.densityFail(range!!) } else ""
        if (covered && tooThin.isEmpty()) {
            val (passed, why) = compile(item, item.rva, item.gateArg, report)
            if (!passed) return TickOutcome.Failed(item.raw, why.head(200))
            if (ChecklistRepository.tick(item, note(item.raw, "gate OK"))) return TickOutcome.Ticked(item.raw)
        }
        if (tooThin.isNotEmpty()) {
            val moved = withContext(Dispatchers.IO) { NativeSourceRepository.stubAway(range!!) }
            if (moved.isNotEmpty()) {
                tooThin += " | the stub source was moved to $moved: write the whole chunk body again from scratch " +
                    "(header, // CHUNK marker, translated code in ~60-line appended pieces, call quotes in #if 0)"
            }
        }
        val why = tooThin.ifEmpty {
            val firstLines = coverage?.out?.trimEnd('\n')?.split("\n")?.take(3)?.joinToString(" | ") { it.trim() }
            (firstLines ?: "no range").head(400)
        }
        if (range != null) {
            writeHint(
                item.raw,
                "Your chunk closed YES but `python tools/sigs/liftcheck.py --range ${item.rva} ${range.start} ${range.end} " +
                    "--explain` fails: $why . Fix exactly that: the chunk source needs the marker line " +
                    "'// CHUNK ${range.start}..${range.end}', every call as a PLAIN line '0xRVA  call ...' (two spaces, " +
                    "copied from the --explain output) inside an '#if 0 ... #endif' block, every instruction inside a " +
                    "cited '// 0xA..0xB' range. Rerun until LIFTCHECK OK, then CLOSES? YES.",
                append = true,
            )
            ChecklistRepository.update("chunk check failed; auto-hinted", listOf(item.unit))
        }
        return TickOutcome.Failed(item.raw, why.head(200))
    }

    // ---- the compile check ----

    /**
     * Passed and the check's last line. The verdict is cached per report and source state; a new failure writes the
     * compiler output as a hint and releases the item for one retry.
     */
    private suspend fun compile(item: ItemId, rva: String, argument: String, report: File): Pair<Boolean, String> {
        val state = withContext(Dispatchers.IO) { NativeSourceRepository.stamp(report, rva) }
        TickCacheRepository.get(item.raw)?.takeIf { it.key == state }?.let { return it.ok to it.line }

        val (line, passed) = when (val result = GateClient.run(argument).result) {
            is GateResult.Crashed -> return false to result.detail
            is GateResult.Passed -> result.line to true
            is GateResult.Failed -> result.line to false
        }
        TickCacheRepository.put(item.raw, CachedGate(state, passed, line.head(300)))
        if (!passed) hintCompileErrors(item, rva, argument, line)
        return passed to line
    }

    private suspend fun hintCompileErrors(item: ItemId, rva: String, argument: String, line: String) {
        val suffix = (item as? ItemId.Chunk)?.suffix ?: ""
        val log = File(Settings.PROGRESS_DIRECTORY, "gate/0x" + hex(rva).toString(16).uppercase() + suffix + ".log")
        val errors = if (!log.exists()) emptyList() else {
            TextFile.read(log, CodingErrorAction.IGNORE)
                .split("\n")
                .filter { " error " in it || "FAIL" in it }
                .map { it.trim() }
                .take(15)
        }
        writeHint(
            item.raw,
            "Your unit closed but `python tools/ctx/gate.py $argument` fails, so it is not done. Fix the compile / check " +
                "errors without changing behaviour, rerun until GATE OK, then CLOSES? YES. " +
                "Errors:\n$line\n${errors.joinToString("\n")}\n",
        )
        ChecklistRepository.update("gate failed; auto-hinted", listOf(item.unit))
    }

    private fun note(itemId: String, what: String) = "DONE ${LocalDate.now()} oc_U-E$itemId.md $what"

    private fun writeHint(itemId: String, text: String, append: Boolean = false) {
        val file = File(Settings.PROGRESS_DIRECTORY, "hints/$itemId.txt")
        if (append) TextFile.append(file, text) else TextFile.write(file, text)
    }
}
