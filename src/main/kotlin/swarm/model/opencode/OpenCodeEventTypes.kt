package swarm.model.opencode

/** The event type names, grouped by what the daemon does with them. */
object OpenCodeEventTypes {
    /** the model is producing something */
    val ACTIVITY = names(
        """
        session.reasoning.started session.reasoning.delta session.reasoning.ended
        session.text.started session.text.delta session.text.ended
        session.tool.input.started session.tool.input.delta session.tool.input.ended
        session.tool.progress session.tool.called session.tool.success session.tool.failed
        session.step.first-token session.step.streamed session.step.ended
        session.usage.updated session.compaction.delta
        """,
    )

    /** pure noise */
    val QUIET = names(
        """
        session.inbox.enqueued session.inbox.delivered session.inbox.delivery.changed
        session.instructions.updated session.metadata.updated session.viewed session.renamed
        session.model.selected session.agent.selected session.permissions session.moved
        session.shell.started session.shell.ended shell.created shell.exited shell.deleted
        form.replied form.cancelled permission.replied
        project.updated server.connected plugin.updated agent.updated command.updated config.updated
        integration.updated model.updated provider.updated reference.updated skill.updated websearch.updated
        filesystem.changed models-dev.refreshed worktree.updated worktree.created worktree.deleted
        vcs.updated lsp.updated ide.updated file.edited file.watcher.updated
        """,
    )

    /** worth one journal line each */
    val NOTED = names(
        """
        session.deleted session.archived session.unarchived
        session.revert.staged session.revert.committed session.revert.cleared session.inbox.cancelled
        mcp.status.changed mcp.resources.changed credential.switched credential.updated
        worktree.resolved vcs.branch.updated
        """,
    )

    private fun names(block: String): Set<String> = block.trim().split(Regex("\\s+")).toSet()
}
