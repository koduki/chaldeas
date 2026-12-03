# 01. Chaldeas システム概要（Living Documentation 基盤）

Chaldeas は、**Git リポジトリ内の設計資産（Structurizr DSL・レイアウト・設計書・ADR）を、人間と AI エージェントがシームレスに共同編集するためのローカルファースト環境**です。

## 4 つの設計原則

1. **Models as Code とレイアウトデータの完全分離**: 論理構造は `workspace.dsl`、手動微調整座標や Waypoint は `workspace.json` に分離し、DSL の差分を汚しません。
2. **地図のズームイン・アウトによる粒度制御**: System Context → Containers → Components をダブルクリックやパンくずリストで往復します。
3. **ドキュメント・ADR・インタラクティブ図の三位一体**: 本ドキュメントのように Markdown 内にライブ C4 ビューを直接埋め込み、文脈を保ったままシステム内部へ潜れます。
4. **AI エージェント協調**: ローカルの JVM エンジンと直結し、構文・Inspection 検証済みの差分提案を受け取れます。

---

## システムコンテキスト（ライブ C4 ビュー）

下の図は静止画ではありません。ダブルクリックで `Containers` へズームインしたり、右上のトグルで **Strict C4 ⇔ Rich Cloud** 表示を切り替えたりできます。

:::c4-view{key="SystemContext" theme="c4"}

---

## コンテナ構成（単一 JVM + Web Studio）

実行時バックエンドは **JDK 25 + NGJ v0.3** の単一 JVM プロセス（`:server` / `:core` / `:host-adapters`）で構成されます。

:::c4-view{key="Containers" theme="c4"}

---

## 双方向リアルタイム同期フロー（Mermaid）

```mermaid
sequenceDiagram
    autonumber
    participant User as Developer (Monaco / Canvas)
    participant Web as Web Studio (React 19)
    participant Server as :server (Javalin WS/HTTP)
    participant Core as :core (NGJ v0.3)
    participant Host as :host-adapters (Structurizr)

    User->>Web: DSL を編集 (300ms デバウンス)
    Web->>Server: dsl/preview (JSON-RPC 2.0)
    Server->>Core: previewDsl$Fn.invoke(...)
    Core->>Host: parseDslAndMergeLayout(...)
    Host-->>Core: RawWorkspaceSnapshot JSON
    Core-->>Server: WorkspaceState (座標維持・階層計算済み)
    Server-->>Web: GraphView 更新 (< 500ms)
```
