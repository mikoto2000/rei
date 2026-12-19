# 実装前のレビュー R16〜R18

| 指摘 | 反映 |
| --- | --- |
| R16 | U4 は Phase 9 で別途承認する旧 ExternalAgent 固有データ。通常チャットと Local SubAgent の checkpoint、共有行は対象外。通常 retention と分離する。 |
| R17 | ホスト Workflow の入口を request / plan / status / approve-run / run / cancel / diff / test / evaluate / accept / reject / commit / merge / reconcile に統一。既存利用者向けの request・status と、個別の差分・テストを採用した。独立評価、受領、commit、merge を別権限で扱う。実装は Phase 8。 |
| R18 | Phase 2 は Local、既存 resume と Phase 3・4 に直接必要な実効権限、予算、保存と操作境界に限定。Plan HTTP は Phase 5、App Server は 6、CLI/Claude は 7、業務・上位は 8、旧経路撤去は 9、Copilot は 10 の変更直前に固める。 |
