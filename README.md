# Loyalty Program

A small CLI backend for a retail loyalty program: customers earn points on
purchases, redeem them for rewards, and are assigned a tier based on recent
spend. Points expire 12 months after they're earned.

Solution is plain Java + SQLite, no server or authentication layer.

## Running it locally

**Requirements:** JDK 17+ and Maven only (`sqlite-jdbc` is embedded via pom)

```bash
mvn package
```

This produces `target/loyalty.jar`, a self-contained executable jar (the
SQLite driver is bundled in via the shade plugin). Every command below is of
the form:

```bash
java -jar target/loyalty.jar <command> [args]
```

The database file defaults to `loyalty.db` in the current directory. Point it
elsewhere with `LOYALTY_DB_FILE=/path/to/other.db java -jar ...`. The schema
is created automatically on first run — there's no separate init step.

### Running the tests

```bash
mvn test
```

This runs the JUnit 5 suite in `src/test/java`:

- **`TierTest`** — boundary tests for `Tier.fromSpending(...)` at each of the
  four tier cutoffs (BRONZE / SILVER / GOLD / PLATINUM), including the exact
  cent just below and at each threshold.
- **`DatabaseTest`** — checks that `Database.connect(...)` succeeds, creates
  the `customers`, `rewards`, `purchases`, and `transactions` tables, is
  idempotent when called twice against the same file, and enables SQLite
  foreign-key enforcement on the connection it returns.
- **`LoyaltyServiceTest`** — the business-rule tests: customer and reward
  CRUD, `recordPurchase` (whole-dollar point earning, input validation),
  `getBalance` (including expiry), `redeem` (FIFO/oldest-lot-first
  consumption, insufficient-balance and unknown-customer/reward errors),
  `getTier` (trailing 12-month window, including purchases just outside it),
  and `getTransactionHistory`. Rather than going through
  `com.loyalty.db.Database`, these tests open their own connection via a
  test-only `TestSchema` helper, so service-layer behavior can be verified
  independently of schema setup (which `DatabaseTest` already covers on its
  own). A `MutableClock` test double is injected in place of the real
  `Clock`, so expiry and trailing-12-month tier tests are deterministic and
  don't depend on wall-clock time. Where a test seeds `purchases` or
  `transactions` rows directly with SQL instead of going through
  `recordPurchase`, it's to keep that test focused on the method it's
  actually exercising (`getBalance`, `redeem`, `getTier`) rather than also
  depending on `recordPurchase` working correctly.
- **`CliTest`** — checks that `Cli` wires arguments to `LoyaltyService`
  correctly and returns the right exit code (`0` success, `1` known
  business error, `2` usage error), using a real `LoyaltyService` rather
  than a mock (there's no mocking framework in the pom, and the service has
  no interface to mock against).

One can also manually manipulate the SQLite file with the `sqlite3` CLI.

**`Example`**: force-expire a customer's points

```bash
sqlite3 loyalty.db "UPDATE transactions SET expires_at = '2020-01-01T00:00:00.000Z' \
  WHERE customer_id = (SELECT id FROM customers WHERE username = 'alice') AND entry_type = 1;"
java -jar target/loyalty.jar balance alice   # now excludes the backdated points
```


### Walkthrough

```bash
# Set up a customer and a reward catalog
java -jar target/loyalty.jar add-customer alice "Alice Smith"
java -jar target/loyalty.jar add-reward coffee "Free Coffee" 50
java -jar target/loyalty.jar add-reward tshirt "Branded T-Shirt" 300
java -jar target/loyalty.jar catalog

# Earn points (1 point per whole dollar spent)
java -jar target/loyalty.jar purchase alice 19.99   # -> earns 19 points
java -jar target/loyalty.jar purchase alice 100      # -> earns 100 points

# Check balance / tier
java -jar target/loyalty.jar balance alice
java -jar target/loyalty.jar tier alice

# Redeem
java -jar target/loyalty.jar redeem alice coffee
java -jar target/loyalty.jar balance alice

# See the full earn/redeem ledger, including expiry dates
java -jar target/loyalty.jar history alice
```

### All commands

| Command | Args | Description |
|---|---|---|
| `add-customer` | `<username> <full_name>` | Register a customer |
| `add-reward` | `<name> <description> <cost_in_points>` | Add a reward to the catalog |
| `catalog` | | List rewards, cheapest first |
| `purchase` | `<username> <amount_in_dollars>` | Record a purchase, credit points |
| `balance` | `<username>` | Current redeemable point balance |
| `redeem` | `<username> <reward_name>` | Redeem a reward, if affordable |
| `tier` | `<username>` | Current loyalty tier |
| `history` | `<username>` | Full earn/redeem ledger for a customer |
| `customer` | `<username>` | Look up a customer's stored record |

Every command exits `0` on success, `1` on an expected business error
(insufficient balance, unknown customer, duplicate username, etc. — printed
as a clean message, not a stack trace), and `2` on a usage error (wrong
number of args, unparseable number, unknown command).


---

## Design

### Data model

```
customers(id, username, full_name, created_at)
rewards(id, name, description, cost)
purchases(id, customer_id, amount_cents, created_at)
transactions(id, customer_id, entry_type, create_timestamp,
             points_earned, purchase_id, earned_at,
             points_used, reward_id, used_at,
             points_left, expires_at)
```

The interesting design decision is `transactions`. Rather than storing a
single running balance per customer, every earn and every redemption is its
own row (an append-only ledger). This is the same shape you'd use for a bank
account or a real financial ledger, for the same reason: the balance is
always *derived*, not stored, so it can never silently drift out of sync
with the transaction history, and there's a full audit trail for free
(`history` command).

`transactions` is a single table shared by both entry kinds, distinguished
by an integer `entry_type` (`1` = EARN, `2` = REDEEM); which of the
EARN-only vs. REDEEM-only columns apply depends on that value. Each EARN row
is a "lot" of points from one purchase: it carries its own `earned_at` and
`expires_at` (`earned_at` + 12 months + 1 day), plus a `points_left` counter
that starts equal to `points_earned` and gets drawn down as it's spent. This
is what makes expiry and partial redemption work correctly together:

- **Balance** = sum of `points_left` across all EARN rows that haven't
  expired yet (`expires_at > now`).
- **Redemption** consumes EARN rows **FIFO** (oldest `earned_at` first).
  This matters: if a customer has an old lot about to expire and a newer
  one, you want redemptions to eat into the old lot first, so the customer
  doesn't lose points to expiry that they could have spent. Spending
  newest-first would strand the customer's oldest points and let more of
  their balance expire unused.
- **Expiry** doesn't need its own mechanism beyond the `expires_at` column
  and a `WHERE expires_at > ?` filter — see the trade-off section below.

REDEEM rows don't carry `points_left` or their own `expires_at` — they're
just a record that points were spent and on what (`points_used`,
`reward_id`, `used_at`). I considered recording exactly which EARN row(s) a
redemption drew from (a proper "allocations" join table), which would make
the audit trail even more precise, but decided the extra join table wasn't
worth it for what this exercise needs; the ledger already tells you when
points were earned, when they expire, and how many are left in each lot,
which is enough to explain any balance.

`purchases` is kept separate from `transactions` because it's the
source-of-truth for *tier* calculation (trailing 12-month spend), which is a
different question from "how many points are available." A purchase is
stored in cents (`amount_cents`, an integer) rather than a floating-point
dollar amount, to avoid classic float-rounding bugs when summing money.

### A real trade-off: expiry is evaluated lazily, not by a background job

The alternative I considered was a scheduled job that periodically scans
`transactions`, finds EARN rows past their `expires_at`, and zeroes out
`points_left` (or writes an explicit "expired" marker) so that expiry is a
state change that actually happens to a row.

I went with the lazy approach instead: every read (`balance`) and write
(`redeem`) simply filters on `expires_at > now()` at query time, and an
expired row's `points_left` is left untouched in the table forever.

- **Why lazy wins here:** it's simpler (no scheduler process, no missed-job
  risk, no "what if the job didn't run for a week" edge case), and it's
  always correct — the filter is evaluated against the real current time on
  every single request, so there's no window where a stale, pre-computed
  balance is wrong.
- **What it costs:** the ledger accumulates rows for lots that are long
  expired and will never be queried usefully again — there's no compaction.
  For a program with a very large customer base and years of history, that
  means `transactions` grows indefinitely and the "sum points left" query
  has to scan more historical rows than strictly necessary (mitigated here
  by the index on `(customer_id, entry_type, expires_at)`, so it's still an
  efficient per-customer range scan, not a full table scan). It also means
  there's no natural place to *notify* a customer that points are about to
  expire — a job that walks upcoming expirations is a reasonable thing to
  want, and a lazy-only design doesn't give you that for free.

At the scale implied by this exercise, I'd take the simpler, always-correct
option and revisit if/when the notification use case or table size actually
demanded it.

### What I'd change or add with more time

- **An HTTP API.** The service layer (`LoyaltyService`) doesn't know it's
  being called from a CLI — it's a plain class over a JDBC `Connection`
  with no I/O in its public methods. Wrapping it in a small HTTP layer
  (e.g. using `com.sun.net.httpserver.HttpServer` for zero dependencies, or
  Spring Boot for a fuller REST setup) would be a matter of adding a routing
  layer, not touching business logic.
- **Automated tests.** Added — see "Running the tests" above. With more
  time I'd add a couple of things this suite doesn't cover yet: a
  property-style test that redemption FIFO order holds across a randomized
  sequence of purchases/redemptions (not just a couple of hand-picked
  scenarios), and a test around SQLite's string-based timestamp comparison
  at very high precision (`transactions` stores millisecond timestamps as
  `TEXT`, and string comparison happens to sort correctly for that format,
  but that's worth pinning down explicitly rather than relying on it
  implicitly).
- **Concurrency.** `redeem` reads a balance and then writes updates in the
  same transaction, which is safe against a *single* connection running one
  command at a time (true here, since each CLI invocation opens its own
  connection and exits). It would need explicit row locking or a
  serializable isolation level if this became a live service handling
  concurrent redemption requests for the same customer.
- **Reward inventory/limits.** Right now a reward can be redeemed any number
  of times by any number of customers — there's no stock count or
  per-customer redemption limit, and no way to retire a reward from the
  catalog short of deleting its row.
- **Configurable tier thresholds.** Tier cutoffs ($100 / $500 / $2,000
  trailing 12-month spend) are hardcoded in `Tier.java`. In practice these
  would be business-configurable, probably via a `tiers` table rather than
  an enum.
- **Points-expiring-soon report.** Once there's an HTTP layer or a scheduled
  job of any kind, a "which customers have points expiring in the next 30
  days" query becomes very natural to add on top of the existing schema
  (it's the same `expires_at` filter, just for a near-future window instead
  of "now").

---

## AI Usage

There were several steps where I used Claude.ai to help me.

- **Create initial java project** Claude created for me a simple generic java project
  with main file, SQLite database machinery (schema consisted of a tiny table with 3
  columns). Using it as an example I created data models for retail loyalty program,
  database schema, and the logic for various operations.
- **Unit tests** After I made sure that the code works as I expect it to, I uploaded
  the project to Claude, and asked it to create a set of unit tests.
- **README.md** Finally, I uploaded my own README to Claude and asked it to edit and
  expand the documentation.