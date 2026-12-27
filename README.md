# TinyPerpME

TinyPerpME (Tiny Perp Matching Engine) is a small Java command-line program. It is a readable sample of how a perpetual futures engine matches orders and keeps leveraged positions funded. It runs on one thread, keeps everything in memory, and uses plain text input, integer prices, an event log, replay, and a state dump that can be compared byte for byte.

It is not a product, and it is not connected to a real exchange or blockchain.

## Perpetual futures in plain language

A **perpetual futures contract** (a perp) tracks the price of an asset, such as BTC, and never expires. You can hold it as long as you keep enough cash behind it.

That cash is **collateral**. You deposit it into an account. You do not have to put up the full value of the position. With **10x leverage**, 100 of collateral can back a position worth 1,000. The share you must put up to open is the **initial margin** (10% at 10x). The smaller share you must keep to stay open is the **maintenance margin** (5% in the examples here).

A **long** position gains when the price rises. A **short** position gains when the price falls. **Unrealized** profit and loss is the gain or loss on a position that is still open. **Realized** profit and loss is locked in when the position is closed. Both use the **mark price**, a reference price given as an input, so one odd trade cannot by itself trigger a close.

**Funding** is a payment between longs and shorts that helps keep the contract price near the asset price. When the funding rate is positive, longs pay shorts. When it is negative, shorts pay longs.

If an account's equity (balance plus unrealized profit and loss) falls below its maintenance margin, the engine **liquidates** the account: it cancels that account's resting orders and closes the whole position at the mark price. If the loss is larger than the collateral, the missing amount is recorded as a **shortfall**. This sample has no insurance fund.

This program also has a small **mock onchain** part, an in-memory stand-in for a blockchain. A **transaction** such as a deposit or a new order waits in a queue until a **block** includes it. The block applies the waiting transactions in a chosen order and writes the result of each one.

Try the [live interactive guide](https://edyavno.github.io/tinyperpme/), which walks through the same rules. You can also open [docs/index.html](docs/index.html) locally.

## Where the code lives

| File | What it holds |
|---|---|
| `Main.java` | `run` and `replay`, plus the session that applies each line |
| `Commands.java` | Parses each input line |
| `Model.java` | Scaled prices and money, accounts, orders, rejects |
| `Book.java` | The price-time book and matching at the resting price |
| `Engine.java` | Positions, PnL, margin, funding, liquidation, shortfall |
| `Chain.java` | Pending queue, blocks N/R/F, onchain record |
| `Log.java` | Numbers input lines and appends block results |
| `Dump.java` | The canonical state dump |
| `SPEC.md` | Spec v5, the source of truth |

The session type lives in `Main.java` so the command line stays in one place.

## Numbers

Prices and money are integers at scale 10^4. `100.5000` is stored as `1005000`. There are no floats. Quantity is a whole number of contract units, at least 1. A funding rate uses 6 decimals: `0.010000` means 1%.

Margin requirements round up. Funding payments round down. Realized PnL on a partial close rounds toward zero, and any leftover fraction stays in the entry cost.

## Input commands

One command per line. A line starting with `#` is a comment and is dropped. There is no clock. Funding and liquidation run only when their command appears.

`CFG` and `ACCT` apply at once. Every other command below is a transaction: it waits until `BLOCK`.

| Command | Meaning |
|---|---|
| `CFG <tick> <imBps> <mmBps>` | First line. Tick is a 4-decimal price. Margin rates are basis points: `1000` means 10%. |
| `ACCT <acct>` | Opens an account with a zero balance. |
| `DEP <acct> <amount>` | Deposits collateral. |
| `WD <acct> <amount>` | Withdraws collateral. |
| `NEW <acct> <oid> <B\|S> <qty> <px>` | Places a limit order. `oid` is unique per account for the whole run. |
| `CXL <acct> <oid>` | Cancels a resting order. |
| `MARK <px>` | Sets the mark price. |
| `FUND <rate>` | Applies one funding payment at the current mark. |
| `LIQCHK` | Liquidates every account below maintenance margin, in name order. |
| `BLOCK [N\|R\|F]` | Puts every waiting transaction into the next block, starting at block 1. `N` is the default and keeps submission order. `R` reverses that order. `F` records the first transaction as `FAILED` and changes nothing else; the rest of the block still applies. |

Margin is checked when the transaction is applied, not when it is submitted.

Rejects are `DUP_OID`, `UNKNOWN`, `BAD_QTY`, `BAD_PX`, `MARGIN`, and `NO_MARK`. A rejected command changes nothing except the reject list.

## What it does

- One contract, one margin mode: all of an account's collateral backs its position.
- Limit orders only. A new buy trades with the lowest sell while that sell is at or below the buy limit, and the reverse for a new sell. The fill price is the resting order's price. Unfilled quantity rests.
- An order that can only reduce the position is allowed even if the account is below initial margin. Any other order needs a mark price and enough equity for initial margin after adding it, counting resting orders.
- On `LIQCHK`, an account with a position is liquidated only if equity is strictly below maintenance margin. Equity equal to maintenance margin is safe.
- Liquidation closes the whole position at the mark price, with the engine as the other side.

## Build and test

JDK 21 and Maven.

```bash
mvn test
mvn -q -DskipTests package
```

## Run

```bash
java -jar target/tinyperpme-0.1.0.jar run examples/main.txt run.log state.txt
```

`run` reads the input file, writes the event log, and writes the dump.

The log numbers each input line from 1, as `<seq> <command>`. After each `BLOCK` line it appends one `TX` line per included transaction:

```
11 BLOCK
TX 1 5 OK
TX 1 6 OK
```

## Replay

```bash
java -jar target/tinyperpme-0.1.0.jar replay run.log state2.txt
cmp state.txt state2.txt
```

Replay reads the log, checks that input sequence numbers run 1, 2, 3, and so on, and applies every recorded line to a fresh engine. It uses the recorded `TX` results and the recorded order. It does not reverse a `BLOCK R` a second time, and it does not fail a `BLOCK F` transaction again from the mode flag. The dump from replay must match the live dump byte for byte.

## Dump

The dump lists mark, book, accounts, rejects, waiting transactions, block results, shortfall, funding residual, and `END`, and ends with a newline. `MARK` and `BOOK` use two spaces after the tag, matching the worked example in the spec. Accounts are in name order. Book lines are buys from high price to low, then sells from low price to high.

Each `ACCT` line has five columns: `account`, `balance`, `position`, `entryCost`, `realized`.

The worked example is `examples/main.txt`. Its dump is the one in spec section 13. `examples/reversed.txt` uses `BLOCK R` for block 1. `examples/shortfall.txt` drops the funding line and uses a last mark of 210.

## License

Apache-2.0. See [LICENSE](LICENSE).
