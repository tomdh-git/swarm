package swarm.service.provider.limit

import swarm.model.provider.ProviderSettings
import swarm.service.provider.opencode.kilo.KiloKeyPool
import swarm.service.provider.opencode.requesty.RequestyKeyPool

/** Every limit behaviour a provider can name with "limits" in providers.json. A new one is registered here. */
enum class LimitKind(val configName: String, val create: (ProviderSettings) -> Limit) {
    ADAPTIVE("adaptive", { AdaptiveLimit(it.id, it.maximum, it.start) }),
    ACCOUNT_ROTATION("rotate-keys", { AccountRotationLimit(it.id, it.label, it.openCodeProvider) }),
    KILO_ACCOUNTS("kilo-keys", { KiloKeyPool.also { pool -> pool.probeModel = it.model } }),
    REQUESTY_ACCOUNTS("requesty-keys", { RequestyKeyPool });

    companion object {
        fun named(provider: String, configName: String): LimitKind =
            entries.firstOrNull { it.configName == configName }
                ?: error("provider $provider: unknown limits \"$configName\" (${entries.joinToString { it.configName }})")
    }
}
