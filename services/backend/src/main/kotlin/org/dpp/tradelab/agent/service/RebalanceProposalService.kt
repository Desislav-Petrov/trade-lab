package org.dpp.tradelab.agent.service

import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

@Service
class RebalanceProposalService {
    companion object {
        const val PROPOSAL_STATE_KEY = "rebalanceProposal"
        const val SUPERSEDED_PROPOSAL_STATE_KEY = "supersededRebalanceProposal"
    }

    enum class AllocationMode { PLATFORM_RECOMMENDED, USER_SPECIFIED }
    enum class CashTreatment { INCLUDED, EXCLUDED }
    enum class RebalanceStatus { AWAITING_APPROVAL, APPROVED, DECLINED, SUPERSEDED }
    enum class TradeSide { SELL, BUY }

    data class TargetWeight(val ticker: String, val weight: BigDecimal)
    data class CurrentAllocation(
        val ticker: String,
        val quantity: BigDecimal,
        val currentPrice: BigDecimal,
        val currentValue: BigDecimal,
        val weight: BigDecimal
    )
    data class AllocationDrift(
        val ticker: String,
        val currentWeight: BigDecimal,
        val targetWeight: BigDecimal,
        val drift: BigDecimal
    )
    data class Trade(
        val ticker: String,
        val side: TradeSide,
        val quantity: BigDecimal,
        val estimatedPrice: BigDecimal,
        val estimatedValue: BigDecimal
    )
    data class ExpectedAllocation(val ticker: String, val weight: BigDecimal)
    data class RebalanceProposal(
        val conversationId: UUID,
        val userId: UUID,
        val accountId: UUID,
        val allocationMode: AllocationMode,
        val cashTreatment: CashTreatment,
        val targetAllocation: List<TargetWeight>,
        val baseValue: BigDecimal,
        val currentAllocation: List<CurrentAllocation>,
        val allocationDrift: List<AllocationDrift>,
        val trades: List<Trade>,
        val expectedAllocation: List<ExpectedAllocation>,
        val cashBalanceBefore: BigDecimal,
        val cashBalanceAfter: BigDecimal,
        val currency: String,
        val status: RebalanceStatus,
        val createdAt: Instant,
        val updatedAt: Instant
    )

    fun create(state: MutableMap<String, Any>, proposal: RebalanceProposal): RebalanceProposal {
        supersedePending(state)
        val now = Instant.now()
        val created = proposal.copy(
            status = RebalanceStatus.AWAITING_APPROVAL,
            trades = proposal.trades.sortedWith(compareBy<Trade> { it.side }.thenBy { it.ticker }),
            createdAt = now,
            updatedAt = now
        )
        state[PROPOSAL_STATE_KEY] = toState(created)
        return created
    }

    fun getProposal(state: Map<String, Any>): RebalanceProposal? =
        (state[PROPOSAL_STATE_KEY] as? Map<*, *>)?.let(::fromState)

    fun getPending(
        state: Map<String, Any>,
        conversationId: UUID,
        userId: UUID,
        accountId: UUID
    ): RebalanceProposal? = getProposal(state)
        ?.takeIf { it.status == RebalanceStatus.AWAITING_APPROVAL }
        ?.also {
            check(it.conversationId == conversationId) { "Rebalance proposal conversation does not match the session." }
            check(it.userId == userId) { "Rebalance proposal user does not match the authenticated user." }
            check(it.accountId == accountId) { "Rebalance proposal account does not match the conversation account." }
        }

    fun approve(state: MutableMap<String, Any>): RebalanceProposal = transition(state, RebalanceStatus.APPROVED)

    fun decline(state: MutableMap<String, Any>): RebalanceProposal = transition(state, RebalanceStatus.DECLINED)

    fun supersedePending(state: MutableMap<String, Any>) {
        val proposal = getProposal(state) ?: return
        if (proposal.status != RebalanceStatus.AWAITING_APPROVAL) return
        val superseded = toState(proposal.copy(status = RebalanceStatus.SUPERSEDED, updatedAt = Instant.now()))
        state[PROPOSAL_STATE_KEY] = superseded
        state[SUPERSEDED_PROPOSAL_STATE_KEY] = superseded
    }

    private fun transition(state: MutableMap<String, Any>, status: RebalanceStatus): RebalanceProposal {
        val proposal = requireNotNull(getProposal(state)) { "No rebalance proposal exists in this conversation." }
        if (proposal.status == status) return proposal
        check(proposal.status == RebalanceStatus.AWAITING_APPROVAL) { "Only an awaiting proposal can be changed." }
        return proposal.copy(status = status, updatedAt = Instant.now())
            .also { state[PROPOSAL_STATE_KEY] = toState(it) }
    }

    private fun toState(p: RebalanceProposal): Map<String, Any> = mapOf(
        "conversationId" to p.conversationId.toString(),
        "userId" to p.userId.toString(),
        "accountId" to p.accountId.toString(),
        "allocationMode" to p.allocationMode.name,
        "cashTreatment" to p.cashTreatment.name,
        "targetAllocation" to p.targetAllocation.map {
            mapOf("ticker" to it.ticker, "weight" to it.weight.toPlainString())
        },
        "baseValue" to p.baseValue.toPlainString(),
        "currentAllocation" to p.currentAllocation.map {
            mapOf("ticker" to it.ticker, "quantity" to it.quantity.toPlainString(),
                "currentPrice" to it.currentPrice.toPlainString(), "currentValue" to it.currentValue.toPlainString(),
                "weight" to it.weight.toPlainString())
        },
        "allocationDrift" to p.allocationDrift.map {
            mapOf("ticker" to it.ticker, "currentWeight" to it.currentWeight.toPlainString(),
                "targetWeight" to it.targetWeight.toPlainString(), "drift" to it.drift.toPlainString())
        },
        "trades" to p.trades.map {
            mapOf("ticker" to it.ticker, "side" to it.side.name, "quantity" to it.quantity.toPlainString(),
                "estimatedPrice" to it.estimatedPrice.toPlainString(), "estimatedValue" to it.estimatedValue.toPlainString())
        },
        "expectedAllocation" to p.expectedAllocation.map {
            mapOf("ticker" to it.ticker, "weight" to it.weight.toPlainString())
        },
        "cashBalanceBefore" to p.cashBalanceBefore.toPlainString(),
        "cashBalanceAfter" to p.cashBalanceAfter.toPlainString(),
        "currency" to p.currency,
        "status" to p.status.name,
        "createdAt" to p.createdAt.toString(),
        "updatedAt" to p.updatedAt.toString()
    )

    private fun fromState(p: Map<*, *>): RebalanceProposal = RebalanceProposal(
        conversationId = UUID.fromString(p.string("conversationId")),
        userId = UUID.fromString(p.string("userId")),
        accountId = UUID.fromString(p.string("accountId")),
        allocationMode = AllocationMode.valueOf(p.string("allocationMode")),
        cashTreatment = CashTreatment.valueOf(p.string("cashTreatment")),
        targetAllocation = p.lines("targetAllocation").map { TargetWeight(it.string("ticker"), it.decimal("weight")) },
        baseValue = p.decimal("baseValue"),
        currentAllocation = p.lines("currentAllocation").map {
            CurrentAllocation(it.string("ticker"), it.decimal("quantity"), it.decimal("currentPrice"),
                it.decimal("currentValue"), it.decimal("weight"))
        },
        allocationDrift = p.lines("allocationDrift").map {
            AllocationDrift(it.string("ticker"), it.decimal("currentWeight"), it.decimal("targetWeight"), it.decimal("drift"))
        },
        trades = p.lines("trades").map {
            Trade(it.string("ticker"), TradeSide.valueOf(it.string("side")), it.decimal("quantity"),
                it.decimal("estimatedPrice"), it.decimal("estimatedValue"))
        },
        expectedAllocation = p.lines("expectedAllocation").map { ExpectedAllocation(it.string("ticker"), it.decimal("weight")) },
        cashBalanceBefore = p.decimal("cashBalanceBefore"),
        cashBalanceAfter = p.decimal("cashBalanceAfter"),
        currency = p.string("currency"),
        status = RebalanceStatus.valueOf(p.string("status")),
        createdAt = Instant.parse(p.string("createdAt")),
        updatedAt = Instant.parse(p.string("updatedAt"))
    )

    private fun Map<*, *>.string(key: String): String = this[key] as? String ?: error("Invalid rebalance proposal field: $key")
    private fun Map<*, *>.decimal(key: String): BigDecimal = BigDecimal(string(key))
    private fun Map<*, *>.lines(key: String): List<Map<*, *>> =
        (this[key] as? List<*>)?.map { it as? Map<*, *> ?: error("Invalid rebalance proposal field: $key") }
            ?: error("Invalid rebalance proposal field: $key")
}
