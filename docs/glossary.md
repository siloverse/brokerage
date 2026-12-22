# Glossary

The words this codebase uses, and what each one means **here**. Many of them also have an
everyday or textbook meaning; where the two differ, this page wins. One line per term, the
code name in brackets. A chapter that introduces a new word adds it here in the same PR.

## Words for code roles

| Term | Meaning here |
|---|---|
| **request** | What arrives over HTTP (`FillRequest`). Lives in `infrastructure.web.model`. |
| **response** | What a controller returns over HTTP (`FillResponse`). Never a domain type. |
| **instruction** | The input of a use case (`FillInstruction`). Not called "command". |
| **receipt** | The result of a use case that books or reserves (`TransferReceipt`, `HoldReceipt`). Says whether it was new or a replay. |
| **command** | Only the Command pattern: an object with `execute()` that changes one account (`AddToBookedCommand`). |
| **event** | A fact another module may react to, past tense (`TransferBooked`). Declared in the publisher's `api`. |
| **outcome** | What another module answered in one step of an order's intake (`HoldOutcome`: `HoldPlaced`, `HoldRefused`, `HoldClosed`). Picks the next state; never published, so not an event. |
| **port** | An interface a module needs from the outside, in the module's own words (`Venue`). Lives in `application`. |
| **adapter** | The class that implements a port for one technology (`FixVenue`). Lives in `infrastructure`. |
| **repository** | The interface that stores one aggregate (`HoldRepository`), declared in `domain`; the JDBC class that implements it is in `infrastructure.persistence`. `find…` may return nothing; `get…` must find it. |

## The ledger

| Term | Meaning here |
|---|---|
| **account** | One balance for one owner and one asset: a user's EUR, a user's AAPL shares, the house fee income in EUR. |
| **asset type** | `CASH` (a currency, in minor units: cents) or `POSITION` (an instrument, in whole shares). Never summed together. |
| **asset code** | Which currency or instrument: `EUR`, `AAPL`. |
| **account type** | Who the account belongs to: `USER`, `FEE_INCOME`, `VENUE_SETTLEMENT`, `SUSPENSE`, `CUSTOMER_RECEIVABLE`. |
| **booked** | The account's real balance: the sum of its ledger entries. |
| **reserved** | The part of `booked` promised to open holds. |
| **available** | `booked − reserved`. What the user may still spend or sell. Never below zero for a user account. |
| **ledger entry** | One signed line on one account. Append-only; never changed or deleted. |
| **transfer** | One business event that moves value, made of ledger entries that sum to zero per asset. Kinds: `DEPOSIT`, `WITHDRAWAL`, `FILL`. Immutable, no state. |
| **double entry** | Every transfer's entries sum to zero for each asset it touches. Checked at write time and by `GET /api/ledger/check`. |
| **idempotency key** | A UUID the caller sends so a repeated request books once. Unique per transfer. The second call gets the first receipt (HTTP 200 instead of 201). |
| **replay** | A repeated request with a key the ledger already booked. Not an error. |
| **hold** | A reservation for one order on one account. Moves no money, writes no entries. Has `amount`, `consumed`, `released`. |
| **hold reference** | The caller's id for a hold; for orders it is the order uuid. The ledger does not know what an order is, so it says *reference*, and orders keeps saying *order uuid*. The ledger finds a hold by its reference, never by the hold's own UUID. |
| **place a hold** | Raise `reserved` by the amount, if `available` allows it. Otherwise refused (409). |
| **release** | Give back the rest of a hold that will never be used (order cancelled, expired, rejected), and close its reference. No entries. Always *release and close*: a released reference can never be held again. |
| **closed reference** | A hold reference the ledger has closed for good (`hold_references.state = CLOSED`). A hold on it is refused with `REFERENCE_CLOSED`. Closing an unknown reference leaves a closed reference without a hold (a *tombstone*), so a hold that arrives late is refused instead of reserving money for an order that was given up. |
| **cancel before try** | A close that reaches the ledger before the hold it should undo (Xu vol. 2 ch. 11, out-of-order execution; *anti-hanging* in TCC). The closed reference is the defence. |
| **fill** | One execution at the venue: shares and cash change hands. In the ledger, a `FILL` transfer that consumes part of the hold. |
| **consume** | Use part of a hold for a fill. |
| **fee** | What the broker charges per fill; goes to the `FEE_INCOME` account. |
| **funding** | Where the cash or shares for a fill come from, in this order: the rest of the hold, then the user's available balance, then the receivable. A confirmed fill is never refused. |
| **shortfall** | The part of a fill that the hold and the available balance could not cover. It goes to the receivable. |
| **customer receivable** | The account that records what a user owes the broker after a shortfall. Zero or negative, never positive. |
| **suspense** | The account for items nobody can explain yet. Not for a known customer debt. |
| **venue settlement** | The house account that stands for the venue's side of every trade. |
| **lock order** | The one order in which every ledger transaction locks rows: the hold reference, then the hold, then accounts by ascending id. Breaking it can deadlock. |
| **outbox** | The table `messaging_outbox`: an event is inserted in the same transaction as the business change, then a relay sends it to RabbitMQ. |
| **inbox** | The table a consumer writes each handled message id to, in the same transaction as its own change, so a repeated delivery is skipped. |

## Orders and the venue

| Term | Meaning here |
|---|---|
| **broker** | Our side: takes the user's order, holds the money, books the result. |
| **venue** | The exchange that matches orders and owns executions. Today the fake `venue` app over FIX; from chapter 3 our own engine. |
| **order** | A user's wish to buy or sell an instrument. Limit orders only in v1, valid for one day (`DAY`). |
| **limit price** | The worst price the user accepts. A buy hold is `limit price × quantity + maximum fee`. |
| **client order id** | The id the broker gives an order before sending it (`ClientOrderId`, FIX tag 11). Sending it again is safe. |
| **venue order id** | The id the venue gives the order when it receives it (`VenueOrderId`, FIX tag 37). |
| **execution id** | The venue's id for one fill; never changes (`ExecutionId`, FIX tag 17). The broker deduplicates fills on it. |
| **execution report** | The venue's message about an order: accepted, filled, cancelled, rejected, expired. |
| **order intake** | `OrderIntakeService.finish`: one loop, used by the request and the sweeper, that takes an order from `reserving` to `pending_submission` (taken in) or `abandoned` (turned away). A saga (Richardson, *Microservices Patterns* ch 4): a failed step leaves the state as it was; recovery always goes forward. |
| **place order** | The user's act of giving the broker an order (`PlaceOrderService`, `POST /api/orders`). The trading word; not "create": a placed order may still be turned away. |
| **venue gateway** | The module `venuegateway`: gets an order to a venue and turns what the venue says into facts for `orders`. Owns the FIX session, the venue's ids, reconnects, timeouts and lookups. Has its own words for prices, quantities and instruments; `orders` keeps its own (no shared kernel). Industry name: execution gateway (the OMS / EMS split). |
| **intake sweeper** | `OrderIntakeSweeper`: every 10 s, finishes orders stuck in `reserving` or `releasing` for more than 60 s, oldest first, one page per run. Safe on every instance at once; a leader would only save duplicate work. |
| **intake state** | `reserving` (asking for the hold), `releasing` (the hold was refused; closing its reference), `abandoned` (closed; the order will never trade). Rows are never deleted. |
| **abandon reason** | Why an order was abandoned (`INSUFFICIENT_BALANCE`, `REFERENCE_CLOSED`). Set when it enters `releasing`, never changed. |
| **lifecycle state** | What the broker knows happened to the order: `pending_submission`, `accepted`, `partially_filled`, `filled`, `cancelled`, `expired`, `rejected`. |
| **knowledge flag** | What the broker does not know yet: `submission_unknown`, `cancel_pending`, `cancel_unknown`. A timeout sets a flag; it never changes the state. |
| **terminal outcome** | Filled, cancelled, expired or rejected, confirmed by the venue. Only then is the rest of a hold released. |
| **session close** | The end of the simulated trading day. Open `DAY` orders expire; the hold is released only after the venue confirms. |
| **sequence number** | FIX's counter per session and direction (`MsgSeqNum`, tag 34), used to find lost messages. Not per order. |
