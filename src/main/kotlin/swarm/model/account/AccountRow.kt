package swarm.model.account

data class AccountRow(val label: String, val coolUntil: Long, val fails: Int, val lastStatus: Int?, val lastProbe: Long?)
