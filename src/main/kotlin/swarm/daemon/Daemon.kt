package swarm.daemon

import swarm.core.Bus
import swarm.core.BusEvent
import swarm.core.Config
import swarm.core.JSON
import swarm.core.Log
import swarm.core.str
import swarm.opencode.OpenCode
import swarm.providers.cli.CliWorkers
import swarm.providers.opencode.KiloKeyPool
import swarm.providers.opencode.OpenCodeProviders
import swarm.review.ChecklistUpdater
import swarm.workers.DelegatedTasks
import swarm.workers.Scheduler
import swarm.workers.WorkerRunner
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import kotlin.system.exitProcess

/** The daemon: keeps one worker per checklist item running.
 *  Layers (each calls only the ones below): HttpApi > Scheduler > WorkerRunner > providers > Store, OpenCode, core.
 *  SHADOW=1 OCD_PORT=4778 runs it observe-only: same events, decisions journaled as "would ...", no side effects. */
suspend fun daemon(): Unit = coroutineScope {
    // single instance = the port (the bind fails when another copy runs)
    try { HttpApi.serve() } catch (e: java.net.BindException) { println("ocd: port ${Config.PORT} busy, another ocd runs; exiting"); exitProcess(0) }
    if (!Config.SHADOW) File(Config.DIR, "ocd.lock").writeText(ProcessHandle.current().pid().toString())
    Thread.setDefaultUncaughtExceptionHandler { _, e -> Log.log("UNCAUGHT", e.stackTraceToString().take(400)) }

    Log.say("OCD started" + (if (Config.SHADOW) " (SHADOW: no side effects)" else "") + " port ${Config.PORT} maxrun ${Config.MAXRUN} (kotlin)")
    KiloKeyPool.init()
    // adopt: live units from the store, plus what the TypeScript daemon / old keeper left in its files
    run {
        val seen = LinkedHashMap<String, Triple<String, String, String>>()
        for (r in Store.liveUnits()) seen[r.id] = Triple(r.id, r.name, r.file)
        runCatching { JSON.parseToJsonElement(File(Config.DIR, "keeper-units.json").readText()).jsonArray }.getOrNull()?.forEach { e ->
            val o = e.jsonObject; val id = o.str("id") ?: return@forEach
            if (id !in seen) seen[id] = Triple(id, o.str("name") ?: "", o.str("file") ?: "")
        }
        WorkerRunner.adopt(seen.values.filterNot { it.first.startsWith("ext_") })
        if (!Config.SHADOW) runCatching { JSON.parseToJsonElement(File(Config.DIR, "keeper-queue.json").readText()).jsonArray }.getOrNull()?.forEach { e ->
            val o = e.jsonObject; Store.enqueue(o.str("id") ?: return@forEach, o.str("name") ?: return@forEach, o.str("file") ?: "", o.str("promptFile") ?: "")
        }
    }
    for (q in Store.queue()) if (WorkerRunner.units.containsKey(q.id)) Store.dropName(q.name)   // queue rows for sessions that are already live units
    Scheduler.ready = true                                                                        // adoption is done: from here on the scheduler may start things
    CliWorkers.restore()

    DelegatedTasks.restore()
    launch(Dispatchers.Default) { Bus.flow.collect { e -> WorkerRunner.onBus(e); Scheduler.onBus(e); HttpApi.onBus(e); DelegatedTasks.onBus(e) } }
    launch(Dispatchers.Default) { OpenCode.eventLoop({ DelegatedTasks.onEvent(it); WorkerRunner.onEvent(it) }, { shutdown -> Bus.emit(if (shutdown) BusEvent.OcShutdown else BusEvent.OcReconnected) }) }
    Scheduler.watchReviews()
    launch(Dispatchers.Default) {
        var tick = 0
        var passAt = System.currentTimeMillis()
        while (true) {
            delay(30_000)
            try {
                if (!Config.SHADOW && Config.TICK_EVERY_MS > 0 && !ChecklistUpdater.running && System.currentTimeMillis() - passAt >= Config.TICK_EVERY_MS) {
                    passAt = System.currentTimeMillis()                       // its own coroutine: a pass compiles for minutes
                    launch(Dispatchers.Default) { try { ChecklistUpdater.pass(asked = false) } catch (e: Exception) { if (e is CancellationException) throw e; Log.log("tick pass error", e.toString().take(160)) } }
                }
                if (!Config.SHADOW && ++tick % 10 == 0) Scheduler.sweepTriage()
                WorkerRunner.reconcile(); DelegatedTasks.reconcile()
                if (KiloKeyPool.auditDue) KiloKeyPool.audit(if (Config.SHADOW) "periodic (shadow)" else "periodic")
                OpenCodeProviders.default.let { kilo -> if (kilo.limits === KiloKeyPool) KiloKeyPool.retarget(WorkerRunner.live().count { OpenCodeProviders.of(it.name) === kilo }, kilo.max) }
                Scheduler.refill(); Scheduler.pump(); CliWorkers.tick()
            } catch (e: Exception) { if (e is CancellationException) throw e; Log.log("tick error", e.toString().take(100)) }
        }
    }
    WorkerRunner.sweep("start"); Scheduler.refill(); Scheduler.pump(); CliWorkers.tick()
    awaitCancellation()
}
