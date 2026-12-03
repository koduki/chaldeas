# chaldeas

人間とAIエージェントが協調する Gitローカルファーストな Living Documentation 環境（次世代アーキテクチャ・ドキュメント管理基盤）。

## アーキテクチャ概要

実行時ランタイムは **JDK 25 上の単一 JVM プロセス（Java 25 + [NGJ v0.3](https://github.com/koduki/ngj)）** に統一し、本家 Structurizr ライブラリ（`structurizr-dsl` / `structurizr-client` / `structurizr-inspection`）を信頼境界モジュールへ組み込んでいます。

- `:host-adapters`（Java 25）: Structurizr DSL パース・`workspace.json` レイアウトマージ・Inspection・リポジトリ閉じ込めファイル I/O
- `:core`（NGJ v0.3, `dev.ngj`, `--target=java25`）: `@derive(JsonCodec)` 値型モデル、純粋関数（`effects()`）による座標マージ・階層パンくず解決・レイアウト正規化、`@java_adapter` 経由のワークスペース制御
- `:server`（Java 25 / Javalin）: HTTP / WebSocket JSON-RPC 2.0 サーバー、`WatchService` 外部変更 Push、`localhost` セキュリティ、ビルド済み SPA 配信
- `web/`（React 19 + TypeScript + Vite + React Flow + Monaco Editor）: 2ペイン Studio UI（300ms デバウンスライブプレビュー、ダブルクリックズームイン／パンくずズームアウト、ドラッグ座標の `workspace.json` 永続化）

## ドキュメント

- [企画・要件定義レポート](docs/requirements.md)
- [Phase 1 詳細設計書](docs/specs/phase1-design.md)
- [ADR-0001: JDK 25 + NGJ v0.3 による単一 JVM バックエンド構成](docs/adr/0001-single-jvm-ngj-architecture.md)
- [ドッグフーディング用アーキテクチャモデル (`workspace.dsl`)](docs/architecture/workspace.dsl)

## ビルド・起動方法

### 前提条件

- JDK 25+
- Node.js 22+ & pnpm（フロントエンドのビルド・開発時のみ。本番実行時は不要）
- [koduki/ngj](https://github.com/koduki/ngj) をローカル Maven へ公開済み（または `-PngjDir=/path/to/ngj` で複合ビルド指定）:
  ```bash
  # koduki/ngj リポジトリにて
  NGJ_BUILD_JDK_VERSION=25 ./gradlew publishToMavenLocal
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
