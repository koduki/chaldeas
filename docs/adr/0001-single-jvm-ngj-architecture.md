# ADR-0001: JDK 25 + NGJ v0.3 による単一 JVM バックエンド構成の採用

- **Status**: Accepted
- **Date**: 2026-12-03
- **Supersedes**: ADR-0003
- **Related Views**: `SystemContext`, `Containers`, `CoreComponents`
- **Related Elements**: `chaldeas.ngjCore`, `chaldeas.localServer`, `chaldeas.hostAdapters`

## Context

初期企画案ではローカルバックエンドを「Java 21（Structurizr パーサー専用 / GraalVM Native Image）＋ Node.js / TypeScript（ファイル監視・WebSocket・MCP・ACP ハブ）」の2プロセス構成としていた。しかし以下の課題があった。

1. **構成の過剰複雑化**: 2プロセス間の IPC、起動・異常終了の同期、ビルド＆配布パイプラインの二重化が発生する。
2. **GraalVM Native Image の早期導入コスト**: Structurizr の動的ロード／Jackson 周辺のリフレクション設定が Phase 1 の立ち上げ速度を阻害する。一方、常駐 JVM プロセスでのインメモリ DSL パースは数十ミリ秒で完了するため、500ms 応答要件に対して Native Image は不要である。
3. **本家互換性の維持**: `structurizr-dsl` / `structurizr-inspection` は Java 実装のみが本家公式であり、TypeScript での再実装は仕様追従リスクが高い。一方、本家アプリ（`structurizr local`）自体はブラウザ手動リロード前提のモノリシック構成であり、インメモリ差分パースや React Flow 連携には不向き。
4. **AI 協調開発との親和性**: JVM 上の静的型付け・値型指向言語 [NGJ](https://github.com/koduki/ngj)（`v0.3`、`--target=java25`）が、静的 Java Adapter 境界（`@java_adapter`）・Effect 伝播検査・リフレクションレス `@derive(JsonCodec)`・Gradle プラグイン（`dev.ngj`）を備え、実用段階に達した。

## Decision

1. **実行時ランタイムを JDK 25 単一 JVM プロセスに統一する**。Node.js はフロントエンド（`web/`）のビルド・開発時のみに使用し、本番実行時はビルド済み SPA を JVM サーバーから直接配信する。
2. **本家 Structurizr の Java ライブラリ群**（`structurizr-core` / `structurizr-dsl` / `structurizr-client` / `structurizr-inspection`, Apache-2.0）を直接組み込む。
3. **Gradle マルチモジュールで信頼境界を分離する**:
   - `:host-adapters`（Java 25）: Structurizr ライブラリ呼び出し、パス閉じ込め済みファイル I/O、および将来の MCP/ACP Java SDK 接続を担う。
   - `:core`（NGJ v0.3, `dev.ngj`, `--target=java25`）: ドメインモデル（`record`/`enum` ADT）、座標マージ・階層解決（純粋関数 `effects()`）、ワークスペース制御（`effects(FsRead, FsWrite, Clock)`）を実装する。
   - `:server`（Java 25 / Javalin）: HTTP / WebSocket JSON-RPC 2.0、ファイル監視（`WatchService`）、`localhost` セキュリティ（`Origin` / トークン検証）、静的アセット配信を担う。

## Consequences

- **Positive**:
  - 実行時プロセスが 1 本に集約され、IPC オーバーヘッドと運用複雑性が消滅する。
  - `:host-adapters` → `:core` → `:server` の単方向依存により、NGJ の `dev.ngj` プラグインのビルド順序（`compileNgj` → `compileJava`）と自然に整合し、同時に「外部 Java 依存を信頼境界に閉じ込める」設計原則がモジュール構造として強制される。
  - `structurizr-dsl` との 100% 互換性を維持しつつ、NGJ のドッグフーディングを実アプリケーションで進められる。
- **Negative / Trade-offs**:
  - ビルドおよび実行環境に JDK 25 以上が必要（将来的に `jpackage` / `jlink` または Docker で配布ハードルを下げる）。
  - `:host-adapters` ⇔ `:core` 間の構造化データは当面 `@derive(JsonCodec)` を用いた JSON 文字列で受け渡す（500ms 予算に対して数ミリ秒であり Phase 1 では十分許容可能）。
