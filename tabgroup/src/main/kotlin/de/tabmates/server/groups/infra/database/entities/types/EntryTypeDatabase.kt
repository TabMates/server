package de.tabmates.server.groups.infra.database.entities.types

enum class EntryTypeDatabase {
    /**
     * A regular expense: money flows out of the group.
     * [paidBy] covered the cost; splits define what each participant owes.
     */
    EXPENSE,

    /**
     * An income event: money flows into the group (e.g. refund, reimbursement).
     * [paidBy] collected/received the money; splits define how it is distributed to participants.
     */
    INCOME,

    /**
     * A direct payment from one participant to another to settle outstanding debts.
     * [paidBy] sent the money; [receivedBy] received it. Splits are always empty.
     */
    SETTLEMENT,
}
