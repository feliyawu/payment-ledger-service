# 5. Pessimistic row locks, acquired in ascending account id order

- Status: Accepted
- Date: 2026-10-21

## Context

A transfer reads balances, checks them, and writes new balances. Without coordination, two
concurrent transfers from the same account both read the old balance and one update is lost
(verified: removing the lock makes `TransferConcurrencyIT` lose money). Options:

1. **Optimistic locking** (`@Version`): no locks; a conflicting commit fails and must be retried.
   Cheap when conflicts are rare, but a busy ("hot") account, e.g. a merchant wallet, turns into
   a storm of failures and retries.
2. **Pessimistic locking** (`SELECT ... FOR UPDATE`): the second transaction waits for the first.
   Predictable under contention; the cost is waiting, and deadlock risk when several rows are locked.
3. **Serializable isolation**: correct, but every conflict becomes a serialization failure to retry,
   with the same hot-account problem as option 1.

## Decision

- `LedgerService.post` locks every account in the entry with `PESSIMISTIC_WRITE`
  (Hibernate emits `FOR NO KEY UPDATE` on PostgreSQL: blocks other writers but not FK checks).
- Locks are taken **one by one in ascending account id order** (a `TreeSet`). A global order
  makes a wait cycle impossible: A->B and B->A both try the lower id first, so one simply waits.
  (Verified: locking in line order makes `opposingTransfersDoNotDeadlock` fail with
  `deadlock detected`.)
- Locking happens before balances are read, so the checked balance is the current one.

## Consequences

- No lost updates and no deadlocks between postings, proven by `TransferConcurrencyIT`.
- Throughput on a single hot account is serialized. Acceptable for this scope; sharding the hot
  account into sub-accounts is the usual remedy at scale.
- Locks are held until commit, so transactions must stay short (no remote calls inside).
- No lock timeout is configured yet; a stuck transaction makes others wait. Revisit with
  `lock_timeout` when observability is added.
