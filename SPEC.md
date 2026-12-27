# TinyPerpME: Spec v5

Dec 20, 2026.

TinyPerpME (Tiny Perp Matching Engine) is a small, single threaded, in-memory, deterministic program with plain text input lines, integer prices, an append-only event log, replay, and a canonical state dump. It is designed only from public, textbook concepts. It also includes a small mock onchain part, an in-memory stand-in for a blockchain.

## 1. A short guide to perpetual futures

- **Perpetual futures contract (perp).** A contract that tracks the price of an asset, such as BTC, but never expires. Traders can hold it as long as they keep enough collateral.
- **Collateral.** Cash an account deposits to back its positions.
- **Leverage.** Holding a position worth more than the collateral behind it. With 10x leverage, 100 of collateral can back a position worth 1,000.
- **Initial margin.** The collateral needed to open a position. At 10x, it is 10% of the position's value.
- **Maintenance margin.** The smaller amount needed to keep a position open, for example 5% of its value. Falling below it leads to liquidation.
- **Long and short.** A long position gains when the price rises. A short position gains when the price falls.
- **Profit and loss (PnL).** Unrealized PnL is the gain or loss on an open position at the current mark price. Realized PnL is locked in when a position is closed.
- **Mark price.** The price used to value positions and decide liquidations. Here it is supplied as an input, so one odd trade cannot trigger liquidations.
- **Funding.** A payment between longs and shorts that keeps the contract price near the asset price. When the rate is positive, longs pay shorts. When negative, shorts pay longs.
- **Liquidation.** When an account's equity falls below its maintenance margin, the engine closes its position.
- **Onchain.** Recorded on a blockchain, a shared ledger that keeps an ordered history anyone can check.
- **Transaction.** A request sent to a blockchain, such as placing an order or depositing collateral. It waits until it is included in a block.
- **Block.** A group of transactions that the blockchain applies together, in a fixed order.
- **Oracle.** A service that brings an outside price, such as the mark price, onto a blockchain.

## 2. Scope and non-goals

**Purpose.** A readable sample of how a perp matching engine keeps leveraged positions funded and solvent. An order management system follows the life of an order. This engine also matches orders and manages collateral, margin, funding, PnL and liquidation.

**In scope:** one contract and one margin mode (all of an account's collateral backs its position), the order book and matching, collateral and leverage, initial and maintenance margin checks, long and short positions with PnL, a mark price given as input, funding, liquidation, the event log and replay, and a small mock onchain part with transactions, blocks, an onchain record and a mock price oracle.

**Out of scope:** an insurance fund (a liquidation shortfall is recorded instead), auto-deleveraging, computing a mark or index price, the detailed order management lifecycle (pending cancel and replace, duplicate or late venue reports), extra contracts, margin modes or trading fees, partial liquidations, and order types other than plain limit orders. The mock onchain part has no real blockchain, wallets, network, gas fees or smart contract language.

## 3. Numbers

- **Prices and money** are integers at scale 10^4: `100.5000` is stored as 1005000. No floats anywhere.
- **Quantity** is a whole number of contract units, at least 1. **Notional** means price times quantity.
- **Funding rate** is written with 6 decimals: `0.010000` means 1%.
- **Rounding.** Margin requirements round up, so the engine never asks for too little. Funding payments round down, so no payment is larger than the exact amount. Realized PnL on a partial close rounds toward zero, and any leftover fraction stays in the entry cost.
- Inputs are kept small enough that every product fits in 64 bits.

## 4. Input commands

One command per line. Lines starting with `#` are comments. There is no clock: funding and liquidation checks happen only when their command appears, so every run is deterministic.

`CFG` and `ACCT` set up the run and apply immediately. Every other command below is a transaction: it waits in a queue until a `BLOCK` command includes it, as described in section 10.

| Command | Meaning |
|---|---|
| `CFG <tick> <imBps> <mmBps>` | First line. Tick is a 4-decimal price. Initial and maintenance margin rates are basis points (`1000` means 10%). |
| `ACCT <acct>` | Opens an account with zero balance. |
| `DEP <acct> <amount>` / `WD <acct> <amount>` | Deposits or withdraws collateral. |
| `NEW <acct> <oid> <B\|S> <qty> <px>` | New limit order. `oid` is unique per account for the whole run. |
| `CXL <acct> <oid>` | Cancels a resting order. |
| `MARK <px>` | Sets the mark price. This is the mock price oracle's update. |
| `FUND <rate>` | Applies one funding payment at the current mark price. |
| `LIQCHK` | Liquidates every account below its maintenance margin, in name order. |
| `BLOCK [N\|R\|F]` | Puts every waiting transaction into the next block and applies it. `N` keeps submission order and is the default. `R` reverses the order. `F` makes the first transaction in the block fail. |

## 5. Matching

The book holds resting buys (highest price first) and resting sells (lowest price first). At the same price, the earlier order comes first. A new buy trades with the lowest sell while that sell's price is at or below the buy's limit, and the reverse for a new sell. Each trade fills at the **resting** order's price. Any unfilled quantity rests on the book.

## 6. Positions and profit and loss

Each account has a signed position (positive for long, negative for short), an entry cost, a balance and realized PnL.

- **Opening or adding** adds the fill's notional to the entry cost. The entry price is the entry cost divided by the position size.
- **Reducing** realizes PnL on the closed part: for a long, (exit price minus entry price) times the closed quantity; for a short, the reverse. The entry cost shrinks in proportion.
- **Flipping** past zero closes the old position, then opens the rest at the fill price.
- Realized PnL goes into the balance at once.
- **Unrealized PnL** is the position times (mark price minus entry price). **Equity** is balance plus unrealized PnL.

## 7. Margin

- **Initial margin required** is the worst case position times the mark price times the initial margin rate. The worst case assumes all the account's resting orders fill.
- **Maintenance margin required** is the position size times the mark price times the maintenance margin rate.
- The initial margin rate sets the leverage: 10% allows up to 10x.

**Order rejects for margin.** An order that can only reduce the position is always allowed. Any other order is rejected with `MARGIN` if equity is below the initial margin required after adding it, or with `NO_MARK` if no mark price has been set yet.

**Withdrawals** are rejected with `MARGIN` if the amount exceeds the balance, or if equity afterward would be below the initial margin required.

**Other rejects:** `DUP_OID` (reused order id), `UNKNOWN` (unknown account or order), `BAD_QTY`, `BAD_PX`. A rejected command changes nothing except the reject list.

## 8. Funding

On `FUND <rate>`, each account with a position pays or receives its position size times the mark price times the rate, rounded down. A positive rate means longs pay shorts. The amount is taken from or added to the balance. Rounding, or an earlier liquidation that removed one side, can make the two sides differ. The difference goes into a **funding residual** in the dump, so all money is still accounted for.

## 9. Liquidation

On `LIQCHK`, accounts are checked in name order.

1. An account is liquidated if it has a position and its equity is **below** its maintenance margin, both at the mark price. Equity equal to maintenance margin is safe.
2. Its resting orders are canceled.
3. Its whole position is closed at the mark price, with the engine as the other side, and the PnL goes into the balance.
4. If the balance is negative, that amount is added to a **shortfall** total and the balance is set to 0.

## 10. Mock onchain part

The mock onchain part runs inside the program, keeps everything in memory, and acts only when its command appears.

- **Transactions wait.** `DEP`, `WD`, `NEW`, `CXL`, `MARK`, `FUND` and `LIQCHK` join a queue in the order they were submitted. They change nothing until a block includes them.
- **Blocks apply them.** `BLOCK` numbers the next block, starting at 1, takes every waiting transaction, and applies them one at a time in the block's order. Each transaction follows the rules in sections 5 to 9, using the state left by the transactions before it.
- **Order can change.** `BLOCK N` uses submission order. `BLOCK R` uses the reverse order, so a test can see what changes when transactions land in a different order.
- **A transaction can fail.** `BLOCK F` records the first transaction in the block as `FAILED`. It changes nothing else, and the rest of the block applies normally. An empty block has nothing to fail.
- **Margin is checked when the transaction is applied**, not when it is submitted, because earlier transactions in the same block may have changed the account.
- **Onchain record.** Each block adds one line for every transaction it included, with the result `OK`, `REJ <reason>` or `FAILED`. This record is part of the log, so anyone can check which block applied each transaction and what happened.

## 11. Event log, replay and dump

One writer numbers each input line from 1 and appends it to the log before it is handled, as `<seq> <command>`, with no timestamps. The results that each block produces are appended to the log right after that `BLOCK` line. Replay reads the log, checks the numbering, applies every recorded line to a fresh engine and writes the dump. Replay uses the recorded block results and does not reorder transactions again. No clock, randomness or unordered iteration may affect results.

The canonical dump lists these sections in order, ends with a newline, and is compared byte for byte:

```
MARK  <px>
BOOK  <B|S> <px> <acct> <oid> <leaves>
ACCT  <acct> <balance> <position> <entryCost> <realized>
REJ   <seq> <reason>
PENDING <seq> <transaction>       (waiting for a block, in submission order)
TX    <block> <seq> <OK|REJ reason|FAILED>
SHORTFALL <total>
FUNDRES   <residual>
END   <lastSeq>
```

## 12. Invariants

- Every trade moves the same quantity from the seller's position to the buyer's.
- All balances, plus the funding residual, minus the shortfall, equal deposits minus withdrawals, plus the PnL of liquidation closes against the engine.
- Right after a `LIQCHK`, no account with a position is below its maintenance margin.
- Replaying the log gives the same dump as the live run, byte for byte.
- Every submitted transaction is either waiting in `PENDING` or listed once in `TX`.
- A failed transaction changes no balance, position or order.

## 13. Worked example

Tick 0.0100, initial margin 10%, maintenance margin 5%.

```
CFG 0.0100 1000 500
ACCT A
ACCT B
ACCT C
DEP A 1000.0000
DEP B 1000.0000
DEP C 50.0000
MARK 100.0000
NEW A a1 S 10 100.0000
NEW B b1 B 10 100.0000
BLOCK
MARK 110.0000
NEW C c1 B 10 110.0000
FUND 0.010000
BLOCK
MARK 200.0000
LIQCHK
BLOCK
```

The transactions in each block apply in submission order, so the results match the steps below.

| Step | What happens |
|---|---|
| Block 1 | Applies the three deposits, `MARK 100`, A's sell and B's buy. |
| `NEW A a1 S` | A's sell of 10 rests. Initial margin needed is 10 x 100 x 10% = 100, and A has 1,000. |
| `NEW B b1 B` | B's buy fills at 100. A is short 10 and B is long 10, both at entry 100. |
| Block 2 | Applies `MARK 110`, C's order and the funding payment. |
| `MARK 110` | A loses 10 x 10 = 100, so A's equity is 900. B gains 100, so B's equity is 1,100. |
| `NEW C c1 B` | C would need 10 x 110 x 10% = 110 of initial margin but has 50, so the order is rejected with `MARGIN`. |
| `FUND 0.01` | Payment is 10 x 110 x 1% = 11. The rate is positive, so B (long) pays A (short). Balances: A 1,011, B 989. |
| Block 3 | Applies `MARK 200` and `LIQCHK`. |
| `MARK 200` | A loses 10 x 100 = 1,000, so A's equity is 11. Maintenance margin is 10 x 200 x 5% = 100. 11 is below 100. |
| `LIQCHK` | A is closed at 200. Realized PnL is minus 1,000, so A's balance is 1,011 minus 1,000 = 11. No shortfall. B's equity is 1,989, well above 100. |

**Reversed block variant.** If block 1 used `BLOCK R`, its six transactions would apply in reverse order: B's buy (line 10), A's sell (line 9), `MARK 100` (line 8), and then the deposits of C, B and A. Both orders would be applied before `MARK 100`, so both would be rejected with `NO_MARK`, because no mark price has been set yet. Neither order would rest or trade, and no position would open. The deposits would still apply afterward. A, B and C would end with balances of 1,000, 1,000 and 50 and no positions.

**Shortfall variant.** Without the funding line, and with the last mark at 210 instead of 200: A loses 10 x 110 = 1,100. A's balance becomes 1,000 minus 1,100 = minus 100, so the shortfall is 100 and A's balance is set to 0.

Final dump of the main example:

```
MARK  200.0000
ACCT A 11.0000 0 0.0000 -1000.0000
ACCT B 989.0000 10 1000.0000 0.0000
ACCT C 50.0000 0 0.0000 0.0000
REJ 13 MARGIN
TX 1 5 OK
TX 1 6 OK
TX 1 7 OK
TX 1 8 OK
TX 1 9 OK
TX 1 10 OK
TX 2 12 OK
TX 2 13 REJ MARGIN
TX 2 14 OK
TX 3 16 OK
TX 3 17 OK
SHORTFALL 0.0000
FUNDRES 0.0000
END 18
```

## 14. Decisions on the open questions

Ed accepted these on Dec 20, 2026.

1. **Liquidation close.** A liquidation closes the whole position at the mark price, with the engine as the other side.
2. **Liquidation timing.** Liquidation is checked only when the `LIQCHK` command appears.
3. **Risk reducing orders.** An account below its initial margin may still place orders that only reduce its position.
