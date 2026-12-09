package swarm.controller.mcp.tool

import toolkit.mcp.success
import toolkit.mcp.toolSet
import swarm.service.provider.opencode.kilo.KiloAccountService

/** The stored Kilo accounts. */
fun kiloTools() = toolSet {
    tool("kilo_status", "Show the Kilo accounts: the active one and cooldowns, secrets masked.") {
        handle { KiloAccountService.statusReport() }
    }

    tool("kilo_list_accounts", "List the managed Kilo accounts as JSON (secrets masked).") {
        handle { KiloAccountService.statusReport() }
    }

    tool("kilo_rotate", "Put the active Kilo account on cooldown and switch to the next available one, live in opencode.") {
        val minutes = optionalNumber("cooldownMinutes")
        handle { KiloAccountService.rotate((minutes() ?: 60) * 60_000) }
    }

    tool("kilo_switch_account", "Switch the active Kilo account and clear its cooldown.") {
        val account = text("accountId", "Kilo managed account ID")
        handle {
            KiloAccountService.switchTo(account())
            success("accountId" to account(), "active" to true)
        }
    }

    tool("kilo_add_account", "Add a Kilo API key to the managed accounts.") {
        val key = text("key", "Kilo API key (masked in output)")
        val label = optionalText("label", "Optional label")
        handle {
            val (id, added) = KiloAccountService.add(key(), label())
            success("accountId" to id, "added" to added, "active" to (KiloAccountService.activeId() == id))
        }
    }

    tool("kilo_clear_cooldown", "Clear the cooldown of one Kilo account, or of all of them.") {
        val account = optionalText("accountId", "Account ID; omit to clear all")
        handle { success("cleared" to KiloAccountService.clearCooldown(account())) }
    }
}
