# chaldeas

人間とAIエージェントが協調する Gitローカルファーストな Living Documentation 環境（次世代アーキテクチャ・ドキュメント管理基盤）。

## アーキテクチャ概要

実行時ランタイムは **JDK 25 上の単一 JVM プロセス（Java 25 + [YAME v0.3](https://github.com/koduki/yame)）** に統一し、本家 Structurizr ライブラリ（`structurizr-dsl` / `structurizr-client` / `structurizr-inspection`）を信頼境界モジュールへ組み込んでいます。

- `:host-adapters`（Java 25）: Structurizr DSL パース・`workspace.json` レイアウトマージ・Inspection・テーマ JSON オフラインキャッシュ解決（`ThemeCacheResolver`）・リポジトリ閉じ込めファイル／ドキュメント I/O（`ConfinedFileBridge` / `DocsBridge`）
- `:core`（YAME v0.3, `dev.yame`, `--target=java25`）: `@derive(JsonCodec)` 値型モデル、純粋関数（`effects()`）によるネスト階層レイアウト正規化・座標マージ・Markdown/ADR カタログ＆双方向リンク構築（`DocsEngine.yame`）、`@java_adapter` 経由のワークスペース／ドキュメント制御
- `:server`（Java 25 / Javalin）: HTTP / WebSocket JSON-RPC 2.0 サーバー（`docs/*` API・RPC 含む）、`WatchService` 再帰監視 Push（`.dsl` / `.json` / `.md`）、`localhost` セキュリティ、ビルド済み SPA 配信
- `web/`（React 19 + TypeScript + Vite + React Flow + Monaco Editor + Mermaid + D2 WASM）:
  - **Portal / Reader Mode**: 統合ナビゲーションツリー、GFM Markdown、ADR ライフサイクル管理、インタラクティブ `:::c4-view` ライブ埋め込み、Mermaid / D2 インライン描画
  - **Studio Mode**: `Strict C4 ⇔ Rich Cloud` 着せ替え（公式アイコン SVG・インスタンス数バッジ・VPC/Subnet グループ）、スマート整列ガイド、折れ点（Waypoint）自由編集、`dagre` Auto Tidy、Markdown ライブプレビュー編集

## ドキュメント

- [企画・要件定義レポート](docs/requirements.md)
- [システム全体概要 (`01-overview.md` — ライブ図・Mermaid 埋め込み)](docs/specs/01-overview.md)
- [本番インフラ＆NW 構成 (`02-infra-nw.md` — Rich Cloud・D2 埋め込み)](docs/specs/02-infra-nw.md)
- [Phase 1 詳細設計書](docs/specs/phase1-design.md)
- [Phase 2 詳細設計書](docs/specs/phase2-design.md)
- [ADR-0001: JDK 25 + YAME/NGJ v0.3 による単一 JVM バックエンド構成](docs/adr/0001-single-jvm-ngj-architecture.md)
- [ADR-0002: Structurizr テーマ JSON と Markdown ライブ図埋め込みの採用](docs/adr/0002-cloud-themes-and-live-markdown-embed.md)
- [ドッグフーディング用アーキテクチャモデル (`workspace.dsl`)](docs/architecture/workspace.dsl)

## ビルド・起動方法

### 前提条件

- JDK 25+
- Node.js 22+ & pnpm（フロントエンドのビルド・開発時のみ。本番実行時は不要）
- [koduki/yame](https://github.com/koduki/yame) をローカル Maven へ公開済み（または `-PyameDir=/path/to/yame` で複合ビルド指定）:
  ```bash
  # koduki/yame リポジトリにて
  YAME_BUILD_JDK_VERSION=25 ./gradlew :compiler:publishToMavenLocal :gradle-plugin:publishToMavenLocal
  ```

### バックエンド検証＆ビルド

```bash
./gradlew check
./gradlew :server:fatJar
```

### フロントエンドビルド

```bash
cd web
pnpm install
pnpm run build
```

### ローカル起動

```bash
./gradlew :server:run --args="--repo . --port 4173"
# または単一 Fat JAR で起動
java -jar server/build/libs/chaldeas-server-0.1.0-SNAPSHOT-all.jar --repo . --port 4173
```

開発時に Vite HMR を使う場合:

```bash
./gradlew :server:run --args="--repo . --port 4173 --dev-origin http://localhost:5173"
# 別ターミナルで
cd web && pnpm run dev
```
