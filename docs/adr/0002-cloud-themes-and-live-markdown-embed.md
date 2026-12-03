# ADR-0002: クラウドテーマ分離と Markdown ライブ C4 埋め込みの採用

- **Status**: Accepted
- **Date**: 2026-12-03
- **Related Views**: `Production-Detail`, `Containers`
- **Related Elements**: `chaldeas.webStudio`, `chaldeas.hostAdapters`

## Context

Phase 1 では `Strict C4` 表現による 2 ペイン Studio と `workspace.json` のレイアウト分離を実現した。しかし次の課題が残っていた。

1. **抽象表現とインフラ詳細の両立**: 論理構造のレビューではシンプルな C4 ボックスが適している一方、インフラ・NW レビューでは VPC・サブネットの入れ子、インスタンス数（例：`x3`）、クラウドサービス固有アイコンを一目で把握したい。
2. **設計書と図の分断**: Markdown に静止画や外部リンクを貼る方式では、設計文書の文脈から直接下位レイヤーへズームインしたり、最新の `workspace.dsl` 変更へ追従したりできない。
3. **オフライン要件**: `theme https://...` のようなリモートテーマ指定がオフライン環境やレート制限下で失敗しても、描画や編集が止まらない仕組みが必要である。

## Decision

1. **Structurizr Theme JSON + ローカルキャッシュ解決（`:host-adapters`）**:
   - `ThemeCacheResolver` によりローカルテーマディレクトリ（`docs/architecture/themes/`）を解決し、リモート URL テーマは SHA-256 キーで `<repo>/.chaldeas-cache/themes/` へキャッシュしてオフラインでも再利用可能とする（ネットワーク失敗時は非ブロッキングで継続）。
2. **Strict C4 ⇔ Rich Cloud のワンクリック表示切替**:
   - 論理モデルは共通のまま、フロントエンド側で `Strict C4 Mode`（構造レビュー重視）と `Rich Cloud Mode`（公式テーマ SVG アイコン・インスタンス数バッジ・VPC/サブネットの入れ子グループ `DeploymentGroupNode`）を瞬時に切り替えられるようにする。
3. **Markdown ライブ埋め込み（`:::c4-view`）とマルチダイアグラム拡張**:
   - Remark プラグインで `:::c4-view{key="..." theme="..."}` を解釈し、Markdown 文書内で独立してズームイン・アウトやモード切替ができる `LiveC4Embed` コンポーネントとして描画する。
   - 同一 Markdown レンダラー内で `mermaid`（ブラウザ内 SVG）および `@terrastruct/d2`（WASM ベース）のコードブロックもレンダリングする。

## Consequences

- **Positive**:
  - 設計書・ADR・C4 ビューが Git 同一リポジトリ内で双方向リンクされ、静止画の陳腐化を完全に排除できる。
  - 同じ DSL から「抽象レビュー用」と「インフラ詳細用」の両方の表現を切り替えられる。
- **Negative / Trade-offs**:
  - React Flow で親子グループ（`parentId`）を扱うため、`:core` の `LayoutEngine.ngj` で親ノードを子ノードより先に出力し、手動座標を相対座標へ変換する責務が増える。
