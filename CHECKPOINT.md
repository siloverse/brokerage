# CHECKPOINT

## 2026-10-30 — 0.2 skeleton

Done. Five context modules (`ledger`, `orders`, `engine`, `marketdata`, `portfolio`),
`app` assembles them, `venue` is a separate Boot app that depends on nothing here.
Spring Modulith 2.1.2 via the local catalog; `ModularityTest` green and the module map
prints exactly five modules, no beans. No database yet (arrives with 1.1).

Rule written today: a new Gradle module is justified only by a different consumer or a
different release lifecycle. A different layer is a package inside the module.

macgrant: two hiera lines under `profile::backend::services` (brokerage 10301,
venue 10401). Puppet generated, per service: a Traefik router on `websecure` with TLS
and a service pointing at the host IP and port, plus a Prometheus job with
`metrics_path: /actuator/prometheus`. All three checked after provisioning.

Lessons:
- `vagrant up` does not re-run puppet. The hiera change did nothing until
  `vagrant provision`; Traefik answered 404 until then.
- The observability bundle enables Micrometer's OTLP metrics push by default; the
  platform scrapes instead, so `management.otlp.metrics.export.enabled: false`.
- A `@file:` annotation must be the first line of a Kotlin file, before imports.
- Predictions for DNS / Traefik / Prometheus were not written down before provisioning.
  Do that next time; the step 7 exercise was half lost.

Next: 0.3, the Venue port.

## 2026-11-01 — 0.3 Venue port, design answers

Format: my first answer → final decision, and what changed my mind.

1. **Where does the port live?** Mine: `orders`, because orders is the one that talks to the
   venue and the engine → **kept**, with one wording fix: orders talks to `Venue` only and
   must not know which adapter stands behind it. Adapters: the FIX initiator in the internal
   package `orders.venue.fix`; the engine adapter in `app` (chapter 3). `engine` never imports
   `orders`, `orders` never imports `engine`. It is an *outbound* port: orders is both the
   owner and the only caller; the interface is public only so `app` can implement it.

2. **What does `submit` return?** Mine: the acceptance ("I have taken your order") →
   **changed to a receipt** (venue order id, "I have your request"). Reason: if the venue
   accepts and the response is lost, an acceptance that exists only as a return value is
   gone; so acceptance must also be a report, and then the return value is a second path for
   the same fact. FIX does the same: NewOrderSingle is answered by an ExecutionReport with
   ExecType=New on the stream.

3. **How do reports reach the broker?** Mine: batch files on S3/FTP polled every minute;
   no callbacks because they would slow the venue → **changed**. A one-minute poll breaks my
   own targets (p99 ack ≤ 100 ms, quote freshness ≤ 50 ms). A push does not slow the venue if
   it writes to its own log and sends from another thread; a slow consumer is handled by a
   bounded queue plus sequence numbers and resend. Port: `executions()` returns a
   `Flow<ExecutionReport>`; transport is the adapter's business. Decided the same day:
   transport is **FIX 4.4 over TCP** (plan 0.3b). Files stay for the daily execution list
   used by 2.7 / chapter 9.

4. **Ids.** Mine: client order id by the client; venue order id by the orders module;
   execution id by the venue; sequence number unknown → **two flipped**. Rule for an
   idempotency key: the *sender* creates it before the first attempt and resends it
   unchanged; the receiver stores it with the result and returns the stored result on a
   repeat. Hence: client order id (FIX ClOrdID 11) = broker, the key the venue dedupes on;
   venue order id (OrderID 37) = venue, an identifier, not a key; execution id (ExecID 17) =
   venue, per fill, immutable, the key the broker dedupes reports on; the user → broker hop
   has its own `Idempotency-Key` header; broker → ledger has the transfer key. Sequence
   numbers answer a different question, "did I miss one?", not "did I see this twice?".
   In FIX they are **per session** (MsgSeqNum 34), both directions; a gap triggers
   ResendRequest. Per-order ordering follows from one ordered session stream.

5. **Report types.** Mine: no answer → method: for each lifecycle state ask who learns the
   fact first. Venue-first facts become reports, named after FIX ExecType: `New` (accepted),
   `Rejected`, `Trade` (a fill, partial or last; the broker derives `filled` from
   LeavesQty = 0), `Canceled`, `Expired`, plus `OrderCancelReject` for a cancel of an order
   that is already done. Broker-only facts with no report: `pending_submission`,
   `submission_unknown`, `cancel_pending`, `cancel_unknown`, and `filled` itself.

6. **Price and quantity.** Mine: price as Long minor units, quantity as Double → **quantity
   changed to Long**. A double cannot hold 0.1 exactly; v1 is whole shares; fractional
   shares later become a Long in a fixed small unit, like cents. Ledger needs money =
   amount + currency code and position = quantity + instrument code, both summed in SQL.
   Value classes for ids, price and quantity so the compiler stops a Price going where a
   Quantity belongs.

Open: I still want to see the "callback slows the venue" claim fail or hold in a measurement
— drill for 0.3b: bounded outbound queue, slow broker, watch venue latency.

Next: `Venue.kt` + KDoc contract + `VenueContract` test fixture.

## 2026-11-03 — 0.3b day 0: FIX session layer read, restart exercise

Read: FIX Session Layer Technical Specification (June 2020), chapter 4 in full, 8.5–9 as
reference. Summary in my words: connections, sessions, Logon/Logout; sequence counters,
heartbeats, failure detection; resend, replay, gap fill, reset; validation, persistence,
crash recovery, business idempotency.

Exercise (broker crashed; store: inbound 4711 processed, outbound 300 sent; venue produced
4712–4720 meanwhile):
1. Broker sends Logon 35=A 34=301 — numbering survives a crash; expects inbound 4712.
2. Venue replies Logon 34=4721; broker sees 4721 > 4712, queues the Logon, sends
   ResendRequest 35=2 34=302 7=4712 16=0 (16=0 = "everything from here"; an explicit
   16=4720 also works but assumes knowledge the broker lacks).
3. Venue replays application reports with original 34, 43=Y, 122=OrigSendingTime, new 52.
   Heartbeats in the range are not replayed: SequenceReset-GapFill 35=4 43=Y 123=Y 36=<next
   real seq>. After 4720 and the queued Logon 4721, NextNumIn = 4722.
4. Loops: venue assigns NEW seq numbers to replays (gap never closes); broker discards every
   43=Y (throws away the fill); broker logs on with 300 or 1 (venue rejects, same state,
   same failure).

Follow-ups:
- Write-ahead: broker sends 301, crashes before storing NextNumOut=302, logs on with 301
  again → venue sees lower-than-expected without 43=Y → Logout + disconnect (spec "should").
  Rule: durably store the message AND the counter advance BEFORE writing to the socket.
  Storing only the counter avoids reuse but leaves nothing to replay.
- Missing history: venue store starts at 4716 → it must send GapFill 35=4 34=4712 43=Y
  123=Y 36=4716, then replay 4716–4720. Silence is not a recovery response: the broker
  keeps expecting 4712 forever. Sequence synchronization is NOT business reconciliation:
  the gap-filled range may have held fills → flag incomplete history, reconcile via
  lookup / 2.7.
- Already-applied trade re-delivered with 43=Y: two transactions. Session layer commits
  inbox row + inbound counter together; business layer commits execution-id dedup key +
  ledger + inbox "processed" together. Counter protects the session; execution id
  (port guarantee 2) protects the money. This is the transactional inbox of chapter 8.

Next: stage A, the wire, in a new `fix` module.

## 2026-11-03 — 0.3b stages A and B: the wire and the session layer

`fix` module, no Spring, no brokerage dependency. Packages by responsibility: `message`
(data model) ← `codec` (encoder, decoder, framer) ← `session` (state machine, message
factories) ; `store` (persistence) and `transport` (bytes in/out) stand alone.

Decisions:
- `MessageStore.append(encode)` hands out the number, persists message + counter advance,
  then returns: the write-ahead rule from the exercise, expressed in the type.
- File store = two append-only files, Awais's layout. Each file owns ONE fact
  (`messages.log` → outbound number, `inbound.log` → inbound number), so the two appends
  never need a transaction. Rule learned: when two writes seem to need a transaction,
  check whether one is a copy; delete the copy instead.
- Durability split: messages.log fsync per append (reused number = dead session);
  inbound.log not forced (lost tail = one harmless over-sized resend, absorbed by ExecID
  dedup). Measure the fsync floor in stage D.
- `FixSession` is a pure state machine (option 2): `connect / onBytes / onTick / send /
  logout / disconnected` → `SessionOutput`. The driver owns threads, transport and clock.
  Same shape the chapter 3 engine will have. Every rule is a deterministic test, no sleeps.
- Session rules as tests: store-before-send; in-order; gap → hold + one ResendRequest +
  drain; too-low with PossDup ignored, without → Logout; resend replays app messages with
  43=Y/122 and gap-fills admin + holes; heartbeat / TestRequest / disconnect on silence;
  Logon negotiates the interval (acceptor wins), 141=Y resets both and is echoed.
- Bug found by test: silence threshold used the configured interval, not the negotiated
  one. The acceptor's 20 s beat the initiator's 30 s and the TestRequest came 12 s late.

Stage B exit test green: 10 messages, link cut between 6 and 7, reconnect, each delivered
once, 7–10 PossDup, the heartbeat gap-filled. Day-0 exercise replayed as a test: broker
restarts from its store, logs on with the right number, detects the gap, recovers.

Open for stage C: the driver (threads + transport + reconnect/backoff), acceptor accepting
one session per CompID pair, application-level resend (spec 4.9) left to the application.

## 2026-11-04 — 0.3b stage C: order flow over FIX, the port proven end to end

- `fix.order`: the order-flow constants (tags, ExecType, OrdStatus, side, ord type) in the
  `fix` module because both sides speak them; meaning stays with the users.
- `venue.engine.VenueEngine`: the fake exchange as a pure state machine (messages + ticks
  in, replies out). Random-walk mid per instrument, pinned by `priceStep = 0`; crossing
  orders fill at the mid after `fillDelay`, in 1 or 2 executions; resting orders checked
  per tick and expired at the session close; duplicate ClOrdID → ExecType=I with the same
  OrderID (guarantee 1); cancel of a done order → OrderCancelReject; OrderStatusRequest →
  ExecType=I, unknown order → OrdStatus=8 + text "unknown order". 10 tests.
- `venue.fix.VenueFixServer`: acceptor + one session + engine; ticker drives fills. Replies
  are dropped while the broker is not logged on; the broker asks for status on return (2.6).
- `orders.venue.fix.FixVenue : Venue` (internal package, as decided in 0.3): submit waits
  for the first report with that ClOrdID to learn OrderID; lookup = OrderStatusRequest;
  executions() = shared flow with bounded replay; VenueUnavailableException is the "we do
  not know" outcome. `FixMapping` is the only file that knows FIX tags on the broker side.
- Test-only exception journaled: `venue` depends on `orders` + its test fixtures in
  `testImplementation` only, so the Venue port's contract runs here against the real FIX
  stack over a TCP socket. All four contract tests green.
- Two things the tests caught: (1) `runTest`'s virtual clock fires `withTimeout` the moment
  a coroutine waits on a real thread — the port's contract must run under `runBlocking`;
  (2) a listener that throws used to kill the driver's reader thread silently — now a
  `ListenerFailed` event, session carries on.
- Known gap: an ExecType=I answer carries no execution list, so `lookup().executions` is
  empty until the daily execution file (plan 2.7). Documented in FixMapping.

Next: stage D — chaos knobs on the venue's admin endpoint, guarantees 2 and 4 in the
contract, and the "do callbacks slow the venue" measurement.

## 2026-11-04 — 0.3b stage D: chaos knobs and the slow-consumer measurement

- `ChaosKnobs` on the engine, live through `PUT /admin/chaos` on the venue's HTTP port:
  fillDelay, partialFills, rejectRate, duplicateReportRate (same ExecID twice, new seq),
  phantomReportRate (a Trade for a FILLED order, ExecID `P-n`, order untouched). Actions:
  `/drop-connection` (socket closed, no Logout), `/reset-sequences` (venue forgets its
  counters; next Logon answered with 141=Y; the broker accepts the imposed reset, both
  restart at 1 — spec 4.4.3, now a FixSession feature with a test), `/price/{symbol}/{mid}`.
- Contract guarantees 2 and 4 added to `VenueContract` behind an `induceDuplicateReports()`
  hook: a report delivered twice carries the same ExecutionId and content under a new
  sequence number. Six contract tests green against the FIX stack; the in-process engine
  (chapter 3) will skip these two until it can be told to duplicate.
- `SessionDriver` grew a bounded outbound queue with a writer thread (`outboundQueueLimit`,
  0 = inline for comparison). A full queue drops the peer as a "slow consumer"; the store
  has every message, so the peer recovers by resend. Logout still flushes through the queue.

**The measurement** (broker listener sleeps 50 ms per report; 16 KB socket buffers so the
burst cannot hide in the kernel; venue sends as fast as it can for 3 s):

| mode | sends returned | send p50 | send p99 | outcome |
|---|---|---|---|---|
| inline (write under the lock) | 456 | 83 µs | 243 µs | sender WEDGED in a socket write, lock held, 0 heartbeats, no disconnect — the venue is hostage |
| queue = 2000 | 2482 | 14 µs | 94 µs | queue full → `Disconnect(slow consumer)`, venue free |

First attempt with default (multi-MB) buffers was also instructive: 20,000 reports never
blocked at all, and both modes lost the broker by the heartbeat rule ~2.4 s later, because
its reader thread was stuck in the slow listener and never answered the TestRequest.

Verdict on "callbacks slow the venue" (my 0.3 answer): FALSE as stated, TRUE in one specific
shape. A push does not cost the venue anything while the consumer keeps up or the buffers
absorb the burst. It costs everything the moment a blocking write happens inside the
session's critical section. The fix is not polling: it is a bounded queue, a writer thread,
and the decision to drop a consumer that cannot keep up, which sequence numbers make safe.
Same lesson as the conflated feed in the interview (Q3): bound the queue, disconnect the
slow client, let it resume from a sequence number.

0.3b DONE. Chapter 0 left: 0.4 numbers sheet, 0.4b load generator, 0.6 reflect.

## 2026-11-04 — Module layers: the architecture rule book

- Awais brought a generic modular-monolith rule set (api / application / domain /
  infrastructure inside each module, contract ownership table, dependency direction,
  event delivery rules). Reviewed against the repo: already true in shape, different in
  package layout. Adopted with three adaptations, written down in `docs/architecture.md`:
  Modulith needs `api` declared as a named interface (one `package-info.java` per module,
  Java because Kotlin has no package-info); the Venue port moves from the public package to
  `orders.application` because an outbound port belongs to the consumer's application layer;
  `fix` (protocol library) and `venue` (second executable, the counterparty) stay outside
  the monolith by design.
- Orders is reshaped: `domain` = Price, Quantity, Side, TimeInForce, the four ids,
  Instrument; `application` = Venue port, NewOrder, CancelOrder, ExecutionReport,
  VenueOrderView, TopOfBook, VenueUnavailableException (the port's vocabulary);
  `infrastructure.fix` = FixVenue, FixMapping, FixVenueConfig. `VenueContract` moves with
  the port. The other four modules get their empty `api` named interface now, so chapter 1
  builds ledger in this shape from day one.
- `LayersTest` (ArchUnit, in `app`) guards the inside of a module: domain imports no other
  layer and no framework; application never imports infrastructure; api depends only on
  api, the JDK and Kotlin. `ModularityTest` keeps guarding the walls between modules; its
  map now shows `NamedInterface: name=api` on all five. 121 tests green.
- Rule worth remembering: an `api` DTO is self-contained. Modulith would reject
  `ledger.domain.Money` in another module anyway, so `api` types cannot lean on `domain`.
- Reviewed how a few production services organise their packages before settling the inner
  layout. Flat technical-role packages at the root (builder, mapper, projector, consumer) and
  a `domain` that also holds persistence and framework code scale by file count only; the
  readable parts were always the feature slices. Rule adopted for brokerage: inside
  `application` and `domain`, sub-packages are concepts or use cases, never roles; role names
  only inside `infrastructure` feature slices; split at about a dozen files; create a
  sub-package when its chapter starts. First application of it: the port and its vocabulary
  moved to `orders.application.venue`, leaving room for `placement` and `reconciliation`.
  Worth borrowing in chapter 2: a command → executor state machine with a per-state table of
  allowed commands, with the table kept in one tested domain file.

## 2026-11-04 — 0.4: the numbers sheet

- `docs/numbers.md` filled from the interview inputs plus five own guesses (250 trading days,
  6.5 h session, 1.2 fills per order, 10 book events/s per instrument in drill mode, 7-day
  FIX log retention). Headlines: 48 commands/s and ≈ 100 FIX reports/s at peak against
  300 HTTP reads/s (1 : 6 writes to reads); ≈ 30 GB/year of which 20 GB in Postgres; the
  conflated feed is 20,000 updates/s ≈ 3 MB/s and does not change between 10 and 1,000
  instruments, because bandwidth scales with subscribers × subscriptions; the wire is never
  the first bottleneck, the slow consumer is.
- Measured the machine. Host NVMe: ≈ 320 fsyncs/s, 830 MB/s sequential. macgrant VM:
  ≈ 1,000 fsyncs/s, which is faster than the disk under it: VirtualBox acknowledges the
  flush from the host page cache. The honest durable-order ceiling is the host's 320/s
  (8× the 40/s peak); group commit is the way past it, and the three log strategies in
  chapter 3 differ mostly in who batches. The VM has 2 cores and 5 GB shared by everything,
  so CPU will saturate before disk in the load test.
- 0.6 answered early in section 7: WebSocket subscribers at 100× is the first input that
  breaks a physical limit (one network card); everything else at 100× is a software change
  on the same box. Second is ledger hot-row contention, which arrives before any size limit.

## 2026-11-04 — 0.4b: the load generator and the first latency numbers

- New `loadgen` module (a tool beside the monolith, outside the brokerage package tree like
  `fix` and `venue`): `Profile` (BASELINE = the interview workload, SKEWED = 90 % on one
  instrument), `OpenLoopScheduler`, `LatencyRecorder` on HdrHistogram, `Report` as the
  markdown table for `docs/numbers.md`, `Target` interface with `FixVenueTarget` as the
  first implementation. Quotes and portfolio reads are reported as "no target yet" until the
  broker has endpoints; the tool never invents numbers for them.
- **Open loop, not closed loop.** Requests go out on a fixed timetable whether or not the
  last one was answered, and latency is measured from the scheduled send time. A closed
  loop slows down exactly when the system does and hides the queue it causes (coordinated
  omission). The scheduler test proves it: a target that takes 400 ms still receives 50/s.
- Outcomes are OK / rejected / timeout / error / skipped, counted separately; only OK shapes
  the percentiles, so a fast reject can never flatter p99 (numbers.md section 6).
- Two wrong runs before the right one, both worth keeping:
  1. Run at 20:24 against the venue app: every submit "OK", every cancel rejected, no fills.
     The venue's session had closed at 17:30, so it answered each order with Rejected, and
     the adapter's `submit` treats any first report as a receipt. Fix: the target reads the
     first report itself (New or Trade = OK, Rejected = rejected) and the fill row counts
     Expired/Rejected, so a run outside the session is visible in the table.
  2. After restarting the venue with a late close: every submit timed out. The venue's
     `FileMessageStore` had kept the sequence numbers from run 1; the generator's fresh
     in-memory session logged on at 1, which is "sequence too low" to the venue. This is the
     restart exercise from day 0 happening for real. Fix: `FixVenueConfig.resetOnLogon`
     (141=Y), right for a throwaway session, wrong for the broker, whose store must carry the
     numbers across restarts.
- **First numbers** (baseline 40 orders/s + 8 cancels/s, 60 s, host loopback, no broker in
  the path): order acknowledgement p50 3.9 ms, p99 12.3 ms, max 33 ms, 2,400/2,400 OK;
  cancel p99 14.9 ms, 444/444; first fill p99 17 ms, 1,947 filled. PASS against the 100 ms
  mark with 8× headroom, and this is the floor: everything the broker adds in chapters 1–2
  (ledger hold, persistence, HTTP) sits on top of ~12 ms.
- Full build: 129 tests (fix 89, venue 21, loadgen 8, orders 6, app 5).

Chapter 0 left: nothing. 0.6 was answered in numbers.md section 7. Next: chapter 1 ledger,
which needs the `brokerage` Postgres database in macgrant.

## 2026-11-04 — Chapter 1 opens: the ledger owns its database connection

Awais writes the code from here; this journal records his decisions.

- **Database shape (Awais's decision, stricter than the plan's "schema per module").** One
  Postgres database `brokerage`; one schema *and one role* per module (`ledger`, `orders`,
  `engine`, `marketdata`, `portfolio`), each role owning only its schema; plus a reader role
  `brokerage` with USAGE and SELECT on every schema, including tables the modules' Flyway
  creates later (default privileges). The wall between modules is therefore in Postgres, not
  only in the Modulith test: the ledger's connection cannot see the orders schema at all.
  Proven with psql: ledger creates in `ledger` (ok), in `orders` (permission denied); the
  reader selects from a table created after provisioning (ok), inserts (permission denied).
  macgrant change kept as a separate puppet block; the siloverse block was not touched.
- **What that costs in the app.** Spring Boot auto-configures one datasource; we have one per
  module, so each module wires its own four beans by hand in `<module>.infrastructure
  .persistence`: Hikari pool (3 connections, the VM has two cores), `JdbcClient`,
  `JdbcTransactionManager`, and a Flyway on that pool with `schemas("ledger")` and
  `locations("classpath:db/migration/ledger")`. Bean names carry the module name because
  orders will define the same four next chapter. Rule that follows: every `@Transactional`
  names its manager (`transactionManager = "ledgerTransactionManager"`), or the first call
  fails the day the second datasource appears. The jdbc auto-configurations are excluded
  in `application.yml` so nothing is wired by accident in the single-datasource window.
- **Ledger uses JDBC, not JPA.** Chapter 1 is conditional updates, row locks and isolation
  levels; the SQL is the lesson and an ORM would hide it.
- Two surprises worth keeping: (1) `@Configuration class ... may not be final`: Kotlin classes
  are final and the `jvm-library` convention does not apply the Kotlin Spring plugin (the
  Spring Boot apps get it from their convention). Business modules with Spring beans add
  `id("org.jetbrains.kotlin.plugin.spring")`. (2) `*.macgrant-platform.test` stopped resolving
  on the host: a `vagrant up` started from a background job cannot answer sudo, so the host
  DNS trigger failed silently; `sudo scripts/configure-host-dns.sh` in a real terminal fixes it.
- Proof: `:app:bootRun` applied the baseline migration; `\dt ledger.*` as the reader shows
  `ledger.flyway_schema_history` owned by `ledger`. Build green, 129 tests.

Next: DDIA chapter 7, then 1.0 balance equations written here before any table.

## 2026-11-19 — 1.0 Balance equations and per-asset rules

Written before any table, as the plan demands. The tables in 1.1 must obey every line here.

### 1. The three equations

For one account:

- `booked = sum of its ledger entries`. What the account truly holds.
- `reserved = sum of its open holds`. What is set aside for orders that are still alive.
- `available = booked − reserved`. What the owner can still use.

Stored or computed:

| Value | Truth lives in | Also stored on the account row? | Why |
|---|---|---|---|
| booked | the entries, append-only | yes, as a cached column | summing every entry on every order is too slow; the cache is updated in the same transaction that writes the entries |
| reserved | the open holds | yes, as a cached column | same reason, and it gives every hold one row to lock (see the danger below) |
| available | nothing of its own | yes, as a column with `CHECK (available >= 0)` | the database itself then refuses an overdraft, whatever the code does |

The entries and the holds are the truth. The three columns are a copy kept for speed and for
the lock. A nightly check (1.4, chapter 9) recomputes them from the truth and must find no
difference. Rule: the cached columns change only in the same transaction as the entry or hold
that causes the change.

### 2. What a hold is

A hold is a reservation against one account for one order. It moves nothing and writes no
entry. It only raises `reserved`, so `available` drops and the same money cannot be promised
twice.

- **Buy order:** hold cash = limit price × quantity + the largest fee that could apply.
- **Sell order:** hold the shares, on the position account.

How a hold ends:

| Event | What happens to the hold | Entries written? |
|---|---|---|
| fill (whole or part) | consumed by the filled amount | yes: money and shares really move |
| cancel | the rest is released | no |
| expiry at session close | the rest is released | no |
| reject by the venue | all of it is released | no |

Only the venue's word ends a hold: a Canceled, Expired or Rejected report, or a fill. The
broker never releases on its own guess (guarantee 6 of the Venue port).

A hold has an amount, a consumed amount and a released amount.
`open part = amount − consumed − released`; the hold is closed when that is zero.
`reserved` is the sum of the open parts.

**Price improvement.** The hold was sized for the limit price. If the fill is cheaper, the
fill consumes only what it really cost, and when the order is fully filled the leftover open
part is released, with no entry. The money was never moved, so there is nothing to move back.

### 3. Two kinds of asset, balanced separately

- **Cash:** an amount in minor units (cents) of one currency. Long, never a float.
- **Position:** a number of whole shares of one instrument. Long.

An account holds exactly one asset: Alice has one EUR account and one account per instrument
she owns. Euros and shares are different things and are never added together.

**Balanced** means: inside one transfer, the entries for each asset sum to zero on their own.
A fill touches two assets, so it must balance twice:

| Entry | Asset | Amount |
|---|---|---|
| Alice cash → venue settlement cash | EUR | −5000 / +5000 |
| Alice cash → fee income | EUR | −100 / +100 |
| venue position → Alice position | ACME | −10 / +10 |

EUR sums to zero. ACME sums to zero. A transfer where either sum is not zero is refused.

### 4. Account types

| Type | What it is for |
|---|---|
| user | a customer's cash or position; the only type with holds, and the only type that may never go below zero |
| fee income | where the broker's fees land; the house's earnings |
| venue settlement | the other side of every trade and of every deposit and withdrawal; stands for the outside world, so it may be negative |
| suspense | a parking place for money or shares we cannot explain yet (a report for an unknown order, a mismatch found by reconciliation); it should be empty, and anything in it is a task for a human |

### 5. Decision: one ledger with an asset column

One `account` table and one `ledger_entry` table, each row carrying its asset (kind + code:
`CASH/EUR`, `POSITION/ACME`). Not two separate ledgers.

Why: a fill is one business fact that touches both cash and shares. With one ledger it is one
transfer, written in one transaction, balanced per asset by one rule. With two ledgers the
same fill would be two transfers that must be kept together by extra code, and that seam is
exactly where money and shares could drift apart. Holds, idempotency keys, the audit trail
and the nightly check are also written once instead of twice.

What we give up: the database cannot enforce "cents here, shares there" by table shape, so
the per-asset rule lives in code and in the nightly check; amounts of different meaning share
one column, so every query must filter or group by asset; and a mistake that sums across
assets is possible to write. The guard is the rule in part 3 and a test for it.

### The danger, and what stops it

Two buy orders from Alice arrive at the same moment. Each needs 51 EUR; she has 100
available. If both read `available`, both see 100, both pass, both insert a hold: 102
promised out of 100. In DDIA chapter 8 (2nd edition) terms this is **write skew**: each
transaction reads, decides, and writes a *different* row (its own hold), so neither blocks
the other under read committed or snapshot isolation.

What stops it: both holds must change the **same row**. Each hold does one conditional update
on the account row, `UPDATE account SET reserved = reserved + :x WHERE id = :id AND
booked − reserved >= :x`, and inserts the hold only if one row was updated. The second
transaction waits on the row lock, then re-checks the condition against the committed value
and fails. That is the book's "materialize the conflict", and it is why `reserved` is a
column and not only a sum. The `CHECK (available >= 0)` is the second net under it.
Task 1.5 proves each step with two psql sessions.

### Invariants the tables must keep

1. Entries are never updated or deleted.
2. Every transfer's entries sum to zero per asset.
3. `account.booked` equals the sum of its entries; `account.reserved` equals the sum of the
   open parts of its holds; `available = booked − reserved`.
4. A user account's `available` is never negative.
5. A hold changes only through fill, cancel, expiry or reject, each exactly once per venue
   report (the key is the UUID the orders module gave that execution when it first stored
   it; see the 1.1 entry).
6. The same idempotency key never creates a second transfer.

## 2026-11-20 — 1.1 The ledger tables

Awais wrote the migration by hand, one table at a time, and cut my first sketch down with
one rule: only what this chapter uses goes in; correctness constraints always stay; anything
speculative is named and left out. `V1__ledger_tables.sql`, four tables, 26 constraints.

- **accounts**: `id` bigint identity (internal, for foreign keys) plus `uuid` (public).
  `user_uuid` null for house accounts, tied to `type` by a check. `asset_type` + `asset_code`
  are the asset; for cash the code is the currency. `booked`, `reserved` cached;
  `available` is a generated column, so it cannot drift. The overdraft rule is one check:
  not a user account, or `booked − reserved >= 0`. One account per user per asset, with
  `NULLS NOT DISTINCT` so the house also gets exactly one per role and asset.
- **holds**: `reference` is the caller's UUID for what the reservation is for (today an
  order). Not a foreign key, and unique, so it is also the idempotency key for placing the
  hold. `amount`, `consumed`, `released`; no state column, the numbers say whether it is open.
- **transfers**: the header of one business fact. `kind` + `idempotency_key` unique. No
  amount, account or currency: a fill touches two assets and five accounts, so those live in
  the entries. Immutable.
- **ledger_entries**: transfer, account, signed amount. Bigint id only; nobody outside ever
  names an entry. Append-only. The truth behind `accounts.booked`.

Decisions made on the way, each one Awais's question:

- **Ids.** UUID (version 7, made in Kotlin; Postgres 16 has no `uuidv7()`) for what other
  modules see; bigint identity for internal keys. `GENERATED ALWAYS AS IDENTITY`, never
  `bigserial`: it refuses a hand-supplied id.
- **Idempotency key is always a UUID.** The venue's execution id is foreign text and only
  unique per venue. The orders module stores it at the gate (unique on venue + execution id),
  gives the row a UUID in the same insert, and passes only that on. A duplicate report dies
  at the gate; a duplicate event dies on `transfers_key_once`. The ledger never sees an
  outside identifier. Rule: uuid when we make the value, text when someone else does, and
  the gate turns the second into the first.
- **No optimistic locking.** Balances change by atomic statements
  (`SET booked = booked + :x`, with a `WHERE` condition for holds). A second transaction
  waits on the row lock and applies to the fresh value under read committed. No `version`.
- **Deposits take no hold.** A hold protects value that is about to leave an account that can
  run out. The settlement account cannot run out, and a hold on it would make one row the
  queue for the whole system.
- **Hold is a direct call, fill is an event.** Orders needs the answer before it sends the
  order; a fill is a fact nobody waits for. An adapter in `app` turns the event into the
  ledger's command, so the ledger imports nothing from orders.

Mentioned, not added: `state`, `updated_at` and a `transfer_events` table on transfers (when
a transfer can wait, fail or be reversed); a `reason` beside `holds.reference` (when a
withdrawal places a hold); the asset copied onto entries; scoping the key per user; and
every performance index (first two will be `ledger_entries(account_id)` and
`(transfer_id)`, after `EXPLAIN` shows the scan).

Proof: fifteen attempts to break a rule, run as the `ledger` role in a rolled-back
transaction, each refused by the constraint named for it (two were allowed on purpose: a
negative settlement balance, and the same key under a different kind).

One-time exception: `V1__ledger_tables.sql` replaces the empty `V1_0` baseline that was
already on main, because the only database that ever ran it was the dev VM. From here every
schema change is a new file.

Next: 1.2, deposits and withdrawals with an `Idempotency-Key`.

## 2026-11-22 — 1.2 Deposits (first half)

By hand first: the deposit as one psql script (transfer, two entries, two balance updates),
then two windows inserting the same key. The second insert waits for the first transaction
and is refused when it commits. That wait is the whole idempotency mechanism.

In code:

- **Packages.** DDD, feature first and role second, role folders from the first file:
  `domain/<aggregate>/{model,repositories}`, `application/<usecase>/{model,services}`,
  `infrastructure/persistence/{repositories,config}`, `infrastructure/web/{controllers,model}`.
  Repository interfaces live in `domain` beside their aggregate. Rule book updated.
- **Repositories without an ORM.** Three interfaces (`TransferRepository`,
  `AccountRepository`, `LedgerEntryRepository`) with `JdbcClient` implementations. Enums go
  to SQL as their names; a null user is matched with `is not distinct from`.
- **`DepositFundsService`**, one transaction on the ledger's manager. The transfer insert
  comes first with `on conflict do nothing returning id`: a row back means "new, go on", no
  row means "seen before, return the first receipt". Then both accounts are ensured, two
  entries written (+user, −settlement), and both balances moved with
  `set booked = booked + :amount`.
- **`POST /api/ledger/deposits`** with an `Idempotency-Key` header (a UUID). 201 for a new
  deposit, 200 for a replay, 400 for a bad amount.
- **V2** makes `transfers.idempotency_key` unique on its own. A key names one request; the
  kind adds nothing to that.

Tests: the service with Mockito mocks (`BaseUnitTest` carries the extension), and the
endpoint against a real PostgreSQL 16 container started by the `jdbc:tc:` URL in the test
configuration (`BaseIntegrationTest`). Ten concurrent requests with one key book once: one
201, nine 200. Twenty concurrent users leave every balance equal to the sum of its entries.

Mentioned, not added: loading Mockito as a start-up agent (the self-attach warning is
harmless on Java 21; it belongs in the build convention plugin); a test that stops the
database mid-transfer (needs the container object, so the bean style of Testcontainers).

Not yet done: the curl run against the VM database, which also applies V2 there.

Next: withdrawals, where `accounts_no_overdraft` must become a clean refusal.

## 2026-11-22 — 1.2 Withdrawals (second half)

A withdrawal is a deposit with the signs reversed (−user, +settlement) and one new rule: it
can be refused.

- **The refusal is in the update.** `takeFromAvailable` runs
  `update accounts set booked = booked - :amount where id = :id and available >= :amount`.
  One row changed means the money was there and is taken; zero rows means not enough.
  Checking and taking are one statement, so two withdrawals cannot both pass the check. The
  service throws `InsufficientFundsException`, the transaction rolls back, the controller
  answers 409. The `accounts_no_overdraft` constraint stays behind it as the safety net.
- **Two gates, two jobs.** The unique idempotency key stops the *same* request booking
  twice. It does nothing for two *different* withdrawals from one account: those meet at the
  account row. The second waits for the row lock, and under read committed PostgreSQL
  re-checks the `where` against the committed row before it decides.
- **Lock order.** Every transaction updates account rows in ascending `accounts.id`, in the
  deposit and the withdrawal alike. Two transactions then meet at the lowest shared row and
  the waiting one holds nothing the other needs, so no deadlock can form.
- **`AccountIdentifier`** (id + uuid) is what the repository hands back for an account, so
  the refusal can name the account without a second query.
- **A refused key is forgotten** (Awais's decision). The rollback removes the transfer row,
  so the same key sent again is judged fresh and can succeed once the money is there.
  Remembering a refusal needs a state on the transfer and a committed refusal; that returns
  when transfers get a state.
- **A negative amount** is refused by the command itself, as for a deposit. Without that
  rule a withdrawal of −50 would have been a free deposit.

`POST /api/ledger/withdrawals`: 201 new, 200 replayed, 400 invalid, 409 insufficient funds.

Tests: ten withdrawals of 30 from a balance of 100 at the same moment give exactly three 201
and seven 409, balance 10. Ten deposits and ten withdrawals for one user at the same moment
all succeed with no deadlock. A refused withdrawal leaves no transfer, no entry, and for a
new user no account.

Mentioned, not added: retry on `deadlock detected` (40P01); one repository method that takes
all balance changes and sorts them itself, so the order cannot be forgotten; a limit on the
settlement account (it must never go above zero, which the user-side rule already ensures).

Not yet done: the two-window run by hand and the curl run against the VM database.

Next: 1.3, holds.

## 2026-11-22 — 1.3 Holds, piece 1: place a hold

A hold is a reservation: it promises part of an account to an order so nothing else can
spend it in the time between the order and its fill. No money moves, so a hold writes no
transfer and no entry. Only `reserved` changes; `booked` stays; `available` drops.

- **One transaction, three steps.** Ensure the user's account (the hold row needs its id),
  insert the hold, reserve on the account.
- **The reference is the idempotency key.** `holds.reference` is the caller's UUID for what
  the hold is for (an order) and it is unique. The insert uses
  `on conflict on constraint holds_reference_once do nothing returning id`: no row back
  means "seen before", and the first hold's uuid is returned.
- **The check is in the update**, as for a withdrawal:
  `update accounts set reserved = reserved + :amount where id = :id and available >= :amount`.
  Zero rows means not enough available; the transaction rolls back and the hold row goes
  with it.
- **One rule, two users.** A hold and a withdrawal both test `available`, on the same row.
  So they queue on that row's lock and each sees what the other left. Five holds and five
  withdrawals of 30 on a balance of 100 at the same moment: exactly three succeed.
- **`InsufficientFundsException` moved to `domain/account`.** "Not enough available" is a
  rule of the account, not of one use case. Its message names no operation.
- **Commands are named `…Command`** (`DepositCommand`, `WithdrawalCommand`, `HoldCommand`),
  which leaves "Hold" free for the thing itself.

`POST /api/ledger/holds` with `{reference, userUuid, currency, amount}`: 201 placed, 200
same reference again, 400 invalid, 409 not enough available. No `Idempotency-Key` header;
the reference does that job.

Mentioned, not added: holds on positions (shares for a sell order; they arrive with the
fill); the orders module calling this directly instead of over HTTP (chapter 2); refusing
the same reference with a different amount (today the first hold is returned as it is).

Not yet done: the by-hand psql run for holds.

Next: piece 2, release a hold; then piece 3, the fill.

## 2026-11-22 — 1.3 Holds, piece 2: release a hold

A release gives the unused rest of a hold back to `available`: the order was cancelled or
expired. No money moves, so again no transfer and no entry.

- **Addressed by reference, not by hold uuid.** The caller always knows its own order uuid;
  it may never have seen our hold uuid (a timeout on the place call). The hold uuid stays
  the hold's public name in answers and logs.
- **Two statements, hold first.**
  `update holds set released = amount - consumed where reference = :reference and consumed + released < amount returning account_id, uuid, released`,
  then `update accounts set reserved = reserved - :released`. The "still open" test is in
  the first update's `where`, so two releases at the same moment free the money once.
- **Give back the rest, not the amount.** The first version returned `amount` and would
  have freed a whole hold after part of it was consumed. With a second open hold on the
  account nothing would have complained: the user could spend money promised elsewhere.
- **No `reserved - :amount >= 0` in the account update** (Awais's question). A `where`
  condition is for a business rule that can honestly be false and has an answer, like
  `available >= :amount` → 409. `reserved` going negative can only mean our own books are
  wrong. A `where` would make the update match nothing, silently, and the hold would be
  closed with the money still reserved. The table constraint fails the transaction instead,
  loudly, and the hold stays open.
- **Lock order, corrected.** The hold row first, then account rows in ascending id. The
  hold says which account to touch, so it has to come first; placing a hold already works
  that way. A transaction touches one hold, always before any account, so no circle forms.
- **Safe to repeat.** No open hold matched: one read by reference tells "already closed"
  (200, nothing to do) from "unknown" (404).
- **`find…` may find nothing and returns a nullable; `get…` must exist and fails if not.**
  The place flow uses `getUuidByReference` after an insert conflict, the release flow uses
  `findUuidByReference`.

`POST /api/ledger/holds/{reference}/release`: 200 released or already closed, 404 unknown
reference, 400 malformed reference.

Tests fake a partly consumed hold with direct SQL (`consumed` up, `reserved` down), because
the fill does not exist yet; they should call the real fill once it does.

Mentioned, not added: a partial release; remembering a release that arrives before its hold;
a fill that arrives after the release (the venue filled an order we had already cancelled —
it must still be booked, with no reservation behind it; piece 3).

Next: piece 3, the fill.

## 2026-11-23 — 1.3 Holds, piece 3a: the fill of a buy order

The fill is where money and shares really change owner. It is the first hold operation that
writes a transfer and entries, the first transfer that touches two assets, and the first
time shares exist in the ledger.

Example: a hold of 50,500 for "10 ACME at 50 € plus up to 5 € fee"; the venue reports 4
shares at 50 € with a fee of 2 €.

- **One `FILL` transfer, six entries, three pairs.** User cash −20,000 / venue settlement
  cash +20,000 (the price). User cash −200 / fee income +200 (the fee). Venue position −4 /
  user position +4 (the shares). EUR sums to zero and ACME sums to zero, each on its own.
  With a fee of zero the fee pair is skipped: the table refuses an entry of 0.
- **The hold is consumed by price plus fee**, with the check in the update:
  `update holds set consumed = consumed + :total where id = :id and amount - consumed - released >= :total`.
  The first version consumed the price only; the hold's rest and the account's `reserved`
  would then have drifted apart by the fee on every fill.
- **`settleReserved`** on the user's cash: `booked` and `reserved` both go down by the total
  in one statement, so `available` does not move. The hold had already set the money aside.
- **Two ids, two jobs.** `reference` (the order's uuid) finds the hold; the execution uuid
  is the idempotency key. One order has many fills, so the reference cannot be the key.
- **The transfer carries the hold id.** The table demands it for a `FILL`
  (`transfers_fill_has_hold`), so the hold is read first, then the transfer is inserted.
- **Order of work:** read the hold, insert the transfer (the gate), consume the hold, ensure
  the accounts, write the entries, update five account rows in ascending id. The hold row is
  locked before any account row.
- **The ledger reads the user and the currency from the hold's account.** The caller sends
  the instrument, the quantity, the price already multiplied, and the fee. The ledger does
  not multiply prices and does not trust a second copy of who the user is.
- **Instruments are text, currencies stay an enum.** `ensureAccount(type, assetType, code, user)`
  is the general form; the fill needs a position account per instrument and a fee income
  account.
- **`addToBooked` and `removeFromBooked` both take a positive amount.** One direction per
  method. (Mixing "remove" with a negative amount booked the deposit's settlement side the
  wrong way for a moment; the integration test caught it.)

`POST /api/ledger/fills` with the execution uuid as `Idempotency-Key` and
`{reference, assetCode, quantity, amount, fee}`: 201 booked, 200 same execution again,
400 invalid, 404 no hold for the reference, 409 the hold has too little left.

Tests: ten fills of 30 on a hold of 90 at the same moment book exactly three. Ten fills, ten
deposits and ten withdrawals for one user at the same moment all succeed with no deadlock
and exact books. Ten users filled in one instrument at once leave the venue's position at
exactly −20. The release tests now use the real fill instead of faking a consumed hold.

**Known gap, must be fixed:** a fill the hold cannot cover (the hold was already released,
or the fill costs more than was reserved) is refused with 409. A fill is a fact; refusing it
loses a real trade and the books stop matching the venue. The plan: take the rest from
`available`, and book what is still missing against the suspense account. It waits for the
sell side, which has the same problem with shares.

Mentioned, not added: the sell side (a hold on shares, the fill in the other direction);
`side` on the command; a check of the amount against the order's limit (orders knows the
limit, the ledger does not).

Next: piece 3b, the sell side; then the fill the hold cannot cover.

## 2026-11-24 — 1.3 Holds, piece 3b: the sell side

A sell is the buy turned around: the hold is on shares, and the fill brings money in.

- **A hold can sit on any asset.** `HoldCommand` names `assetType` and `assetCode` instead of
  a currency. For cash the code must be a known currency, so a typo cannot create a new cash
  account. `reserve` and `release` needed no change: `available >= :amount` means "enough
  free shares" on a position account.
- **The ledger reads the side from the hold.** A hold on a cash account is a buy, a hold on
  a position account is a sell. No `side` field: the caller sends nothing the ledger already
  knows, so the two cannot disagree.
- **The currency must be sent now.** In a buy the hold's account said which currency; in a
  sell the hold is on shares and nothing does. `FillCommand` carries `currency`.
- **The command is checked against the hold** before anything is written: a buy must name
  the hold's currency, a sell must name the hold's instrument. A mismatch is a 400; it means
  the fill was sent to the wrong order.
- **The sell fill, six entries:** user position −4 / venue position +4 (the shares), venue
  settlement cash −20,000 / user cash +20,000 (the price), user cash −200 / fee income +200
  (the fee, out of the proceeds). The hold is consumed by the number of shares, not by the
  money. The user's shares leave `booked` and `reserved` together; the cash is a plain
  credit of the price minus the fee.
- **The fee must be smaller than the price**, a rule of the command. Otherwise a sell could
  leave the user owing money.
- **One `fill`, two bookings.** Finding the hold, the checks, the transfer insert and the
  replay answer exist once; `bookBuy` and `bookSell` start at "consume the hold". The
  entries and balance updates stay two methods: they are mirror images, not copies.

Two mistakes worth remembering. The first sell consumed the hold by the money amount, so a
hold of 6 shares could never cover "20,000". And it used the hold's asset code as the
currency of the cash accounts, which in a sell is the instrument: euros would have been
booked on a cash account called ACME. A test now states that no cash account ever gets an
instrument as its code.

Tests: ten sells of one share on a hold of three at the same moment book exactly three.
Five buys and five sells for one user in one instrument at the same moment all succeed with
no deadlock and exact books. One user sells while another buys the same instrument, twenty
fills at once, and the venue's position ends exact.

Still the known gap, now on both sides: a fill the hold cannot cover is refused with 409.
Decided for the next piece: a confirmed fill is always booked, funded in this order — what
is left in the hold, then the user's free balance, then a `CUSTOMER_RECEIVABLE` account for
the rest (user-bound, zero or negative: the user owes the broker). User accounts never go
below zero. A released hold is never reopened. `SUSPENSE` stays for items we cannot
explain, never for a known debt. One new account type, no new tables, no transfer state.
Getting the money back (repayment, selling the position, write-off) is described then and
built later.

Next: the fill the hold cannot cover, for buy and sell together.

## 2026-11-25 — The ledger's services, rebuilt with three design patterns

No change in behaviour. The services had been extended piece by piece (deposit, withdrawal,
hold, buy fill, sell fill) and most review findings were of one kind: an entry and a balance
update written separately and disagreeing. The patterns move the repeated mechanics into one
place each. Names follow *Design Patterns* (GoF) and *Head First Design Patterns*.

- **Command.** One balance change on one account is a `Command` with `execute()`:
  `AddToBookedCommand`, `RemoveFromBookedCommand`, `SettleReservedCommand`,
  `TakeFromAvailableCommand`. The receiver is `AccountRepository`. The invoker,
  `TransferInvoker`, writes one ledger entry per command and executes them in ascending
  account id. So an entry and its balance change come from the same object and cannot
  disagree, and the lock order is written once. The services are the clients: a deposit is
  two commands, a fill is six. GoF's `Unexecute` is left out on purpose: a ledger never
  undoes, a correction is a new transfer.
- **Strategy.** `FillStrategy` with `BuyFillStrategy` and `SellFillStrategy`. Each knows
  which kind of hold it handles, how to check that a fill fits the hold, and how to book it.
  `FillService` is the context: it takes the strategy for the hold's asset type from a map
  and never mentions buy or sell.
- **Template Method.** `TransferTemplate.transfer` is the skeleton every transfer shares:
  prepare, insert the transfer (the idempotency gate), answer a replay, book, return the
  receipt. The primitive operations are `kind`, `idempotencyKey`, `prepare` and `book`; the
  hook is `holdId`. `prepare` is only for what must happen before the gate: the fill finds
  its hold and validates there; deposit and withdrawal prepare nothing.

Decisions on the way, each one Awais's question:

- **Which layer.** A pattern does not decide the layer; what a class knows does. The
  commands, the invoker and the strategies hold ledger rules and know only domain types, so
  they live in the domain, as plain classes. A `@Configuration` class in `application`
  declares their beans, because the domain carries no Spring. The template holds the
  transaction, the idempotency gate and the receipt, which are use-case concerns, so it
  lives in `application`.
- **Strategy or Template Method.** GoF: Template Method varies part of an algorithm by
  inheritance, Strategy varies all of it by delegation, and composition is preferred. Buy
  and sell are two whole ways to book: Strategy. The three transfer kinds share fixed steps
  and differ in one: Template Method.
- **One word, one meaning.** `DepositCommand`, `HoldCommand` and the others had no
  `execute()`; they are the input of a use case. They are now `…Instruction`. Request (HTTP),
  instruction (use case), command (one executable step).
- **`Fill` and `FillInstruction`.** `Fill` is the trade that happened (instrument, quantity,
  currency, amount, fee), a domain type the strategies read. The instruction adds what is
  about the request: the execution uuid and the reference.
- **No commands for holds.** A hold touches one account and writes no entry, and its steps
  depend on each other's results. A command suits a step that is decided up front and
  returns nothing.
- **The template method is not final.** The books make it final. Spring adds the
  transaction by subclassing the service, so the method must stay open; the annotation sits
  on the abstract class, which also makes the Kotlin plugin open it.

One mistake worth remembering: `RemoveFromBookedCommand` first carried a positive entry
amount. One small test on that one class named the line.

Mentioned, not added: Chain of Responsibility for the funding order of a fill the hold
cannot cover (the hold, the free balance, the receivable); Observer for `TransferBooked`
(task 1.6); the fill instruction holding a `Fill` instead of copying its fields; the amount
rules moving from the instruction into `Fill`.

Next: the fill the hold cannot cover.

## 2026-11-25 — 1.3 Holds, last piece: a fill is always booked

Until now a fill the hold could not cover was refused with 409. A fill is a fact: the venue
has executed the trade. Refusing it loses a real trade and the books stop matching the
venue. Now every fill is booked.

- **Three sources, in order.** What is left in the hold, then the user's free balance, then
  a `CUSTOMER_RECEIVABLE` account for the rest. The user's account never goes below zero;
  the receivable goes negative instead and reads "this user owes us this much". A released
  hold is never reopened. Suspense stays for what we cannot explain; a known debt is a
  receivable.
- **Migration V3.** One new account type, no new table. A receivable belongs to a user and
  can never be above zero.
- **Chain of Responsibility.** `HoldFundingHandler` → `AvailableFundingHandler` →
  `ReceivableFundingHandler`. Each takes what it can and passes the rest on. Pure
  calculation, so it lives in the domain and is tested without a database. The sell side
  uses the same chain, counted in shares.
- **Lock first, then decide, then write.** The first plan was "take what is there" updates
  that return the amount taken. That would lock the user's cash row before lower-id rows
  and break the lock order, and a command's amount would depend on an earlier command's
  result. Instead a fill locks the hold row and its account rows (`select … for no key
  update`, accounts `order by id`), reads the hold's rest and the free balance under those
  locks, decides the split in plain code, and writes with the commands as before.
- **Entries by funding source.** The user's side of a buy is one entry per source that paid.
  A normal buy has five entries, not six; price and fee stay separate on the receiving side.

Found by the concurrency tests, in the first run: **`for update` deadlocked.** Every fill
inserts a transfer that points at its hold, and the foreign key takes a weak lock on the
hold row (`for key share`). Two fills each held that and each asked for `for update`, which
conflicts with it. `for no key update` is what a normal update takes and does not conflict.
An explicit lock should be no stronger than the write it protects.

Also found: an old deposit test summed all settlement accounts before and read only the EUR
cash one after. It passed or failed depending on which test class ran first.

Decided, not built yet (Awais, after two outside reviews of the locking):

- An `OrderedLockManager` in the domain: a transaction declares an `AccountLockPlan` (every
  account it may change, and the hold), the manager locks in the one order and returns
  `LockedResources`; `TransferInvoker` refuses a command on an account that was not locked.
- The receivable is ensured up front and is part of the plan. Today it is found after the
  locks, which is safe only by an argument (the user's own account is a gate), not by
  construction. An empty receivable account is the price.
- Deposits and withdrawals lock through the manager too: one policy, no optional plan.
- The locking reads must run inside the ledger transaction.
- Later: a build rule for who may call what, a retry on deadlock (40P01), ordered account
  creation.

Lock ordering is not one of the book patterns; it is a concurrency rule. The patterns only
help to give it one home.

Tests: a fill after the release; a shortfall into the receivable; all three sources in one
fill; ten fills racing on one hold; ten fills on a balance that covers a third of them, cash
stops exactly at zero; a fill racing a release, where either order leaves the same books.

Not yet done: recovery of a receivable (repayment, selling the position, write-off); a fill
for a reference we have never seen.

Next: 1.4, the per-asset check; then the lock manager.

## 2026-11-25 — 1.4 Double entry, checked per asset

The ledger's promise is that value only moves; it never appears or disappears. Until now
only the tests checked that. Now the code checks it, in two places.

- **Per asset, not in total.** A fill moves euros and shares. +4 euros against −4 shares
  sums to zero and is still wrong. So the sum is taken per asset: `group by asset_type,
  asset_code`.
- **At write time.** `TransferInvoker` writes the entries, asks the database which assets of
  this transfer do not sum to zero, and throws `UnbalancedTransferException` if any. It asks
  before it touches a balance. The exception rolls back the entries and the transfer row.
  Every transfer goes through the Invoker, so a new transfer kind cannot unbalance the
  books, however its commands were put together. The price is one more query per transfer.
- **It is our bug, not the user's.** The exception is an `IllegalStateException` and is not
  mapped to a 4xx. It should be loud.
- **Over the whole ledger.** `GET /api/ledger/check` runs three rules over all rows and
  answers with what it found:
  1. every transfer sums to zero per asset;
  2. every account's `booked` equals the sum of its entries;
  3. every account's `reserved` equals what is still open of its holds.
- **Why both.** The check at write time catches a mistake in our code when it happens. The
  check over everything catches what went around the code: manual SQL, a bad migration, a
  restored backup.
- **Each rule sees what the others cannot.** One entry without a partner breaks rule 1 only.
  A balance changed without an entry breaks rule 2 only. A reservation without a hold breaks
  rule 3 only. The tests do each damage on purpose, inside a transaction that is rolled
  back, because all integration tests share one database.
- **SQL details.** `left join` so an account without entries is still checked; `coalesce`
  because the sum over no rows is `null`, not 0.
- **Not exposed to other modules.** The check sits in `domain/check`, `application/check`
  and the web layer; the ledger's `api` is still empty. The controller answers with its own
  web class, not with the domain report.

Mentioned, not added: a deferred constraint trigger that checks rule 1 at commit (it would
also stop manual SQL, and puts logic into the database); running the check every night and
alerting; comparing with the venue's and the bank's statements (chapter 9).

Not yet done: the three queries by hand in psql against the VM database.

Next: 1.5, the five isolation histories by hand.

## 2026-11-26 — 1.5 Isolation histories, by hand on the ledger tables

No code. Two psql windows against the VM database, on our own `accounts`, `transfers`,
`ledger_entries` and `holds`. Each run is a history: an exact order of steps of two
transactions. The check from 1.4 was run after each one.

The 1.4 by-hand run is done too: the three queries, each rule broken inside
`begin … rollback`.

Withdrawals: Alice has 100, two withdrawals of 30 at the same moment, each one reads the
balance, decides in the application, and writes the result back.

| History | Change | What the second one experienced | End |
|---|---|---|---|
| H1 | read committed | waited at its update, then succeeded | booked 70, entries 40: one update lost, no error |
| H2 | the read takes the lock (`for no key update`) | waited at the read, came back with the new number | correct |
| H3 | repeatable read | error 40001 after the wait; `commit` answered `ROLLBACK` | correct, one refused |

Holds: Alice has 100, two orders each want a hold of 60, each one reads, decides, inserts.

| History | Change | What the second one experienced | End |
|---|---|---|---|
| H4 | read committed, and repeatable read | nothing | holds of 120 on a balance of 100 |
| H4 | serializable | error 40001 at `commit` | correct |
| H4b | both also add to `accounts.reserved`; read committed | waited, then the constraint `accounts_no_overdraft` failed | correct, by the constraint |
| H4b | the same under repeatable read | error 40001 | correct |
| H4b | the check inside the update (`where available >= 60`) | `UPDATE 0` | correct, a clean refusal |

What they taught:

- **A lock at the write is too late.** In H1 the second withdrawal waited, and still wrote a
  number it had calculated before the wait. The mistake is made at the read.
- **Read committed looks again after a wait; the application does not.** `set booked =
  booked - 30 where available >= 30` is safe because the database re-reads the row and
  re-checks the `where`. A number carried in the application's memory is never re-checked.
  This is why the ledger works at read committed.
- **A locking read returns the newest row.** When the decision cannot fit in one statement
  (the fill splits an amount over three sources), lock at the read, then decide.
- **Repeatable read stops a lost update, not write skew.** It notices a changed row. In H4
  both wrote new rows, so there was nothing to notice.
- **Write skew:** both read the same data, each decides from it, each writes something that
  makes the other's decision false. Two fixes: serializable, or make both pass through one
  shared row. `accounts.reserved` is that row in our ledger.
- **40001 means: start the whole transaction again,** from the first read. Under
  serializable even `commit` can fail. After any error the transaction is dead and `commit`
  answers `ROLLBACK`.
- **Three levels of defence, seen in H4b.** The conditional update refuses cleanly
  (`UPDATE 0`, a 409). Without it the constraint still holds the line, as an error (a 500).
  Without both, the books break silently and only the 1.4 check finds it.
- **1.4 and 1.5 are one story.** The histories make the damage; the check finds it; the
  balance can be rebuilt from the entries, because the entries are the truth.

Not yet done: H5, serializable under load for five minutes, counting 40001. It needs the
load generator pointed at the ledger over HTTP.

Next: 1.6, `TransferBooked` as a Modulith event.

## 2026-11-26 — 1.6 The outbox: `TransferBooked` through the messaging library

The ledger now announces every booked transfer. The plan said "a Modulith event"; we used
our own messaging library instead. One outbox on the platform, not two, and the library has
the inbox for duplicates, which Modulith's registry has not.

The problem the outbox solves: a transfer and its announcement are two things. Commit first
and the process may die before the event is sent. Send first and the commit may fail. So the
event is written as a row, in the same transaction as the transfer. One commit, both or
neither.

- **The event.** `TransferBooked(transferUuid, kind)` in `ledger.api.messages.events`. Thin
  on purpose: everything in `api` is a promise. `kind` is text, not the domain enum. The
  wire name `ledger.transfer-booked` is written by hand.
- **Where it is published.** One line in `TransferTemplate`, after `book`. It covers
  deposits, withdrawals and fills. A replayed key returns earlier, so it announces nothing;
  a refused transfer rolls the row back with everything else.
- **The table.** Migration V4, `messaging_outbox`, the library's own definition. It sits in
  the ledger's schema and is written through a `JdbcTemplate` on the ledger's datasource.
  That is the whole trick: the insert joins the transaction `ledgerTransactionManager`
  opened for the transfer.
- **The way out.** The relay polls once a second, sends each row to RabbitMQ, and stamps
  `published_at` when the broker confirms. Measured by hand: between 40 ms and 0.9 s.
- **The way in.** `TransferBookedConsumer` in `portfolio`, `@Consumer(id =
  "portfolio-transfer-booked")`. It only logs. The queue is named after the id, with a retry
  queue and a dead-letter queue next to it.
- **Wiring.** `app.config.BrokerageMessagingConfiguration`: two connections (publish and
  consume, so a slowed publisher cannot starve the consumers), the topology declared at
  startup, the retry policy. The app does not start without RabbitMQ now.

Observability, switched on in the same piece:

- Logs and traces go to the VM by OTLP; metrics are still scraped by Prometheus.
- Three files: endpoints and 100 percent sampling in `application.yml`, a
  `logback-spring.xml` with the OTel appender, and one bean that installs the appender.
  Without that last call the appender drops every line and says nothing.
- **One trace across the outbox and the broker.** The request's trace context is stored in
  the outbox row's headers; the consumer continues it. Seen in Grafana: the HTTP request for
  35 ms, a gap, then the consumer for 1 ms, under one trace id. The caller had its answer
  before the consumer started. That is what asynchronous looks like on a timeline.
- The trace has two spans. SQL statements and the relay's send are not recorded.

Architecture rules that moved:

- `api` may depend on two packages of the messaging library (the `Event` marker, the wire
  names), nothing else.
- A sub-package of `api` needs its own `package-info.java` with `@NamedInterface("api")`.
  I first claimed the annotation's `propagate` switch does this. It does not; the
  architecture test showed it at once.
- `app`'s classes live under `brokerage.app`, so Modulith sees one module.

Tests: mocks first. The anonymous `Command` and `FundingHandler` in the tests became
Mockito mocks; the one class a mock cannot replace (a subclass of the abstract template)
moved to its own file. New: each service announces once, a replay and a refusal announce
nothing; on the real database a deposit leaves one unpublished row, the same key twice
leaves one row, a refused withdrawal leaves none.

Limits, known:

- One outbox per application: the library takes one `JdbcTemplate`. A second module with
  its own database cannot publish yet.
- No inbox yet. It lives in the consumer's database and `portfolio` has none. The first
  consumer that changes state needs it.
- No automatic test runs relay, broker and consumer together. Proven by hand.

Planned, not built: a `messaging-testing` module (outbox assertions, an in-memory
transport); outbox backlog metrics, SQL spans and a relay span, when we do observability for
production.

Next: the "break it" runs of chapter 1.

## 2026-11-26 — Break it, drills 1 to 3, observed with the tools first

The drills of chapter 1 are also where we learn observability. One loop for each: predict,
break, look **only** at the tools (Grafana with Prometheus, Loki and Tempo; the RabbitMQ
screen), write down what they showed and what they could not, then confirm with psql and
`check.sql`, then fix the break or improve the signal.

Before any drill: a baseline dashboard. Up, requests per second by status, errors, slowest
request, connection pool, error log lines, start time; later also requests in flight and
pool timeouts. You cannot recognise broken without having seen healthy.

**Drill 1: the process is killed between the hold insert and the commit.**

- The system: correct. No hold row, `reserved` unchanged. PostgreSQL rolled the transaction
  back when the connection dropped. A retry with the same reference works.
- The caller: `Empty reply from server`. It cannot know whether the hold happened.
- The tools: `up` at 0 within one scrape (15 s). Every other line **ends**; it does not go
  to zero. A dead app reports nothing, so a dashboard without `up` looks calm during an
  outage. The logs go silent with an ordinary last line; `kill -9` leaves no last words.
- Tracing loses the request that was in flight: a span is sent when it ends.
- Improved: one log line at the start of every endpoint (`hold requested: reference=…`),
  in the controller, before the transaction takes a connection. A request that died in
  flight is now one "requested" line with nothing after it, and a trace id Tempo never got.

**Drill 2: the same request twice, and five times at the same moment.**

- The system: correct. One transfer, two entries, one outbox row per key; every copy gets
  the same `transferUuid`. The winner of five was the second to arrive, not the first.
- The tools: status 201 means booked, 200 means replayed, so the metric already tells them
  apart. In Tempo only the winner's trace has the consumer span under it.
- A trap: `rate` and `increase` answered 0 for seven real requests. A counter that appears
  for the first time after a restart has no earlier point to compare with.

**Drill 3: a transaction holds a lock on one account and never finishes.**

Before the fix:

- One caller's retries emptied the pool. Its curl gave up after 40 s; the server-side
  request kept waiting and kept its connection. Three tries, three connections, pool of 3.
- Then the whole ledger was down for 3 min 20 s, for every user, because of one row.
- The outbox relay starved too: it takes its connection from the same pool.
- Three deposits were booked minutes after their callers had given up.
- Order of the signals: 201 rate and requests in flight within seconds; pool active 3 and
  pending after 80 s; errors after 110 s; the slowest-request panel showed the real number
  (279.6 s) only after it was over. A duration is recorded when a request ends, so the
  worst requests report last.
- The error said "no connection available". It pointed at the pool and hid the cause.

The fix, two settings on the ledger's datasource: `lock_timeout` of 2 s on every connection
(`connectionInitSql`), and 3 s instead of 30 s to wait for a connection.

After the fix, same break: the locked account's requests fail after 2.0 s with "canceling
statement due to lock timeout … in relation accounts"; the other user booked 90 deposits
without interruption; pool active 1, pending 0; no pool timeouts; relay delay 1.1 s; nothing
booked behind a caller's back. The damage stays where the problem is, and the error names
the cause.

Found on the way:

- **The VM's clock ran 3 min 48 s ahead** (its time service was installed but not running).
  Prometheus stamps points with the VM's time and the browser draws up to its own now, so
  the newest four minutes were drawn in the future and looked like a lag. When the tools
  disagree with what you know is happening, check the clocks first.
- `rate(...[1m])` needs a minute to show a change in full; `irate` reacts within one or two
  scrapes and is jumpy.
- I predicted the deposit would block at the balance update. It blocks earlier, at
  `ensureUserAccount`: the `insert … on conflict` waits for a row another transaction is
  changing. Awais had it right.
- Claude reads Grafana through a read-only (Viewer) service-account token.

Still blind: anything inside PostgreSQL (locks, open transactions); the outbox backlog.

Added after the drill: "busy" is not "broken". A lock timeout (SQL state 55P03) and "no free
connection" are answered with **503** and `Retry-After: 1`, by one `LedgerBusyAdvice` for
all ledger endpoints. Spring has no named exception for 55P03; it arrives as
`UncategorizedSQLException`, so the handler reads the SQL state and rethrows anything else.
The refused request leaves nothing behind and the same key works on the retry.

Not yet done: alerts; PostgreSQL ending sessions that sit idle in a transaction; the relay
on its own pool; a retry inside the app for a short lock.

Next: drill 4 (the event delivered twice), drill 5 (RabbitMQ down), drill 6 (a consumer
that throws).

## 2026-11-27 — Break it, drills 4 to 6: the outbox, the broker and the consumer

Same loop as before: predict, break, look at the tools only, then the truth. These three
changed no code in the brokerage. What they found belongs to the messaging library.

**Drill 4: the event delivered twice.** An outbox row's `published_at` was set back to
null, which is the state after a crash between "sent" and "stamped".

- The relay sent the row again: same message id, 138 s after the first time. The consumer
  ran twice.
- In Loki: two `transfer booked` lines with one trace id. In Tempo: the original trace now
  has the consumer span twice, and claims to be 138 s long. The trace context is stored in
  the row, so every delivery continues the first request's trace.
- On the dashboard: nothing. A duplicate is just one more successful delivery.
- No fix yet. Deduplication needs an inbox in the consumer's own database, and `portfolio`
  has none. Harmless today because the consumer only logs. At-least-once is a contract with
  two sides: the publisher delivers, the consumer makes a repeat change nothing.

**Drill 5: RabbitMQ down for three and a half minutes, under load.**

- Every deposit still answered 201, the slowest in 0.12 s. Callers noticed nothing.
- 337 events waited in `messaging_outbox`, the oldest for 219 s. When the broker came back,
  376 were delivered in two seconds: none lost, none twice, in the order they were booked.
- The app reconnected by itself; the RabbitMQ client heals its own connections.
- In the tools: the relay's warning once a second, the client's recovery errors, a trace
  with a 188 s gap between the request and the consumer.
- Not in the tools: how many events waited, and for how long. Only SQL could say.

**Drill 6: a consumer that throws** for one kind of event (a temporary line, removed).

- The withdrawal answered 201. The consumer was tried 3 times, 10 s apart, then the message
  was parked in the dead-letter queue with the cause in a header. `maxAttempts = 3` counts
  all deliveries: one try, two retries.
- Deposits behind it were consumed in between. The failing message gives up its place in
  the order.
- How the delay works: no timer in the app. A rejected message is dead-lettered from the
  main queue into a retry queue that nobody reads and whose messages live 10 s; when that
  time is over RabbitMQ dead-letters it back to the main queue. The attempt number is read
  from the `x-death` header the broker maintains.
- In Tempo: one trace with the request and three failed consume attempts. The best view of
  all six drills.
- Not good: the "failed attempt" and "parked in DLQ" log lines carry no trace id; each
  failed attempt is recorded as two spans; nothing counts parked messages; nothing sends a
  parked message again.
- The business view: the ledger booked a withdrawal that `portfolio` never processed. Each
  module is fine, together they disagree, and only the dead-letter queue knows.

Found on the way:

- The relay loads every pending row in one query without a limit, and that query scans the
  whole table every second (45,000 rows, never cleaned). The consumer is safe (prefetch 1)
  and the broker sets the publishing pace (one confirm per message); the risk is memory in
  our own app.
- I was about to add an index and a backlog metric to the ledger. Awais stopped it: the
  outbox table is the library's, and so are its index, its metrics and its cleanup. A user
  of a library should not have to know the library's queries. The test: would every user
  need exactly the same thing? Then it belongs in the library.
- The VM's clock drifted again, 23 s ahead, and its time service was off again.

The six drills in one table:

| # | Break | System | Outcome |
|---|---|---|---|
| 1 | process killed in the middle of a hold | correct | request logs |
| 2 | same request twice | correct | nothing needed |
| 3 | a lock never released | whole ledger down | lock timeout, 503 |
| 4 | event delivered twice | harmless today | waits for portfolio's database |
| 5 | broker down | correct | backlog metric, in the library |
| 6 | consumer throws | correct | five findings for the library |

What observability taught, across all six: metrics say that something is wrong, logs say
what, a trace says where in one request. A number recorded at the end of a request reports
the worst requests last. A dead process reports nothing, so "no data" is not "zero". And
after each drill the useful question was: what could the tools not show?

Next: one iteration on the messaging library ("outbox hardening"): how it owns its tables,
the index, backlog metrics, a batch limit, retention, and the findings of drills 4 to 6.
Then the load generator over HTTP, for H5 and the measurements.

## 2026-11-27 — Measure: the first number for the ledger

The load generator from chapter 0 can now drive the ledger over HTTP, and chapter 1 has its
number: **the p99 of a hold at 40 requests a second is about 20 ms.** The pass mark is 100.

- **The target.** `LedgerHttpTarget`, next to the FIX venue target. It maps the order flow
  onto the ledger: an order is a hold on cash, a cancel is a release. So the baseline
  profile runs unchanged, 40 holds and 8 releases a second, and nothing in the scheduler,
  the profile or the report had to change. The generator only speaks HTTP; it has no
  dependency on the ledger's code.
- **Open loop.** The generator keeps its timetable whether or not the last request was
  answered, and measures from the scheduled send time. Our curl loops in the drills waited
  for each answer, so they slowed down with the system. Fine for watching, useless for
  measuring.
- **Run twice.** Cold: p99 29.3 ms. Warm, three minutes later: 19.8 ms. The first run pays
  for the JVM compiling and for connections opening.
- **Two clocks.** Generator p99 19.8 ms, server-side histogram 16.4 ms for the same minute.
  The server does not see the network or the client, and its percentiles are estimated from
  buckets. The generator's number is the claim; the dashboard's is for watching.
- **The pool was 8 % busy.** A transfer holds its connection for about 5 ms, so one
  connection serves about 200 requests a second. Drill 3 emptied a pool of 3 because
  connections were held for minutes, not because 3 is small. How long a connection is held
  matters far more than how many there are.

The dashboard, built by hand and corrected panel by panel:

- `a and b` in PromQL does not draw both. It returns `a` where `b` exists. The pool panel
  had never shown `pending`.
- A panel without a chosen visualization draws nothing and says nothing.
- "No data" and "0" can both mean healthy: an error line only exists after the first error.
- Percentiles need histogram buckets, which the app did not export. Switching them on
  (`percentiles-histogram`) also renamed the in-flight metric (`…_gcount`).
- The in-flight count included Prometheus' own scrape, so it never read below 1.
- `increase` over a window stretches what it saw to the window's edges; it reported 2,806
  holds for a run of 2,400.

Not yet done: the same run on one hot account and at five times the load; H5, the ledger at
serializable.

## 2026-11-28 — Correction: last night's ledger numbers measured replays

Most of the load generator numbers from 2026-11-27 are wrong, and the mistake was mine.

- **What was wrong.** `LedgerHttpTarget` built a hold's reference from the order id only.
  The generator numbers its orders `r-1`, `r-2`, … in every run. So the second run sent the
  references of the first, and the ledger did what it must: it recognised them and answered
  200, "already placed", without doing the work. Idempotency was correct. The test was not.
- **What that invalidates.** Counted from the server's own status codes:

  | Run | new holds (201) | replays (200) | reported p99 |
  |---|---|---|---|
  | first run, cold | about 1,600 | about 400 | 29.3 ms |
  | second run, "the baseline" | 0 | 2,400 | 19.8 ms |
  | one hot account | 0 | 2,400 | 30.0 ms |
  | five times the load, pool 3 | 9,600 | 2,400 | 138 ms |
  | five times the load, pool 10 | 0 | 12,000 | 27.9 ms |
  | serializable, 5 minutes | 0 | 12,000 | 24.5 ms |
  | serializable, hot account | 0 | 2,400 | 28.3 ms |

  So "p99 of a hold is 19.8 ms" was the p99 of a replay. "One hot account costs only
  10 ms" was never tested: replays do not touch the account row. "A pool of 10 fixes the
  tail" compared real holds with replays. And "the median is better at five times the load",
  which I could not explain, was replays being cheaper than holds.
- **What still stands.** The run at five times the load with the pool of 3 was mostly real
  work, and its picture (median unchanged, a long queue for a connection) is real. The
  dashboard lessons stand. The warm-up effect is unproven: the "warm" run was the replay
  run.
- **How it was found.** The serializable runs showed zero failures, on one hot account too,
  where a hold and a release arrive within 0.1 ms of each other every 125 ms. That could not
  be right. A direct test (40 pairs of one hold and one release at the same moment) failed
  39 times out of 40. The server's counters then showed every hold of the run answered 200.
- **The signal was on our own dashboard.** Drill 2 taught "201 means booked, 200 means
  replayed", and the requests panel splits by status. I looked at latency and did not look
  at what the requests had done.
- **The fix.** A run id is part of every reference. And a hold answered with 200 is counted
  as an **error** by the generator, so a run that does no real work fails loudly. The
  generator's own rule already said it: a fast failure must never flatter the latency.

A measurement is only as good as the check that the system did the work. Count the rows,
or count the status codes, before reading the latency.

Done the same night, see the next entry.

## 2026-11-28 — Measure and H5, this time with proof of work

The whole series again, run by one script against an app it started itself, three times
with different settings. After every run the script read the app's own counters, so each
latency comes with the status codes: a placed hold is a 201.

| # | Run | isolation | pool | failed | p50 | p99 |
|---|---|---|---|---|---|---|
| 1, 2 | baseline, 40 holds/s on 100 users | read committed | 3 | 0 | 8.4 ms | 23 ms |
| 3 | one hot account | read committed | 3 | 0 | 7.9 ms | 27 ms |
| 4 | five times the load | read committed | 3 | 0 | 5.0 ms | 100 ms |
| 6 | five times the load | read committed | 10 | 0 | 5.1 ms | 36 ms |
| 7 | H5: 5 minutes | serializable | 3 | 75 of 12,000 (0.6 %) | 7.7 ms | 25 ms |
| 8 | one hot account | serializable | 3 | 364 of 2,400 (15 %) | 7.6 ms | 21 ms |

**The chapter's number: the p99 of a hold at 40 requests a second is 23 ms.** Two runs gave
22.9 and 23.1. The pass mark is 100.

What holds now, on real work:

- **One hot account costs little at read committed.** p99 27 ms against 23. A hold and a
  release arrive on that account within 0.1 ms of each other eight times a second; the
  second waits a few milliseconds for the row and continues.
- **At five times the load the median gets better (5 ms) and the p99 reaches the pass mark
  (100 ms).** Up to 12 requests waited for one of 3 connections. The tail breaks long
  before the average says the system is full.
- **A pool of 10 brings that p99 to 36 ms.** At most 5 connections were in use at once.
  Last night's claim was right; last night's evidence for it was not.
- The better median under load is real: it appears with both pool sizes. A busy system
  keeps its code and data warm.
- The "warm-up" difference between a first and a second run did not show: 22.9 and
  23.1 ms. After 30 seconds of traffic the app was warm.

H5, the price of serializable (stage 1, no retry yet):

- **Spread over 100 accounts: 0.6 % of the holds are cancelled, 15 a minute.** The ones
  that go through are as fast as at read committed.
- **On one account: 15 %.** One hold in seven. And 77 releases then found no hold.
- **Two different messages, as by hand.** On one account it is "concurrent update" (H3):
  two transactions changed the same row. Over 100 accounts most are "read/write
  dependencies … pivot" (H4): 54 of 76. Those transactions touched **different**
  accounts. PostgreSQL tracks reads by page and index range, not by row, so two unrelated
  holds can look dependent. Serializable cancels transactions that did nothing wrong, and
  that is by design.
- At read committed all of these 439 requests succeeded, and the books were right.
  Serializable is safe; here it buys nothing and costs up to one request in seven.

Awais's guesses: almost none for 100 accounts (right: 0.6 %), none for one account (it was
15 %). Mine from the night before were worse: I had "measured" zero.

**Decision: the ledger stays at read committed.** It is correct there by how its statements
are written: the database calculates on the row (`booked = booked - :amount`), the check
sits in the same update (`where available >= :amount`), holds meet on one shared row
(`reserved`), a fill locks before it decides, and a constraint and the 1.4 check stand
behind all of it. Serializable would guard against statements we have not written, and
every guarded request needs a retry. The `isolation` setting stays, at its default, so one
rare and complicated operation can ask for more later.

Stage 2, the retry, was added the same night; see the next entry.

## 2026-11-28 — H5 stage 2: the retry, and what it cost

The **Retry** pattern. It is not a Gang of Four pattern; it belongs to the stability or
resilience patterns (*Release It!*), with Timeout, Circuit Breaker, Bulkhead and Fail Fast.
It serves **resilience**: a failure that would have reached the caller becomes a success
the caller never notices. It does not make data safer (durability) or more correct
(consistency). How it is built is a Gang of Four pattern: Spring wraps it around the
controller, which is a Proxy.

- **What is retried.** Only "the database cancelled this transaction in favour of another":
  a serialization failure (40001) or a deadlock (40P01), both a
  `PessimisticLockingFailureException` in Spring. A timeout or "busy" is not retried: drill
  3 showed what retrying against something that will not pass does.
- **Where.** `@RetryLostTransaction` on the ledger's controllers, outside the services. So
  each attempt is a new transaction; after such an error the old one is dead (H3).
- **How often.** Three more attempts, about 5, 10 and 20 ms apart, with a random extra
  (jitter) so two losers do not meet again. Then 503 with `Retry-After`.
- **Visible.** One log line and one count per retry: `ledger_transaction_retries`, by
  operation and outcome. Spring Framework 7 ships the retry support; no new library.

The two serializable runs again, with the retry:

| Run | without retry | with retry |
|---|---|---|
| 100 accounts, 5 min: failed | 75 of 12,000 | 33 of 12,000 after four attempts |
| retries | — | 591, **118 a minute** |
| p99 | 24.6 ms | 66.5 ms |
| one account, 1 min: failed | 364 of 2,400 | 30 of 2,400 after four attempts |
| retries | — | **779 a minute** |
| p99 | 20.6 ms | 89 ms |

- **The retry works and is not free.** Most lost transactions succeed on a later attempt,
  and the caller never knows. But the p99 triples, and up to 1.3 % still fail after four
  attempts.
- **A retried attempt lost again about 45 % of the time.** Far more often than a first
  attempt. My reading: the generator sends on an exact timetable, a hold every 25 ms, so
  first attempts rarely overlap. A retry lands between the slots, where it does overlap.
- **So the first-attempt failure rates flatter serializable.** Real traffic is irregular and
  would collide more than 0.6 %. An exact timetable is right for measuring latency honestly
  and wrong for estimating collisions. Not proven: it would need a generator with random
  arrival times.
- The books were clean after both runs.
- The listener first counted every failure Spring would not retry, a 404 included. It now
  counts lost transactions only.

The bill for serializable, on this ledger: about 120 retries a minute at normal load, three
times the p99, and still some failures. At read committed: no retries, no failures, 23 ms.
The retry stays in the code because a deadlock at read committed is the same message.

H5 is done. Chapter 1 has no building left.

## 2026-11-29 — The messaging library 1.1.0, and drill 5 again

What the drills found in the outbox went into the messaging library, not into the ledger:
it is the library's table, so its batching, its metrics and its logging are the library's
job. The library's own journal has the details. Here: two changed lines.

- `siloverse-messaging = "1.1.0"`.
- The OTel log appender captures the logging context (`captureMdcAttributes`), so the
  library's `messaging.*` fields reach Loki.

No code in the brokerage changed. The batch relay, two backlog gauges, a span around
publishing, and three log fields per delivery all arrive through the configuration the app
already imported.

Drill 5 again, RabbitMQ down for two and a half minutes under load:

| | first time | now |
|---|---|---|
| events waiting, seen on a panel | no | `messaging_outbox_unpublished`: 26, 52, 78 … 154 |
| how long the oldest waited | only by SQL | `…oldest_unpublished_age_seconds`: 15, 30, 45 … 90 |
| after the broker returned | drained | 193 events at the consumer within 2 s: a full batch polls again at once |
| deposits during the outage | all 201 | all 201 |

The age growing by one second per second is the signature of "nothing is getting out".

- A stuck message's trace now shows where the time went: the request, then one failed
  publish span per second (145 of them), then publish and consume 10 ms apart. Honest, and
  too many for a long outage; to be limited when the relay is reworked.
- A consumer line carries `messaging_consumer`, `messaging_message_id` and
  `messaging_trace_id`. With `*` the appender also ships Spring's own `traceId` and
  `spanId`, which repeat `trace_id` and `span_id`. Kept for now.

Found while looking at the result, both silent and both old:

- **Grafana's "logs for this span" opened an empty query.** Its settings file had
  `${__trace.traceId}`; Grafana expands `$…` as an environment variable when it loads the
  file, and an unknown one becomes empty. It needs `$$`. The same had erased `$__tags` from
  the span-to-metrics queries. Fixed in macgrant.
- **Tempo could not find any trace older than about 15 minutes, for three months.** Two
  blocks had an empty `meta.json`, left by hard stops of the VM in August. Tempo gave up on
  its whole block list, so nothing on disk was searchable and retention never ran. We never
  saw it because we only ever opened traces that were seconds old. Moved aside; traces of
  the last 72 hours are back.
- The tools that watch the application had nobody watching them.
- The VM's clock was 91 s ahead again.

Next in the library: span kinds and attributes (the consume span has none), then how the
library owns its tables.

## 2026-11-29 — The messaging library owns its tables

Messaging library `1.2.0`. The drills had shown the relay scanning the whole outbox table
every second, 46,000 rows after a week, and nothing ever deleting a row. The first idea was
an index in the ledger's own migration. Awais stopped that: a user of a library should not
have to know which query the library runs. So the library got its own numbered scripts and
a small module that applies them.

- **`V4__messaging_outbox.sql` is deleted** from the ledger's migrations. The ledger's
  history is `1, 2, 3` again.
- **One bean**, `ledgerMessagingSchema`, in `LedgerPersistenceConfiguration`:
  `MessagingSchemaMigration(ledgerDataSource, "ledger")`, run at startup after the ledger's
  own Flyway. It creates `messaging_outbox`, `messaging_inbox` and the partial index
  `messaging_outbox_unpublished`, and records them in `ledger.messaging_schema_history`.
  The ledger's `flyway_schema_history` and the library's history are two lists; their
  version numbers never meet.
- **The ledger has an inbox table now**, empty. The library always creates both. It is
  where a deduplicating consumer on the ledger's database would write.
- **Cleanup comes with it**: published outbox rows are deleted after 7 days, in batches, on
  the relay's thread. An unpublished row is never deleted.

A deleted migration cannot be taken out of a database that already applied it: Flyway
refuses to start when its history names a script that no longer exists. So the `ledger`
schema on the VM was dropped and recreated empty (as were the two silos' schemas). All the
drill data is gone: 40,624 transfers, 77,633 holds, 46,185 outbox rows.

Started once against the empty schema: the ledger's three migrations, then the library's
three; one deposit answered 201 and its event was relayed.

Next in the library: retries and delays (slice C), then the testing module.


## 2026-12-04 — Chapter 2 opens; 2.1a the ledger's public hold contract

Chapter 2 is order intake. The design for 2.1 was agreed on 2026-12-03 (Claude Doc "Brokerage
chapter 2 — ledger review and 2.1 design"): a saga run by `orders`, the order row first with
an intake step `RESERVING`, the order uuid as the hold's `reference`, a refused hold deletes
the row, a sweeper finishes what a crash left. Five pieces, 2.1a to 2.1e, in the plan.

2.1a gives `orders` a door into the ledger that is not HTTP. Written by Awais, tests by Claude.

- **`ledger.api.holds`**: `Holds.hold(HoldFunds): HoldResult`. `HoldFunds` carries its own
  enum `HoldAsset`, not the domain's `AssetType`, so the public contract never moves when
  the inside does. `HoldResult` is sealed: `Placed(holdUuid, replayed)` or
  `Refused(INSUFFICIENT_BALANCE)`. A refusal is an answer, not an exception.
- **`HoldsAdapter`** (GoF Adapter) in `application.hold.adapter` adapts `HoldService` to
  `Holds`; **`HoldsMapper`** translates both ways. Enums are mapped with a `when`, so a renamed
  value fails at compile time, not at run time.
- The adapter catches `InsufficientFundsException` **outside** the transaction: the hold has
  already rolled back when the refusal is built. A bad instruction (unknown currency, amount
  0) still throws: that is a bug in the caller, not a business refusal.
- **No retry on this door.** `@RetryLostTransaction` sits on the HTTP controller. A deadlock or
  lock timeout reaches `orders` as an exception; in the saga the order stays `RESERVING` and
  the sweeper asks again.

**No more `package-info.java` per api package.** Awais wrote
`ConventionBasedModuleDetectionStrategy` (`app.config.modulith`, switched on by
`spring.modulith.detection-strategy`): every package under `<module>.api` is the `api`
named interface. Before trusting it, Claude proved it both ways in a scratch branch: a
`portfolio` class importing `ledger.api.holds` passed `ModularityTest`; the same class
importing `HoldService` failed with "depends on non-exposed type". The ledger's three
`package-info.java` files are deleted; the rule book describes the strategy instead.
`archunit-junit5` stays a test dependency; `spring-modulith-core` is the only addition to
`app`'s runtime.

Rule book change: `mapper` is allowed in `application` under a pattern folder when it
translates between `api` and a use case (Awais: one class, one job).

Tests: `HoldsMapperTest` (7) and `HoldsAdapterTest` (5).

Next: 2.1b, the `orders` table by hand in psql, then its migration and JPA.

## 2026-12-05 — 2.1b The orders table and its JPA wiring

The `orders` module gets its own table and, for the first time in the brokerage, JPA. The
ledger stays on JDBC; two modules, two tools, one rule: each module wires its own.

**The table** (`V1__orders_table.sql`, schema `orders`): `uuid` (becomes the hold's
`reference`), `user_uuid`, `idempotency_key`, `instrument`, `side`, `quantity`,
`limit_price_minor`, `status`. Proven first by hand on the VM inside a rolled-back
transaction: the same key twice for one user is refused, the same key for another user is
accepted, a bad side or zero quantity is refused.
- **Idempotency key unique per user** (`orders_idempotency_key_once`), Awais's choice: a key
  belongs to one client. The ledger's transfer key is unique alone; that one comes from us.
- **Price in whole cents, `bigint`.** A detour: the review moved it to `numeric(19,4)` per the
  plan's wording, then found chapter 0's `Price(minorUnits: Long)` already used by the
  `Venue` port and the FIX adapter. The code had decided; the column follows it, with the
  unit in its name. Hold = price × quantity + fee, no rounding.
- **Two statuses only**, `RESERVING` and `PENDING_SUBMISSION`. Each later state arrives with
  the piece that sets it.
- Mentioned, not added: currency (EUR is a constant in v1), `venue_order_id`,
  `filled_quantity`, knowledge flags, `time_in_force`, the sweeper's index on
  `(status, created_at)`, the outbox (no `OrderAccepted` until 2.5).

**JPA with several datasources, wired by hand** (`OrdersPersistenceConfiguration`):
- Boot's JPA auto-configuration only works with exactly one `DataSource`; we have one per
  module. So the entity manager factory is built by hand (`LocalContainerEntityManagerFactoryBean`
  + `HibernateJpaVendorAdapter`), scans only the orders entity package, and `@DependsOn`
  Flyway so the table exists before Hibernate checks it.
- `hbm2ddl.auto = validate`: Flyway owns the schema, Hibernate only checks the entity
  against it. Startup fails if they disagree.
- The **naming strategy** has to be set by hand too (`CamelCaseToUnderscoresNamingStrategy`);
  Boot normally does it, and without it `userUuid` is looked for as a column `userUuid`.
- `@EnableJpaRepositories` names the factory and `ordersTransactionManager` (a
  `JpaTransactionManager`). The two JPA auto-configurations are excluded in `app` and in the
  module's tests, next to the JDBC ones.
- Kotlin: the `jpa` plugin gives entities the no-argument constructor Hibernate needs,
  `allOpen` makes them non-final for proxies, `kotlin("reflect")` binds the properties.

**Layers:** `domain/order` holds `Order` (built from chapter 0's value types `Instrument`,
`Side`, `Quantity`, `Price`), `OrderStatus`, `OrderRepository` and `DuplicateOrderException`;
no `jakarta.persistence` there (`LayersTest`). `infrastructure/persistence` holds
`OrderEntity`, `SpringDataOrderRepository`, `OrderEntityMapper` and `JpaOrderRepository`, which
implements the domain interface and turns the unique-key violation (by constraint name) into
`DuplicateOrderException`, so the saga in 2.1c can answer 200 with the first order.

Tests: `JpaOrderRepositoryIntegrationTest` (7) on Testcontainers PostgreSQL 16. Full build 392.

Next: 2.1c, the saga (`PlaceOrderService`) and `POST /api/orders`.

## 2026-12-05 — 2.1c The place-order saga and `POST /api/orders`

The saga from the 2.1 design, run by `orders` in four steps, each its own short transaction:
add the order as `RESERVING` → ask the ledger for a hold through `Holds` (the order uuid is
the hold's `reference`) → on a refusal delete the row, on a hold move it to
`PENDING_SUBMISSION` → read it back. The ledger call sits outside every orders transaction,
so no database connection waits on the ledger. Saga written by Awais; controller, tests and
review by Claude.

**`PlaceOrderService`** (application, `placeorder`):
- A known key returns the stored order as a replay (`replayed = true`), with no second hold.
- Two requests with the same key at once: the loser's `add` hits the unique key, gets
  `DuplicateOrderException` from 2.1b, and returns the winner's order as a replay. If the
  winner's hold was refused and its row already deleted, there is nothing to replay: a clear
  `IllegalStateException` (500), not a bare `!!`. Rare; the client retries.
- A refusal is logged at `info` (a normal business answer, not a fault) and deletes the row
  with `deleteInStatus(uuid, RESERVING)`: only a row still in the intake step can go.
- `changeStatus(uuid, from, to)` is a conditional update (`where uuid = ? and status = ?`) that
  reports whether it hit a row. If it did not, someone else moved the order first. Today that
  is impossible; with the 2.1d sweeper it is a normal race. So: `warn`, then return the order
  as it now stands. A row that has vanished after its hold was placed throws a clear
  `IllegalStateException` instead of a bare `!!`.
- **`OrderHoldService`** turns an order into `HoldFunds`: a buy holds cash, `price × quantity +
  max fee` (`Math.multiplyExact`, so an overflow throws instead of wrapping); a sell holds the
  shares of the instrument. Named apart from the ledger's `HoldService` so stack traces do not
  mix them up.
- The max fee is one setting, `brokerage.orders.fee-settings.max-fee-minor` (`FeeSettings`,
  100 cents for now). The clock bean is `ordersClock`, UTC.

**Clean Code pass** (Martin, ch. 3 "Do one thing", "One level of abstraction", the stepdown
rule; ch. 17 G5 "Duplication"): `placeOrder` now reads as the saga's steps in about 12 lines
(`replay` → `added` → hold → `refuse` or `confirm`), each step a small private function. The
replay is written once; the shadowed `existingOrder` is gone; the hold result is a `when` over
the sealed `HoldResult`, so a new ledger answer fails to compile instead of falling through
to "placed". `holdService` → `orderHoldService`. The 6 unit tests passed unchanged before
the new one was added.

**`POST /api/orders`** (`OrderController`):
- `Idempotency-Key` header, like the ledger's deposits: the key comes from the client. The
  ledger's holds take the key in the body because there the key comes from us.
- Body: `userUuid`, `instrument`, `side`, `quantity`, `limitPriceMinor` (unit in the name,
  like the column). `userUuid` in the body until there is a login.
- 201 new, 200 replay, 409 `{"reason":"INSUFFICIENT_BALANCE"}` on a refusal, 400 on a bad
  instruction or a missing key. Web DTOs only: `OrderResponse`, `OrderRefusedResponse`.
- 503 with `Retry-After: 1` when a database is busy (`OrdersBusyAdvice`, the same three cases
  as the ledger's `LedgerBusyAdvice`: a lost transaction, a lock timeout `55P03`, no free
  connection). The ledger's advice is scoped to its own web package, so without this a
  deadlock reaching `orders` through `Holds` was a 500. The order stays `RESERVING`; the client
  retries with the same key, or the 2.1d sweeper finishes it.

**Open, decided for later (2.1d):** a replay that arrives while the first request still waits
on the ledger answers 200 with status `RESERVING`. Whether that is right depends on what the
sweeper does, so it is decided there. Written into the plan.

**Lesson, tooling:** a background Claude session cannot write to the shared checkout; it is
forced into its own worktree, which starts from the last commit and so misses uncommitted
work. Pair-coding on an uncommitted branch needs a normal foreground session.

Tests: `PlaceOrderServiceTest` (7, Mockito: replay, a new order, the lost insert race, the lost
race to a refused order, a refusal, a lost status change, a vanished row) and `OrderControllerIntegrationTest` (9,
Testcontainers PostgreSQL with `Holds` as a `@MockitoBean`: the exact buy hold of 150,100, a
sell holds shares, replay with no second hold, 409 leaves no row, 400 for zero quantity and
for a missing key, 503 for each busy case with the row left `RESERVING`). Full build 408.

Next: 2.1d, the `RESERVING` sweeper.

## 2026-12-05 — 2.1c proven live; a log line for a placed order

First run of the whole saga against the VM (`:app:bootRun`, both modules, the real ledger behind
`Holds`). Flyway created `orders.orders` on the VM for the first time (v1). One fresh user with
a deposit of 100,000 cents:

| Step | HTTP | Database |
|---|---|---|
| Buy 5 ACME at 15,000 | 201, `PENDING_SUBMISSION` | one hold of 75,100 (5 × 15,000 + fee 100), `reference` = the order uuid; reserved 75,100, available 24,900 |
| The same key again | 200, the same order uuid | still one hold, one order row |
| Buy 100 ACME at 15,000 | 409 `INSUFFICIENT_BALANCE` | no order row for that key, no new hold |

Every line reached Loki with its trace id; the refusal line shares the trace of its request.

**Found:** a placed order logged nothing that named its uuid, only `order requested: key=…
user=…`. A search in Loki for the order uuid found nothing, so the uuid that ties an order to
its hold and later to the venue led nowhere. Fixed: `confirm` logs at `info`
`Order {} of user {} placed ({status}): {side} {qty} x {symbol} at {price} minor units; hold
{holdUuid}`. Proven after a restart: one Loki search for the order uuid shows the order, its
status and its hold.

Lesson: the tests mocked `Holds`, so they could not prove the wiring (two datasources, two
Flyways, the adapter into the real ledger) and could not show a missing log line. A short live
run with `curl` and one look at Loki found what the tests could not.

Next: 2.1d, the `RESERVING` sweeper (design first).

## 2026-12-05 — 2.1d-1 Closed hold references (the ledger tombstone)

2.1d was split after an outside audit (prompt in `tasks/brokerage-2.1d-audit-prompt.md`). The
audit found the hole that no amount of order-side code can close: **cancel before try** (Xu
vol. 2 ch. 11, out-of-order execution; *anti-hanging* in TCC). A request stalls after adding
its order, the order is given up and released, and then the stalled request's hold reaches the
ledger and is placed. The ledger had no memory of the release, so the money stayed reserved
for an order that no longer existed. A second trap on the way: asking again for a hold on a
released reference answered `Placed, replayed` with nothing reserved.

**The rule now:** once a reference is closed, no money is ever reserved under it again, in
whatever order the calls arrive.

- **`hold_references`** (V4): one row per reference, `OPEN` or `CLOSED` with `closed_at`. The
  backfill closes every hold that was already released; every hold row now points at its
  reference (foreign key). A separate tombstone table that is only *checked* would not work:
  under read committed a hold and a close can each check the other table, see nothing, and
  both commit. Both must lock the **same row**.
- **Both operations start the same way:** insert the reference (`on conflict do nothing`), then
  lock it with `for no key update` (plain `for update` would fight the new foreign key, the
  chapter 1 lesson). A second insert of the same new reference waits on the primary key.
- **`hold()`**: a `CLOSED` reference is refused before any account or hold row is touched
  (`HoldReferenceClosedException` → `Refused(REFERENCE_CLOSED)`, HTTP 409). Otherwise as
  before; a refusal for money rolls back and forgets its reference row.
- **`releaseHold` became `releaseAndClose`**, the only way to release: unknown → closed without
  a hold (a tombstone); closed → left alone; open → closed, and the rest of the hold released.
  `Holds.releaseAndClose` returns `CloseResult` (`Released`, `ClosedWithoutHold`,
  `AlreadyClosed`). The HTTP release answers 200 with an `outcome`; an unknown reference is no
  longer a 404. Fills are unchanged: a confirmed fill is never refused.
- **Lock order** gains a first step: hold reference → hold → accounts (rule book §6).
- **Name:** `hold_references`, not "orders". The ledger does not know what an order is; the
  glossary says a hold reference is the caller's id, and for orders it is the order uuid.

Written by Awais (V4, domain, `HoldService`), with Claude (the JDBC repository, the public API,
adapter, mapper, controller, tests). Review found one real bug before any test ran: the
everyday release path released the money but never closed the reference, so the trap stayed
open. A test for "hold → release → hold again" would have caught it; it is now in.

**Proven live** (predictions written first, all held): V4 migrated the VM in 23 ms and gave
both existing holds an `OPEN` row; hold → release → hold again is a 409; release of an unknown
reference → `CLOSED_WITHOUT_HOLD`, then a hold on it is a 409 with nothing reserved; an order
through `orders` still places. The backfill's `CLOSED` branch did not run on the VM (no
released holds there), so a migration test does it: v3 database, a released and an open hold,
migrate to v4. It fails when the backfill marks everything `OPEN`.

**Measured** (same script as 2026-11-28, 100 users, 40 holds/s, 60 s, after a warm-up):

| | p50 | p99 | max | connection held |
|---|---|---|---|---|
| 2026-11-28 runs 1 / 2 | 8.5 / 8.3 ms | 22.9 / 23.1 ms | 41 / 53 ms | 7.7 ms |
| 2026-12-05 runs 1 / 2 | 9.4 / 9.2 ms | 21.7 / 22.6 ms | 30 / 50 ms | 7.2 / 7.3 ms |

About 1 ms more at p50 (one more insert and one locked read), p99 unchanged, no pool waits.

**The measurement found the race itself.** 3 holds in the series were refused with 409, and the
database had exactly 3 new tombstones without a hold: the load generator sometimes sends a
cancel while its order's hold is still in flight, and the cancel won. The 2026-11-28 series
shows the old behaviour in the same spot, `release 404: 3`: those releases failed and their
holds were placed afterwards, so **that series leaked three holds** and nobody noticed. The
lesson: an error count that "looks like noise" can be the bug. A 404 on a release was the
ledger saying "I have nothing yet", and the caller took it as "nothing to do".

Tests: 11 new, 6 changed — `HoldServiceTest` (each close outcome, lock order, closed reference
refused), `HoldReleaseIntegrationTest` (the trap, cancel before try, 50 rounds of hold against
close on one new reference — both orders happened, 16 and 34 — never anything left reserved),
`HoldReferencesMigrationIntegrationTest`, adapter and mapper. Full build 420.

Mentioned, not added: closing a reference inside a refused hold's transaction (saves a round
trip per refusal); a `closed_reason`; purging old `CLOSED` rows; a metric for tombstones
without a hold (each one is a cancel before try that really happened).

Next: 2.1d-2, the order states (`RELEASING`, `ABANDONED`) and one `advance` loop in `orders`.

## 2026-12-05 — 2.1d-2 Order states, one saga loop, replay by status

The orders side of the "cancel before try" fix. 2.1c deleted a refused order and trusted that a
refusal meant "no hold". It does not: a refusal says there was no hold *at that moment*, and a
stalled request or the sweeper can still place one later. Now nothing is deleted, and a refused
order closes its hold reference before it is given up.

- **Two new states and a reason** (V2): `RELEASING` and `ABANDONED`, plus `abandon_reason`
  (`INSUFFICIENT_BALANCE`, `REFERENCE_CLOSED`). A check ties them together: the reason is set
  exactly when the status is `RELEASING` or `ABANDONED`.
- **A pure transition table:** `Order.after(outcome)`. `RESERVING` + `HoldPlaced` →
  `PENDING_SUBMISSION`; `RESERVING` + `HoldRefused(reason)` → `RELEASING`; `RELEASING` +
  `HoldClosed` → `ABANDONED`. Any other pair throws. No I/O, so every pair is tested without
  mocks.
- **One loop:** `PlaceOrderSaga.advance(order)` (Richardson, *Microservices Patterns* ch 4,
  an orchestration saga). Each step calls the ledger, turns the answer into an outcome, and
  moves the row with a conditional update. If someone else moved it first, it reads the row
  again and goes on from the real status. So `confirm` no longer answers "placed" after losing
  its update (the Q8 bug): a lost move to `RELEASING` now releases the order's own hold. A
  `check` stops the loop if a lost update finds the old status, instead of calling the ledger
  forever. The sweeper (2.1d-3) will call the same loop.
- **`OrderHoldService` is the anti-corruption layer** (Evans ch 14): it alone speaks the
  ledger's types (`HoldResult`, `CloseResult`) and hands the saga orders' own `HoldOutcome`.
  A `Released` while closing means a late hold was caught; it logs a `warn`.
- **Answers by status, for a new order and a replay alike:** `PENDING_SUBMISSION` 201 / 200,
  `ABANDONED` 409 with `orderUuid` and the reason, `RESERVING`/`RELEASING` 202 (the sweeper
  finishes it). The same key with a different order is 422 (IETF Idempotency-Key draft),
  checked before the status. **A key keeps its answer forever:** after a 409 the client needs a
  new key.
- **Name:** `HoldOutcome`, not `OrderEvent`. Here an *event* is a fact a module publishes;
  this is only what the ledger answered in one step.

Written by Awais (V2, domain, repository, saga, service, HTTP), with Claude (design, review
fixes, tests). Review found a missing import and a leftover delete query.

**Proven live** (predictions written first, all held). Flyway applied orders v2 in 24 ms. One
fresh user, deposit 100,000:

| Step | HTTP | Database |
|---|---|---|
| Buy 100 ACME at 15,000 | 409 `INSUFFICIENT_BALANCE` + `orderUuid` | order `ABANDONED`, reason kept; reference `CLOSED` with a time; no hold |
| The same key again | 409, the same `orderUuid` | nothing new in either schema |
| The same key, quantity 101 | 422 | nothing changed |
| Buy 5 ACME at 15,000 | 201 `PENDING_SUBMISSION` | hold 75,100, reference `OPEN`; available 24,900 |

The log shows each step: refused → `RESERVING -> RELEASING` → "no hold existed" →
`RELEASING -> ABANDONED`.

Tests: `OrderTest` 4, `PlaceOrderSagaTest` 10, `OrderHoldServiceTest` 4, `PlaceOrderServiceTest`
10 (rewritten), 4 new repository tests (the `null` reason binds; V2 checks), 3 new and 1
rewritten controller tests. Full build 448.

Mentioned, not added: user cancel and timeout as abandon reasons; `abandoned_at`; a GET for an
order's status.

Next: 2.1d-3, the sweeper.

## 2026-12-06 — 2.1d-3 The intake sweeper

The last piece of 2.1d. A crash, a 503 or a lost reply can leave an order in `RESERVING` or
`RELEASING`. Now nothing stays there.

- **`OrderIntakeSweeper.sweep()`** reads one page of orders not updated for 60 s, in `RESERVING`
  or `RELEASING`, oldest first, and calls `OrderIntakeService.finish` on each. A failing order is
  logged with its stack trace and counted; the orders behind it go on. Counter
  `orders.intake.sweeper.rows{outcome=placed|abandoned|failed}`.
- **`OrderIntakeSweeperTask`**: `@Scheduled(fixedDelay = 10s)`, so runs never overlap in one
  instance; `@Component` + `@ConditionalOnBooleanProperty`, off in tests (they call `sweep()`).
  Settings: `brokerage.orders.intake-sweeper` (`enabled`, `age`, `interval`, `batch-size`),
  checked at startup.
- **Always page 0.** Finished orders leave the set, so page 1 would skip the orders that moved
  up. Paging is the library's `OffsetRequest`, turned into a Spring `Pageable` in the repository.
- **The library had a gap.** `OffsetRequest.toPageable()` ignored the request's sort, so the
  query had no `order by` and could return any stuck orders, not the oldest. Fixed in pagination
  0.2.1 (java-library PR #33): `SortRequest.toSort()`, and `toPageable()` uses the request's sort.
- **V3:** a partial index `orders_in_intake (updated_at) where status in (RESERVING, RELEASING)`.
  Almost every order passes through in milliseconds, so the index stays tiny.
- **No lock, no leader.** Holds are idempotent by reference, every move is a conditional update,
  and a closed reference refuses late holds, so two sweepers (or a sweeper and a slow request)
  only do duplicate work. ZooKeeper leader election with `@RunIfLeader` is parked as its own
  learning chapter; the rule for it: a leader is not a lock (DDIA ch 8, fencing tokens).
- **Names:** `PlaceOrderSaga` became `OrderIntakeService`, `advance` became `finish`. The class
  is named after the business step, not the pattern. `PlaceOrderService` keeps "place": the
  trading word.
- **Timestamps:** `@CreationTimestamp` / `@UpdateTimestamp` on the entity. They do not run on the
  bulk status update, which sets `updated_at` from `ordersClock` itself. Not `SourceType.DB`: the
  VM clock drifts, and the cutoff comes from the app's clock.

Written by Awais (V3, settings, sweeper, task, repository method), with Claude (design, the
library fix, the rename, the repository query, tests).

**Proven live** (predictions written first, all held). Flyway applied orders v3 in 13 ms. One
user with 100,000; three orders inserted by hand in `RESERVING`:

| Order | `updated_at` | Result | When |
|---|---|---|---|
| 5 ACME at 15,000 | 2 minutes ago | `PENDING_SUBMISSION`, hold 75,100 | 2.3 s after the insert |
| 100 ACME at 15,000 | 2 minutes ago | `ABANDONED` `INSUFFICIENT_BALANCE`, reference `CLOSED`, no hold | same sweep |
| 1 ACME at 15,000 | now | `PENDING_SUBMISSION`, hold 15,100 | 62.5 s after the insert: the first sweep after it turned 60 s |

`/actuator/prometheus`: `orders_intake_sweeper_rows_total{outcome="placed"} 2`,
`{outcome="abandoned"} 1`. Each order has its own log line, each sweep one summary line.

Tests: `OrderIntakeSweeperTest` 4 (cutoff and request, outcomes and counter, a failure in the
middle does not stop the rest, an unfinished result counts as failed), `OrderIntakeSweeperTaskTest`
3 (the schedule really fires; no task when disabled or missing), `OrderIntakeSweeperIntegrationTest`
4 (503 → swept → 200; refused → abandoned → 409; releasing → closed; a young order is left alone),
repository 2 (stuck orders oldest first, capped; timestamps). A sweeper that ignores the age fails
5 of them. Full build 461. Two test traps: re-stubbing after `thenThrow` needs `doReturn`; in the
shared test database a sweep also finishes other tests' rows, so each test backdates its own order
to 1960 and checks only that one.

Mentioned, not added: a gauge for the oldest stuck order's age (for an alert), backoff for an
order that keeps failing, draining more than one page per run (needs keyset paging), ShedLock.

**2.1d is complete:** an order either goes forward with money behind it or is abandoned with its
reference closed, whatever crashes or arrives late.

Next: 2.1e, submit to the venue.

## 2026-12-22 — 2.1e-1 The venue gateway module

2.1e was redesigned on 2026-12-06 (plan 2.1e): talking to a venue is not the order's job.
A new Modulith module, **`venuegateway`**, owns getting an order to a venue and turning what
the venue says into facts. `orders` owns the order. Industry name: the OMS / execution-gateway
split. Like a payment gateway: orders asks, and later hears the outcome.

This piece only **moves code**; no behaviour changes.

- New Gradle subproject `venuegateway` (`jvm-library`, `java-test-fixtures`; depends on `fix`
  and coroutines). `app` depends on it, so Modulith checks it: the module map now prints
  `venuegateway`, with no beans yet.
- Moved with `git mv`: the `Venue` port and its commands and reports
  (`application.venue`), the FIX adapter (`infrastructure.fix`), the venue ids
  (`ClientOrderId`, `VenueOrderId`, `ExecutionId`, `SequenceNumber`) and `TimeInForce`
  (`domain`), `FixMappingTest`, and the `VenueContract` test fixture.
- **Each module keeps its own `Instrument`, `Price`, `Quantity`, `Side`** (Awais chose
  option A). Evans calls this *Separate Ways*; the other option was a *Shared Kernel*, a
  small module both depend on, changed only together. Four one-line types are not worth
  tying `orders`, `venuegateway` and later `engine` together. Orders will map its types to
  the gateway's at the API call (2.1e-3), as it already does for the ledger.
- `orders` lost its dependency on `fix`, coroutines and test fixtures: only the venue code
  used them. `orders` used none of the venue code, so the cut was clean.
- The load generator and the `venue` app's contract test now depend on `venuegateway`.
- `docs/architecture.md`: the module list, where the Venue port and the FIX adapter live,
  and the outdated "Modulith event publication registry" default (we use the messaging
  library's outbox). Glossary: "venue gateway".

Proof: full build green, 461 tests (the same tests, moved). The venue contract test (5)
passes over a real socket against the moved adapter.

Also decided on 2026-12-06: events from the gateway to orders go over the messaging library
and RabbitMQ (not Modulith events, not Kafka). A real sandbox (Coinbase Exchange or Binance
testnet, both speak FIX) could later be a second adapter inside the gateway; the fake venue
stays the main one because it has chaos on demand.

Next: 2.1e-2, wire the FIX session (`FixVenue` bean, settings, `FileMessageStore`, start and
stop with the app, health).
