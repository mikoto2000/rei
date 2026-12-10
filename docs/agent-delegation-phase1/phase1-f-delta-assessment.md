# Phase 1-F 開始時の差分

2026-12-11 JST に `git fetch origin` が成功した。`origin/main` は `f6a329f924ec2067b89c2df715ca2a8114901aee`。前回設計基準との差は 0 コミット・0 パス。Run、SubAgent、外部 Runtime、認可・予算、設定・認証、通常チャット、SQLite migration、CLI／Web／Native と既存テストに、前回基準からの差分はない。ローカル main は `eaab00e11245289fec53ed33d1f28420bf69eb5f` のまま。

前回成果物は最新 main に含まれないため、`d50771ac73747cdfbde8c3744fd5abfd8f93aad0` の設計 Markdown 40 本だけを専用 Worktree に取り込んだ。Phase 0～1-E の既存 ref と Worktree は維持する。[Phase 1-E 固定コミット](https://github.com/mikoto2000/rei/blob/d50771ac73747cdfbde8c3744fd5abfd8f93aad0/docs/agent-delegation-phase1/README.md)

今回のソース照合で、同梱 Role は `researcher/reviewer/document-editor` の 3 件、`readFile` は Local SubAgent の許可リスト外と確認した。前回例の修正と移行時の回帰条件に反映する。[許可リスト](../../src/main/java/dev/mikoto2000/rei/subagent/SubAgentToolPolicy.java#L12) · [同梱 Role の扱い](phase1-e/review-r10-r15.md)
