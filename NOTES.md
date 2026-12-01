# NOTES

## What I changed and why

**Per-user redemption limit**
- `Campaign.maxRedemptionsPerUser` maps the `max_redemptions_per_user` column. The column already existed in `schema.sql` with `DEFAULT 2` and was seeded in `data.sql`, but nothing read it.
- The field also defaults to 2 in Java. JPA writes every mapped column on insert, so the database default only applies to rows inserted outside JPA.
- `redeem` rejects a user who has reached the limit with the message `User redemption limit reached for this campaign`. It keeps the existing response contract: HTTP 200 with `result: FAILED`.
- The check counts the user's rows in the `redemption` table for that campaign, not the vouchers currently in `REDEEMED` status. So **a voucher voided after redemption still counts toward the limit**. The existing test `rejectsUserAfterCampaignRedemptionLimit` requires this: `user-99` has one redeemed voucher and one voided voucher, and must be rejected. It's a product decision I'd confirm. If a void is meant to be a refund, it should probably free the slot.
- `redeem` also rejects a blank `userId`, because an existing test (`rejectsBlankUserId`) expects that.

**Making it safe under concurrency**

Before this change, `redeem` had no transaction or locking. It read the state, checked it, and then wrote it. Two parallel requests from the same user could both pass the limit check. The same race already existed for redeeming one voucher twice and for losing stock decrements.
- `redeem` is now one `@Transactional` unit. It takes `SELECT … FOR UPDATE` locks: first the voucher row, then the campaign row, always in that order.
- The campaign lock serialises redemptions within a campaign, so the stock count and the per-user count are read and written atomically. The lock is in the database, so it also holds across multiple app instances that share a database.
- The audit HTTP call now runs in `afterCommit`. It used to run inside the request with no timeout. Now it can't hold row locks, and it only fires for redemptions that actually committed.
- `voidVoucher` uses the same voucher lock, so a void can't interleave with a redemption of the same code.

**Tests** (`RedemptionLimitTest`)

Each test builds its own campaign and vouchers, so it doesn't depend on the seed data or on test order. The tests cover:
- the default limit
- custom limits of 1 and 3
- a rejected redemption leaving the voucher and stock untouched
- other users not being affected
- the limit being per campaign
- voided vouchers still counting
- 10 concurrent redemptions by one user: exactly 2 succeed, and stock drops by exactly 2

## Noticed but deliberately not changed

- **Hardcoded audit API key** in `AuditClient`, sent in the request body. The key should be moved to config or a secret store **and rotated**, since it's in git history. I left it because rotating it needs the owners of the audit service. This is the first thing I'd raise.
- **`schema.sql` drops all tables on every boot** (`spring.sql.init.mode: always`). Against a real database, that wipes the data on every restart or deploy. It's fine for the H2 demo. A real fix is Flyway or Liquibase migrations, which is too big for this change. In production, the limit column would ship as an `ALTER TABLE … ADD COLUMN … DEFAULT 2 NOT NULL` migration.
- **The void endpoint** has no auth, can void an already-redeemed voucher, and doesn't restore stock. I wasn't sure of its intended semantics, so I left its behaviour alone.
- **Failures return HTTP 200** with `result: FAILED`. Storefront clients likely depend on that, so I kept it and did not switch to 4xx codes.
- **Smaller issues:**
  - `Optional.get()` throws on a missing campaign, which returns a 500.
  - `CampaignStatsService` runs one query per voucher, and its `redeemedCount` includes voided vouchers.
  - Statuses are plain strings, not an enum.
  - The services use field injection.
  - `voucher.code` and `redemption.voucher_id` have no unique constraints or indexes.

## What I'd do next with another day

- Add unique constraints and indexes: `voucher.code`, `redemption.voucher_id`, and `redemption(campaign_id, user_id)`.
- Introduce

## What did you get wrong first, and how did you notice?
- I notice I calls findByCodeForUpdate cause 500 error(TransactionRequiredException), and after that claude has remind me and fix it.