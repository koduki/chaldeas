# 次世代アーキテクチャ・ドキュメント管理基盤 企画・要件定義レポート

> 〜人間とAIエージェントが協調する Gitローカルファーストな Living Documentation 環境〜

## 1. エグゼクティブサマリーと背景

### 1.1. 解決すべき課題（Problem Statement）

現代のソフトウェア開発において、システム設計書・インフラ構成図・意思決定記録（ADR）は、以下の3つの構造的要因により形骸化（陳腐化）し続けている。

- **抽象度の混在と表現の分断**: 従来のUMLや汎用作図ツール（draw.io, Lucidchart等）では、論理的なアプリ構成と物理的なインフラ詳細（LB、台数、サブネット）が1枚の図に混在し、読み手が意図する粒度で情報を把握できない。
- **コードと設計資産の乖離（Drift）**: 設計書をNotionやConfluence等のクラウドSaaSに隔離すると、GitのブランチやPull Requestと同期できず、実装変更に追従しない「死んだドキュメント」になる。
- **人間とAIエージェントの認知ギャップ**: AIコーディングエージェント（Antigravity CLI, Claude Code, Gemini CLI等）はリポジトリ内のテキスト（Markdown/DSL）を高精度に理解・編集できる一方、人間は空間的な図解とインタラクティブなドリルダウンによって全体像を直感的に把握する。両者が同じ設計資産をストレスなく共同編集できる環境が欠如している。

### 1.2. プロダクトのアイデンティティ

本プロダクト（**Chaldeas**）は単なる「作図ツール」でも汎用「Wiki（Notion型）」でもなく、「Gitリポジトリ内のコードと密結合した設計資産（モデル・図・仕様・ADR）を、人間とAIが双方向・シームレスに育てる Docs-as-Code プラットフォーム（Web/PWA）」と定義する。

---

## 2. コアコンセプト（4つの設計原則）

### 原則①：Models as Code とレイアウトデータの完全分離

- 唯一の真実（Single Source of Truth）は、Gitで差分レビュー可能なテキスト形式（Structurizr DSL および Markdown）に置く。
- GUI上で人間が微調整したノード座標・サイズ・矢印の折れ点（Waypoint）は、論理モデルとは完全に切り離されたメタデータ（`workspace.json`）に保存する。これにより、AIや開発者がテキスト側を変更しても手動レイアウトが破壊されず、逆にGUIで配置を整えてもDSLのGit差分は一切汚れない。

### 原則②：地図のズームイン・アウトによる抽象度と粒度の制御

- C4モデルの階層構造（System Context → Containers → Components）を中核とし、地図のようにダブルクリックやパンくずリストでシームレスにズームイン・アウトできるUXを提供する。
- さらに、同じモデルから「論理的な全体構成（Logical Overview）」「物理インフラ詳細（Production Detail：台数・LB・NW境界）」「動的シーケンス（Dynamic View）」を別々のビューとして切り出し、目的に応じた粒度の分離を強制する。

### 原則③：ドキュメント・ADR・インタラクティブ図の三位一体

- Markdown形式の設計書やADR（Architecture Decision Records）を一級市民として扱い、文書内にズームイン可能なライブC4ビューを直接埋め込む。静止画の貼り付けを廃止し、設計書の文脈からそのままシステム構造の深部へ潜れる体験を実現する。

### 原則④：AIエージェント（ACP / MCP）との自律協調ワークフロー

- ローカルで稼働するAIエージェントと ACP（Agent Client Protocol） および MCP（Model Context Protocol） で直結する。
- 人間がキャンバス上で選択した要素群やドキュメントの文脈をエージェントへ即座に渡し、AI側がMCPツールで構文・ルール検証（Inspection）を自己完結させた上で、Unified Diff として変更を提案・反映する。

---

## 3. 要件定義

### 3.1. 機能要件（Functional Requirements）

#### A. ドキュメント＆ナレッジ統合管理（Portal / Reader Mode）

- **統合ナビゲーションツリー**: リポジトリ内の `docs/` 配下を解析し、「アーキテクチャビュー（地図）」「設計ドキュメント（Markdown）」「意思決定ログ（ADR）」を統合した目次ツリーを表示する。
- **ライブ図埋め込み（Live Diagram Embed）**: Markdown内の独自ディレクティブ（例：`:::c4-view{key="Production-Detail" theme="cloud"}`）を解釈し、文書内にインタラクティブな図をインラインレンダリングする。
- **ADRライフサイクル管理**: ADRのステータス（Proposed / Accepted / Superseded）や関連するコンテナ・ビューへの双方向リンクを可視化する。

#### B. 双方向シームレス・スタジオ（Studio Mode）

- **3ペイン統合エディタ（Phase 1では2ペインから開始）**: 左ペインにコードエディタ（DSL/Markdown + Diff表示）、中央にdraw.ioライクなキャンバス、右ペインにインスペクタ＆AIチャットを配置する。
- **draw.ioライクな操作性**: スナップグリッド、スマート整列ガイド、複数選択移動、矢印Waypointの自由編集、自動整列リセットを提供する。
- **テキスト ⇔ GUI 双方向同期**:
  - テキスト編集時は300msデバウンスでパースし、既存座標を維持したままキャンバスを差分更新する。
  - GUI上のドラッグ配置変更は `workspace.json` のみを即時更新し、`workspace.dsl` には一切変更を加えない。
  - GUI上の新規要素・関係線追加は、対応するDSLブロック末尾へ構文をAST逆反映する（Phase 3）。

#### C. 表現力とテーマ着せ替え（Visualization & Themes）

- **マルチモード表示切替**: ワンクリックで以下の表示モードを切り替える。
  - **Strict C4 Mode**: 抽象度と責務のレビューに特化した標準ボックス表示。
  - **Rich Cloud Mode**: 公式テーマJSON（GCP / AWS / OCI / Kubernetes等、オフラインキャッシュ対応）や `technology` 属性に基づき、クラウドサービス公式SVGアイコン・インスタンス数バッジ・サブネット枠線を表示するプレゼン・インフラ詳細向け表示。
- **マルチダイアグラム拡張**: C4モデルに加え、シーケンス図やフローチャート用のMermaid / D2埋め込みレンダリングも同一ワークスペース内でサポートする。

#### D. AIエージェント連携（ACP / MCP Integration）

- **選択コンテキスト送信**: キャンバス上で選択したノード／エッジ群のID、関連DSL抜粋、参照ADRを自動パッケージ化してエージェントへプロンプト送信する。
- **自己検証ループ（Self-Correction）**: エージェントが生成したDSL案に対し、バックエンドのStructurizr MCPサーバー経由で構文チェック・欠損検査（technologyや説明漏れ）を自動実行し、エラーゼロの状態で提案させる。
- **Unified Diff レビュー＆ADR自動起票**: エージェントの修正案を左ペインにDiff表示し、人間が承認すると同時に変更理由をまとめたADRドラフトを自動生成する。

### 3.2. 非機能要件（Non-Functional Requirements）

- **Gitローカルファースト＆オフライン動作**: クラウドDBへのロックインを排除し、ローカルファイルシステム上のGitリポジトリを直接読み書きする。PWA（Progressive Web App）としてローカル起動・空間ブラウザ（XR）での利用にも対応する。
- **単一 JVM ランタイムによるシンプル運用**: 実行時のローカルバックエンドは **JDK 25 上の単一 JVM プロセス** に統一する（Node.js はフロントエンドのビルド時・開発時のみ使用し、実行時は不要）。
- **高レスポンス性能**: 300msデバウンス後のDSLパースからキャンバス再描画までのラウンドトリップを **500ms以内** に抑え、タイピング体験を阻害しない。
- **100%本家互換性**: DSLパーサーやルール検査エンジンは独自再実装せず、本家 `structurizr-dsl` / `structurizr-core` / `structurizr-client` / `structurizr-inspection` ライブラリ（Apache-2.0）を直接組み込んで互換性を保証する。
- **ローカルセキュリティ境界**: `127.0.0.1` バインドを既定とし、外部オリジンからの CSRF / DNS Rebinding / 不正 WebSocket 接続を防ぐため、`Origin` 検証・セッション CSRF トークン検証・リポジトリルート配下へのパス正規化閉じ込めを必須とする。

---

## 4. 基本システムアーキテクチャ

ローカル環境で完結する **「Webフロントエンド（React 19 / TS） ＋ 単一 JVM ローカルサーバー（JDK 25 + NGJ v0.3）」** 構成を採用する。設計判断の詳細は [ADR-0001](adr/0001-single-jvm-ngj-architecture.md) を参照。

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│ Frontend: Web / PWA Application (React 19, TypeScript, Vite)                 │
│  ┌──────────────────────┐  ┌───────────────────────┐  ┌───────────────────┐  │
│  │ Navigation & Docs    │  │ Studio Canvas         │  │ AI & Inspector    │  │
│  │ - Markdown + Live C4 │  │ - React Flow (xyflow) │  │ - ACP Chat Client │  │
│  │ - Monaco Editor/Diff │  │ - C4 / Cloud Nodes    │  │ - Inspection List │  │
│  └──────────┬───────────┘  └──────────┬────────────┘  └─────────┬─────────┘  │
└─────────────┼─────────────────────────┼─────────────────────────┼────────────┘
              │         HTTP + WebSocket (JSON-RPC 2.0)           │
              ▼                         ▼                         ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│ Single JVM Local Backend (JDK 25 — Gradle Multi-Module)                      │
│  ┌────────────────────────────────────────────────────────────────────────┐  │
│  │ :server (Java 25 / Javalin)                                            │  │
│  │ - HTTP/WS JSON-RPC Router, Static SPA Serving, Origin/Token Guard      │  │
│  │ - Local File Watcher (WatchService -> WS Push)                         │  │
│  └───────────────────────────────────┬────────────────────────────────────┘  │
│                                      ▼                                       │
│  ┌────────────────────────────────────────────────────────────────────────┐  │
│  │ :core (NGJ v0.3, --target=java25)                                      │  │
│  │ - Domain Model (record/enum ADT, @derive(JsonCodec))                   │  │
│  │ - Pure Layout Merger & Hierarchy / Breadcrumb Resolver (effects())     │  │
│  │ - Workspace Orchestration (effects(FsRead, FsWrite, Clock))            │  │
│  └───────────────────────────────────┬────────────────────────────────────┘  │
│                                      │ @java_adapter (Declared Trust Boundary)
│                                      ▼                                       │
│  ┌────────────────────────────────────────────────────────────────────────┐  │
│  │ :host-adapters (Java 25)                                               │  │
│  │ - structurizr-dsl / structurizr-client / structurizr-inspection Bridge │  │
│  │ - Confined File I/O, (Phase 3) MCP Java SDK / ACP Java SDK Bridges     │  │
│  └───────────────────────────────────┬────────────────────────────────────┘  │
└──────────────────────────────────────┼───────────────────────────────────────┘
              ┌────────────────────────┴──────────────────────────┐
              ▼                                                   ▼
┌──────────────────────────────────────┐   ┌───────────────────────────────────┐
│ Local Git Repository                 │   │ External / Local AI Agents (Ph3)  │
│  ├── docs/architecture/              │   │  - Antigravity CLI (agy acp)      │
│  │    ├── workspace.dsl  (論理モデル)│   │  - Claude Code / Gemini CLI       │
│  │    └── workspace.json (座標データ)│   └───────────────────────────────────┘
│  ├── docs/specs/*.md     (設計書)    │
│  └── docs/adr/*.md       (意思決定)  │
└──────────────────────────────────────┘
```

### 4.1. コンポーネント別の設計詳細

- **`:host-adapters`（Java 25 — 信頼境界アダプター層）**
  - 本家 `structurizr-dsl`・`structurizr-core`・`structurizr-client`・`structurizr-inspection` を直接組み込み、DSL 文字列のインメモリパース、ディスク上の `workspace.json` との座標マージ・書き戻し、Inspection 実行を担当する。
  - NGJ の `@java_adapter` 契約に従い、`public static` メソッドとしてプリミティブ／JSON 文字列境界のみを公開し、Structurizr の可変 Java オブジェクトモデルやファイルシステム操作を `:core` から隔離する。
  - Phase 3 では公式 **MCP Java SDK**（`io.modelcontextprotocol.sdk`）および **ACP Java SDK**（`agentclientprotocol/java-sdk`）のアダプターもこの層に配置する。
- **`:core`（NGJ v0.3 / `dev.ngj` Gradle プラグイン / `--target=java25`）**
  - `record` / `enum`（代数的データ型）と `@derive(JsonCodec)` によるリフレクションレス JSON シリアライズを中核に、ノード座標マージ・フォールバック配置計算・階層ズーム／パンくず解決・ビュー要約・レイアウト正規化を **純粋関数（`effects()`）** として実装する。
  - 副作用を伴う操作は `effects(FsRead, FsWrite, Clock)` として型レベルで明示し、コンパイル時に伝播検査を行う。
  - Phase 2〜3 では `Untrusted<String>` / `Validated<T>`（外部入力検証）や `protocol`（AI Diff 承認→ADR生成の状態遷移）を段階導入する。
- **`:server`（Java 25 / Javalin）**
  - HTTP / WebSocket（JSON-RPC 2.0）エンドポイント、静的アセット（ビルド済み `web/dist`）配信、および `WatchService` による `docs/architecture/` ファイル監視→WebSocket Push 通知を担う。
  - `localhost` セキュリティ（`Origin` チェック、セッショントークン検証）を全 API・WebSocket に適用する。
- **`web/`（React 19 + TypeScript + Vite + React Flow + Monaco Editor）**
  - **React Flow カスタムノード群**:
    - `C4Node`: C4 標準の種別・技術スタック・説明・ドリルダウン可能インジケータを表示（ダブルクリックで下位ビューへズームイン）。
    - `CloudResourceNode` / `DeploymentGroupNode`（Phase 2）: GCP/AWS/OCI 公式SVGアイコン・インスタンス数バッジ・VPC/サブネットの入れ子グループを表現。
  - **Markdown ライブレンダラー（Phase 2）**: Unified / Remark / Rehype により Markdown 内の `:::c4-view` ディレクティブをインタラクティブなミニビューアへ置換する。

---

## 5. データモデルとリポジトリ標準構成

### 5.1. 管理対象リポジトリの標準構成

Gitリポジトリ内には、ツール固有のロックインファイルを一切置かず、可読性の高い標準ファイルのみを配置する。

```text
repository-root/
├── src/                        # アプリケーション・IaCソースコード
└── docs/
    ├── architecture/
    │   ├── workspace.dsl       # [正] C4論理モデル・デプロイメント定義・テーマ指定（!identifiers hierarchical 推奨）
    │   ├── workspace.json      # [副] 本家Structurizr互換JSON（GUIで手動調整したノード座標・矢印Waypointを保持）
    │   └── themes/             # 社内独自アイコン・カスタムテーマJSON（任意）
    ├── specs/
    │   ├── 01-overview.md      # システム概要（:::c4-view で図をライブ埋め込み）
    │   └── 02-infra-nw.md      # インフラ・NW設計書（Production-Detailビューを埋め込み）
    └── adr/
        ├── 0001-use-cloud-run.md
        └── 0002-async-event-bus.md
```

### 5.2. Chaldeas 自身のビルド構成（Gradle マルチモジュール + Vite）

```text
chaldeas/
├── settings.gradle.kts         # :host-adapters, :core, :server
├── host-adapters/              # Java 25 (structurizr-dsl/client/inspection + Confined FS)
├── core/                       # NGJ v0.3 (dev.ngj plugin, target=java25)
├── server/                     # Java 25 (Javalin HTTP/WS, WatchService, Static SPA)
├── web/                        # React 19 + TS + Vite + @xyflow/react + Monaco
└── docs/                       # Chaldeas 自身のドッグフーディング設計資産
    ├── requirements.md
    ├── architecture/workspace.dsl
    ├── specs/phase1-design.md
    └── adr/0001-single-jvm-ngj-architecture.md
```

---

## 6. 開発フェーズとマイルストーン

リスクを最小化し、早期にドッグフーディング（本リポジトリ自身の設計管理への適用）を開始するため、以下の3段階で構築を進める。

1. **Phase 1: コアエンジン＆双方向ビューアMVP（目標：2〜3週間）**
   - Gradle マルチモジュール（`:host-adapters` / `:core` / `:server`）＋ NGJ `v0.3`（`--target=java25`）基盤の構築。
   - 本家 `structurizr-dsl` / `structurizr-inspection` パース＆`workspace.json` 座標マージ・永続化 API（HTTP + WebSocket JSON-RPC 2.0 + ファイル監視 Push）の実装。
   - React Flow ＋ Monaco Editor の2ペイン画面構築。300msデバウンスのライブプレビュー、ダブルクリックによる階層ズームイン／パンくずズームアウト、ドラッグ座標の `workspace.json` 永続化、自動整列リセットを実現する。
   - `chaldeas` 自身の `docs/architecture/workspace.dsl` を用いたドッグフーディング開始。
2. **Phase 2: ドキュメント統合＆クラウドアイコン表現（目標：2〜3週間）**
   - 左ペインのドキュメントツリー（Markdown / ADR閲覧）と、Markdown内へのライブC4ビュー埋め込み機能の実装。
   - 公式テーマJSON（GCP/AWS等、ローカルキャッシュ対応）の読み込み、Strict C4 モード／Rich Cloud モードの切替、スナップ・整列ガイド、Mermaid/D2 埋め込みの実装。
3. **Phase 3: AIエージェント（ACP / MCP）協調＆AST逆反映（目標：3〜4週間）**
   - MCP Java SDK による Structurizr MCP サーバー（構文・Inspection検証ツール）と ACP Java SDK による `agy acp` / Claude Code / Gemini CLI 連携の実装。
   - NGJ の `Untrusted<T>` / `protocol` を活用した選択コンテキスト送信、Unified Diff 承認 UI、ADR ドラフト自動起票、GUI からの要素追加時の DSL 自動追記（AST 逆反映）の実装。
