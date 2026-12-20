# Completed Run source reconstruction

A normal next Run can have a different ID from every completed Run in its history.
An empty selection for a completed Run does not mean that its old observations are
empty: a positive legacy target with an unprocessed new cursor must be resolved.

`ContextHistoryAdvisor` emits a deferred observation slot for each visible completed
Run with pending legacy coverage. This uses the same existing visibility, ordering,
archive generation and protocol-manifest checks as normal history. The slot has no
old summary body. Running, failed, cancelled and the current Run are not rebuilt as
completed observations.

`CompletedRunHistory` resolves the slot against the accepted current conversation
scope and the original Run's explicit coordinates. Payload body/hash, receipt and
publication validation use the existing source resolver. The current Run ID is not
substituted for the source Run, and a log/Turn ordinal is not substituted for a Run
position. Multiple appearances of one observation use one slot. Original fields
already represented by the same published protocol occurrence are not displayed a
second time. Tool calls and all their results remain complete primitive blocks.

Mixed raw history and inherited original blocks retain their actual interleaved
order within each complete conversation transaction. Composite blocks retain both
the conversation span and the physical Run spans; generated observation labels
are not copied as originals. For a foreign endpoint, the existing common-history
validation runs first, then verified protocol occurrences become inert original
blocks. Its existing media and 128-KiB validation restrictions still apply.

When compression is needed, `ContextAssembler` rebuilds a bounded complete prefix
under the **old Run's** snapshot key and cursor. It uses the same configured scoring
transport, current accepted connection, call/token budget, cancellation checks and
retry guard as conversation compression. The same budget is shared by all completed
Runs, conversation and current Run processing; it is not renewed for each old Run.
A loop stops when there is no progress, a Run remains blocked, or the existing budget
stops execution. Each successful prefix has the existing atomic snapshot/cursor commit.

All chunks of one completed Run restoration share one monotonic deadline, fixed
before the first chunk. Each selector receives only the remaining timeout. The
existing active/cancellation callback also checks this deadline before and after
each scoring page, and the deadline is checked again before snapshot commit. A late
response cannot advance the cursor. Expiry retains successful earlier chunks and
the unresolved observation barrier. A different completed Run or a later assembly
starts its own deadline; shared call/token budgets and retry backoff are unchanged.

The same guard also crosses the selection-specific storage boundary. It is checked
after the writer lock is acquired, after original-source rereading/verification,
and immediately before the transaction calls the physical JDBC commit. Expiry
after SQL rolls the whole transaction back; expiry before SQL leaves storage
untouched. The timeout is preserved as `summary_timeout`, rather than reported as
a successful save or a generic storage failure. IO is not forcibly interrupted,
and an already-started physical commit is not undone.

The existing ordinary selection commit and general transaction APIs are preserved.
Only the deadline-bearing selection path requires the additive `GuardedCommit`
capability, which the production SQLite adapter supplies. An older custom Commit
adapter cannot silently discard a requested guard: that path fails before writing.

A pending observation constrains the conversation compression cursor to its preceding
position until that Run's target is processed. If source proof is incomplete, this is
also a projection barrier: earlier complete conversation data can be processed and a
verified complete Run prefix can be retained, but later history cannot be silently
crossed. On restart the pending target and successful old-Run cursor reconstruct the
same barrier. The next Run's own cursor stays independent.

Projection and cursor progress have different limits. If the complete original range
is already available and compression is unnecessary or disabled, it can be shown as
historical data without an LLM call. Later available history is not hidden merely
because selection has not yet run. An actual source gap still stops projection at
its observation slot. Final prompt budgeting and existing degradation/hard-limit
rules still apply to the entire projection.

## Investigation of legacy coordinate evidence

The investigation covers the production writers/readers at original base
`f7c7befc3bf9a82c994c75cd7192d15bac6fbba8` and the implementation lineage through
v3 `77e71a1f3e830771037e2660585f53a7e184d63b`:

- `RunExecutionContext.nextContextSegment()` originally used the in-memory expression
  `++contextSegment * 1_000_000_000L`. `ProgressState`, the checkpoint progress writer
  and `PersistentCheckpoint` did not save that counter or a request-to-segment map.
- `captureModelInput()` assigns `History.Entry.historySequence` from message metadata
  `rei.historySequence`. That is a conversation/log position; it is not the private
  Run segment/message coordinate.
- `History.Input` stores the most recent actual input entries, trace size and optional
  preparation fingerprint. A fingerprint is an identity check, not an explicit
  coordinate or a reversible map to the former counter.
- The schema3 receipt contains project/root/conversation/run/message_key/payload ID/hash.
  The pointer and trace order prove occurrence identity and order within that trace,
  but do not bind a message to the private request segment or its raw-input offset.
- Protocol log sequences and legacy Turn ordinals are their own domains. Checkpoint
  references protect source bodies and authority, but do not change these domains.

No supported schema3 checkpoint format with sufficient explicit Run correspondence
was found in those writers. Therefore no speculative legacy adapter was added. A
schema3 trace/receipt alone remains `RUN_SOURCE_MAPPING_UNAVAILABLE / BLOCKED`.
The explicit schema4 request/segment/occurrence ledger added in v3 is supported by
`ModelMessageContextSources`; it is read identically at startup and ordinary runtime.
The reconstruction fixture has real explicit correspondence. It must not be described
as a general recovery of old checkpoints that lack that evidence.

`CompletedRunNextTurnTest` uses different current IDs across restart and mixes preceding
and following conversation history. It covers complete evidence, missing results and
schema3 evidence without coordinates, plus native protocol/ordinary-log mixtures,
no-compression projection and disabled compression. The earlier v3 same-ID Run test
remains a regression, not the proof of this cross-Run path. All fixtures and scorers
are synthetic; no real history, real model or paid API is used.

The 13 parameterized cases also include a changed accepted endpoint identity and
two different completed Runs where only the second lacks coordinates. They assert
original decision/call/result/final-answer order, a single physical occurrence,
the old Run's durable cursor, the independent next-Run cursor and the conversation
barrier across restart. This change does not repair already-invalid snapshots
created by an earlier unpublished implementation that crossed an unresolved slot.
