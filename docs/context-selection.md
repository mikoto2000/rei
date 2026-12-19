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

The startup migration inventories and matches identities; it does not run the
complete ordinary protocol/visibility resolver over every legacy range and does
not persist every missing-source range or reason. Some coverage is therefore
verified only on normal history reading. Legacy Turn positions still follow the
existing projection's ordinal-derived sequence domain; arbitrary external deletion
or reordering of Turn rows has not been proved safe for incremental rebuilding.
Imported selected Run blocks retain their IDs, but complete physical-source
unification between newly replayed native log records and Run-domain records is
not implemented. Deduplication currently operates on candidate IDs, so this
cross-domain case needs follow-up before claiming the no-duplication acceptance
criterion. Old Run observations whose original tool protocol was never persisted
are not recoverable from a summary or raw results alone. Malformed managed log JSON
currently stops the startup inventory rather than recording a per-scope gap; this
is another conservative behavior requiring review.

These gaps mean the complete migration acceptance criteria are not yet established.
They should be resolved before release. No real-user migration, live model quality
measurement, paid inference, power-loss test, or interactive Shell/Web smoke test
was performed for this change.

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
stop writers first. An old executable must not open schema 41 directly. See
[storage migration](storage-migration.md). The restore mechanism is covered by the
existing storage tests; a user installation was not changed.
