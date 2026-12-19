# 前回基本設計以降の差分

2026-12-11 JST に `git fetch origin` が成功した。`origin/main` は `f6a329f924ec2067b89c2df715ca2a8114901aee`。前回設計基準との差分は 0 コミット・0 パス。fetch で追加された別ブランチは main の差分に含まれない。ローカル main は `eaab00e11245289fec53ed33d1f28420bf69eb5f` のまま。

したがって SubAgent／ExternalAgent、LLM、通常 Chat、Run／Session／Project、Goal／Scheduler／Dot、DAG、Checkpoint、認可、予算・profile、永続化、外部 Runtime、CLI／Web／Native と関連テストで前回基準からの実装変更はない。Phase 0 以降の profile／レビュー復旧の差は [前回差分](phase0-delta-assessment.md) を維持する。

前回成果物 `49c076697f3314d542f97b4a9ba92d6195bbded1` は最新 main に含まれない。固定コミットの `docs/agent-delegation-phase1/` 14 ファイルだけを専用ブランチへ取り込み、設計の修正を行った。Phase 0 は [固定コミット](https://github.com/mikoto2000/rei/blob/8b67f5453520aed9beaf89eaee3a3797248e1db1/docs/agent-delegation-phase0/README.md) を参照する。前回の Worktree とブランチは保持する。
