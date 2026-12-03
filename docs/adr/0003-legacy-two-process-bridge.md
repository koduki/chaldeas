# ADR-0003: Java 21 + Node.js/TS ハイブリッドブリッジ構成（初期案）

- **Status**: Superseded
- **Date**: 2026-11-26
- **Superseded By**: ADR-0001
- **Related Views**: `Containers`
- **Related Elements**: `chaldeas.localServer`

## Context

企画初期段階では、`structurizr-dsl` を実行する Java 21 プロセス（GraalVM Native Image 想定）と、ファイル監視・WebSocket・MCP/ACP ブリッジを担う Node.js / TypeScript ハブプロセスを並走させる 2 プロセス構成を検討していた。

## Decision

初期仕様草案では Java 21 + Node.js/TS の 2 プロセス構成を仮置きした。しかし、プロセス間 IPC の運用複雑性、GraalVM Native Image の早期導入コスト、および `koduki/ngj` v0.3 の Java Adapter / Gradle プラグイン整備を受け、本決定は **ADR-0001** によって置き換えられた。

## Consequences

- 実行時ランタイムに Node.js ハブを持たず、JDK 25 上の単一 JVM プロセス（`:host-adapters` / `:core` / `:server`）に統合する方針へ移行済み。
