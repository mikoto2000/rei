# Original-history selection (#715)

Production context compression retains copies of original source fields. The model
scores candidate IDs; it cannot supply retained prose. The existing trigger,
recent window, conversation/Run separation, cancellation monitor, retry cooldown,
Run/Goal accounting and final request hard limit remain in use.

## Request and selection

`CandidateBuilder` uses `ModelMessageTransactions.completePrefixes`. Tool call IDs,
names, literal arguments and every result stay in one block. Stored message text,
arguments and results are copied without normalization. Each block records its
source scope, positions, stable Turn/payload locator where available, content
SHA-256 and deterministic ID. A restored Run block keeps its original ID when it
becomes a conversation candidate. Display-only protocol conversions and media
without a supported lossless source representation are ineligible for selection.

If no whole block fits, compression fails and preserves the prior snapshot and cursor.

Large tool results are scored from their complete original fields. The deterministic
projection can use an existing raw-result reference plus its digest; the snapshot
still keeps the exact original fields and the reference. Referenced bodies are
reread without the ordinary display cache before scoring and again under the
SQLite writer lock immediately before the selection transaction. Managed retention
cannot delete them between that verification and source-pin creation. A missing
or mismatched pointer/body stops progress. Newly created raw files can remain after
a failed score call, as with the existing raw-result preservation path; the
selection and cursor do not change.

The score reply must be one JSON array containing exactly `{id, score}` per
candidate, with integer scores 0–100. Duplicate JSON fields, duplicate/missing/
unknown IDs, coercion, additional fields, trailing JSON/prose, tool calls and
provider output truncation fail the whole operation. Responses are bounded at
4 MiB. No parsing repair or free-text fallback is attempted.

Priority is score descending, source order ascending, ID ascending. A block that
does not fit is skipped; the final selected blocks return to source order. Token
estimates include the complete serialized source fields, provenance header and
system-message overhead. `summary-tokens` bounds this projection, not the score
reply or provider-reported score tokens. If a saved projection exceeds a newly
lowered setting, sending it fails with the existing size category.

A rebuild batch covers complete prefixes bounded at roughly four score-input
budgets, while permitting one indivisible oversized first exchange. Candidate
payloads are packed or split at Unicode codepoint boundaries, with at most 64
pages. All pages share one deadline and existing call/token accounting. A block's
score is the maximum of its page scores. Intermediate scores are never saved.
This aggregation is a defined heuristic, not an assertion that pagewise scoring
is equivalent to one full-context inference.

The shared `LlmConversationCompressor` transport has an explicit scoring mode. Its
legacy prose mode and the file repository remain available for comparison and
existing isolated tests; production Spring wiring always chooses
`SelectionHistoryRepository` plus `OriginalHistorySelector`. A missing production
selector fails; it cannot enter the prose path.

## API and settings

`summary-model-feature` and the accepted parent connection continue to choose the
endpoint/model/API. The request plan is resolved before sending. The existing `context-summary` accounting purpose is retained. No API switch,
model fallback or automatic resend follows a failed score request. The existing
usable Responses route is retained; a configured Chat Completions route remains
that route. This change does not probe a server for an alternative API.

Optional `model-capabilities.reasoning-none: supported` declares support for the
specific value `none`; unsupported and unknown retain the normal effort. Named
profiles use their captured effective capability, and model changes invalidate
model-specific declarations as before. This setting is optional and no existing
key or environment variable is removed. The generic reasoning-effort declaration
alone does not authorize `none`.

Scoring resolves one immutable connection plan per selection. Page sizing counts the actual
system instructions and current-task context together with candidate data and the actual
provider-capped output reservation, including configured thinking reserve. Provider caps
smaller than the required score JSON force fewer candidates per page; if even one score
cannot fit, selection fails before sending. Input also stays within the existing configured
model/summary context limit, safety margin and summary-input cap. These are configured
limits plus conservative token estimates, not a discovered provider tokenizer/window.
The available route is the route represented by the accepted connection or dedicated
feature. A configured Responses route is used directly; no probe or retry changes API.
An additional same-model Responses route on a Chat-Completions-only binding is not
currently discovered or represented, and that preference case remains unverified.

A provider-created permit binds the scoring exception to the actual endpoint and
model. A purpose string cannot authorize it. Production Responses applies `none`
only to a permitted independent score request; ordinary requests retain `low`.
Local chat-template thinking controls apply only to Chat Completions and are not
used to infer Responses capabilities. Tools and parent replay authority are not
inherited. SDK retries remain disabled.

## Storage and startup

Schema 41 adds `context_selections` and `context_selection_legacy` under the
existing highest-priority startup gate, process lease, verified backup and SQLite
transaction. No LLM is constructed or called by this migration. Old summary files
and cursors remain in the backup and original paths. The migration inventories
root and project summaries, includes managed conversation logs in verified backups, matches known conversation/log/Run/archive keys from
sessions, logs and Turn metadata, and preserves unresolvable hashes as
`UNRESOLVED`. Malformed cursors are `BLOCKED` rather than imported positions.

Schema 42 adds a startup reconciliation journal (`context_selection_rebuild`) and a
stable Turn source journal (`context_selection_turn_sources`). Known old ranges are
checked locally using the ordinary log reader and `CancelledTaskHistory` visibility;
protocol bodies use the same published-payload validation as ordinary restoration,
plus receipt/owner/role checks. Diagnostics record the first unsafe projected position,
source locator, and reason separately from the old cursor. The successful new cursor
still starts at zero. A known gap is checked before scoring and again in the commit
transaction. Sources and old summaries are preserved on failure. Turn projection uses
SQL ordinal rather than the returned list index, and journals completed source identities
on first automatic read; missing or reordered rows cannot silently reuse a cursor.
Malformed JSONL lines keep the ordinary reader's skip policy. Concrete explicit sequence
gaps are recorded instead of turning a skipped line into a global startup failure.
Unknown timestamps have stable null-first ordering; archive visibility remains conservative.

Each successful snapshot contains its version, exact scope, revision, new cursor,
legacy target, retained blocks and `PENDING`/`PARTIAL`/`COMPLETE` rebuild state.
The new cursor starts at zero and never copies the legacy target. Reads never
project legacy summary text. Revision comparison, snapshot, cursor, rebuild state
and raw-result protection commit in one SQLite transaction, after scoring and a
final cancellation check. Storage failure rolls back all of them.

All registered raw results in the selected source conversations are conservatively
pinned while their blocks are retained. Existing native `HISTORY` pins are kept
for covered protocol records, avoiding a non-atomic transfer between storage.db
and the separate model-payload database. This deliberately over-retains sources;
it can increase pressure on existing storage capacities. Precise release of
unselected protocol payloads is future work. No retention setting is enabled. Disabling compression stops scoring while still projecting already committed original blocks and respecting the existing final request limit.

Normal history reading remains the single owner of archive visibility, timestamps,
protocol manifests and replay grants. Missing log coverage is rejected
before it can become cursor progress. A protocol payload that has already been
released cannot be replaced with displayed prose. Available original records stay
on disk; the ordinary hard-limit and failure categories still apply.

## Limits needing follow-up review

Run-domain legacy cursors cannot currently be mapped back to original Run segment/message
positions from native log positions alone. These scopes are durably blocked with
`RUN_SOURCE_MAPPING_UNAVAILABLE`; source text is never inferred from old summaries or
raw tool results. Recovery of this case remains necessary before claiming full migration
acceptance. Protocol manifests and visibility are checked at startup, but arbitrary
legacy histories without reliable sequence/protocol ownership cannot be proved complete.
A malformed line with no recoverable conversation identity conservatively blocks selection
for every old scope in that directory and records the file/line reason. An invalid record
with a reliable different conversation ID does not block this scope. Ordinary log display
keeps its existing skip policy; startup itself is not stopped by malformed JSONL. Precise
reconstruction of a missing legacy record remains impossible without the original source.

Run/native-log candidate union uses unique, exactly matched, published payload references
within one owning conversation. Fully identical or contained physical sources are kept
once. Ambiguous repeated payload content is not assigned an occurrence identity; partial
block overlap is rejected rather than splitting tool transactions. This is a conservative
subset of complete cross-domain source union, so the full no-duplication criterion is not
yet established for every legacy representation.

Child-JVM tests now terminate before, within, and after the selection SQL transaction,
and after startup reconciliation before commit. They verify whole old/new states and
idempotent restart. They are process-crash tests, not physical power-loss tests.
No real-user migration, live model quality measurement, paid inference, or interactive
Shell/Web smoke test was performed.

## Reproduction

Run with JDK 25 using the repository Maven Wrapper:

```sh
./mvnw -Pfull '-Dtest=**/core/contextbudget/*Test,**/storage/*Test,**/llm/*Test,PackageArchitectureTest,ArchitectureGuardTest,ArchitectureSourceReportTest' test
./mvnw checkstyle:check spotless:check
```

`full` excludes `live`. Tests use temporary storage and controlled models/HTTP
transports. `OriginalSelectionComparisonTest` writes
`target/issue715/comparison.json` from the checked-in fixture under
`src/test/resources/context-selection`. It compares the actual legacy and new
application paths with canned legacy summaries and fixture-derived scores. Its
retention, estimated projection tokens, call counts and elapsed times describe
those controlled paths only. They are not real-model quality or inference latency.

Rollback uses the existing verified-backup restore to an empty data directory;
stop writers first. An old executable must not open schema 42 directly. See
[storage migration](storage-migration.md). The restore mechanism is covered by the
existing storage tests; a user installation was not changed.
