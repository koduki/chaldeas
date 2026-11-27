# 次世代アーキテクチャ・ドキュメント管理基盤 企画・要件定義レポート

> 〜人間とAIエージェントが協調する Gitローカルファーストな Living Documentation 環境〜

## 1. エグゼクティブサマリーと背景

### 1.1. 解決すべき課題（Problem Statement）

現代のソフトウェア開発において、システム設計書・インフラ構成図・意思決定記録（ADR）は、以下の3つの構造的要因により形骸化（陳腐化）し続けている。

- **抽象度の混在と表現の分断**: 従来のUMLや汎用作図ツール（draw.io, Lucidchart等）では、論理的なアプリ構成と物理的なインフラ詳細（LB、台数、サブネット）が1枚の図に混在し、読み手が意図する粒度で情報を把握できない。
- **コードと設計資産の乖離（Drift）**: 設計書をNotionやConfluence等のクラウドSaaSに隔離すると、GitのブランチやPull Requestと同期できず、実装変更に追従しない「死んだドキュメント」になる。
- **人間とAIエージェントの認知ギャップ**: AIコーディングエージェント（Antigravity CLI, Claude Code, Gemini CLI等）はリポジトリ内のテキスト（Markdown/DSL）を高精度に理解・編集できる一方、人間は空間的な図解とインタラクティブなドリルダウンによって全体像を直感的に把握する。両者が同じ設計資産をストレスなく共同編集できる環境が欠如している。

### 1.2. プロダクトのアイデンティティ

本プロダクトは単なる「作図ツール」でも汎用「Wiki（Notion型）」でもなく、「Gitリポジトリ内のコードと密結合した設計資産（モデル・図・仕様・ADR）を、人間とAIが双方向・シームレスに育てる Docs-as-Code プラットフォーム（Web/PWA）」と定義する。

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

- **3ペイン統合エディタ**: 左ペインにコードエディタ（DSL/Markdown + Diff表示）、中央にdraw.ioライクなキャンバス、右ペインにインスペクタ＆AIチャットを配置する。
- **draw.ioライクな操作性**: スナップグリッド、スマート整列ガイド、複数選択移動、矢印Waypointの自由編集、ELK/Dagreアルゴリズムによる自動整列リセットを提供する。
- **テキスト ⇔ GUI 双方向同期**:
  - テキスト編集時は300msデバウンスでパースし、既存座標を維持したままキャンバスを差分更新する。
  - GUI上のドラッグ配置変更は `workspace.json` のみを即時更新する。
  - GUI上の新規要素・関係線追加は、対応するDSLブロック末尾へ構文をAST逆反映する。

#### C. 表現力とテーマ着せ替え（Visualization & Themes）

- **マルチモード表示切替**: ワンクリックで以下の表示モードを切り替える。
  - **Strict C4 Mode**: 抽象度と責務のレビューに特化した標準ボックス表示。
  - **Rich Cloud Mode**: 公式テーマJSON（GCP / AWS / OCI / Kubernetes等）や `technology` 属性に基づき、クラウドサービス公式SVGアイコン・インスタンス数バッジ・サブネット枠線を表示するプレゼン・インフラ詳細向け表示。
- **マルチダイアグラム拡張**: C4モデルに加え、シーケンス図やフローチャート用のMermaid / D2埋め込みレンダリングも同一ワークスペース内でサポートする。

#### D. AIエージェント連携（ACP / MCP Integration）

- **選択コンテキスト送信**: キャンバス上で選択したノード／エッジ群のID、関連DSL抜粋、参照ADRを自動パッケージ化してエージェントへプロンプト送信する。
- **自己検証ループ（Self-Correction）**: エージェントが生成したDSL案に対し、バックエンドのStructurizr MCPサーバー経由で構文チェック・欠損検査（technologyや説明漏れ）を自動実行し、エラーゼロの状態で提案させる。
- **Unified Diff レビュー＆ADR自動起票**: エージェントの修正案を左ペインにDiff表示し、人間が承認すると同時に変更理由をまとめたADRドラフトを自動生成する。

### 3.2. 非機能要件（Non-Functional Requirements）

- **Gitローカルファースト＆オフライン動作**: クラウドDBへのロックインを排除し、ローカルファイルシステム上のGitリポジトリを直接読み書きする。PWA（Progressive Web App）としてローカル起動・空間ブラウザ（XR）での利用にも対応する。
- **高レスポンス性能**: DSL編集からキャンバス再描画までのラウンドトリップを **500ms以内** に抑え、タイピング体験を阻害しない。
- **100%本家互換性**: DSLパーサーやルール検査エンジンは独自再実装せず、本家 `structurizr-dsl` ライブラリをコアに採用して互換性を保証する。

---

## 4. 基本システムアーキテクチャ

ローカル環境で完結する「Webフロントエンド（React/TS） ＋ ローカルブリッジサーバー（Java 21 + Node/TS）」のハイブリッド構成を採用する。

```text
┌──────────────────────────────────────────────────────────────────────────────┐
│ Frontend: Web / PWA Application (React 19, TypeScript, Vite)                 │
│  ┌──────────────────────┐  ┌───────────────────────┐  ┌───────────────────┐  │
│  │ Navigation & Docs    │  │ Studio Canvas         │  │ AI & Inspector    │  │
│  │ - Markdown + Live C4 │  │ - React Flow (xyflow) │  │ - ACP Chat Client │  │
│  │ - Monaco Editor/Diff │  │ - Custom Cloud Nodes  │  │ - Inspection List │  │
│  └──────────┬───────────┘  └──────────┬────────────┘  └─────────┬─────────┘  │
└─────────────┼─────────────────────────┼─────────────────────────┼────────────┘
              │               WebSocket (JSON-RPC 2.0)            │
              ▼                         ▼                         ▼
┌──────────────────────────────────────────────────────────────────────────────┐
│ Local Backend Bridge (localhost)                                             │
│  ┌────────────────────────────────────┐  ┌────────────────────────────────┐  │
│  │ Structurizr Engine Service (Java21)│  │ Workspace & Agent Hub (TS/Node)│  │
│  │ - structurizr-dsl Parser           │  │ - Git Repo File Watcher        │  │
│  │ - Model + Layout (.json) Merger    │  │ - ACP Bridge (agy acp / CLI)   │  │
│  │ - Inspection & Theme Resolver      │  │ - Structurizr MCP Server       │  │
│  └────────────────────────────────────┘  └────────────────────────────────┘  │
└──────────────────────────────────────────────────────────────────────────────┘
              │                                                   │
              ▼                                                   ▼
┌──────────────────────────────────────┐   ┌───────────────────────────────────┐
│ Local Git Repository                 │   │ External / Local AI Agents        │
│  ├── docs/architecture/              │   │  - Antigravity CLI (agy acp)      │
│  │    ├── workspace.dsl  (論理モデル)│   │  - Claude Code / Gemini CLI       │
│  │    └── workspace.json (座標データ)│   └───────────────────────────────────┘
│  ├── docs/specs/*.md     (設計書)    │
│  └── docs/adr/*.md       (意思決定)  │
└──────────────────────────────────────┘
```

### 4.1. コンポーネント別の設計詳細

- **Structurizr Engine Service（Java 21 / GraalVM Native Image対応）**
  - 本家 `structurizr-dsl` と `structurizr-inspection` を内包する常駐プロセス（または高速なローカルHTTP/Unixドメインソケットサーバー）。
  - フロントエンドから送られたDSL文字列をインメモリでパースし、ディスク上の `workspace.json` から既存の座標（`x`, `y`）およびエッジ制御点を抽出・マージして、React Flowがそのまま描画できるJSONグラフ構造へ変換して返す。
- **Workspace & Agent Hub（TypeScript / Node.js）**
  - **ファイル監視とGit連携**: リポジトリ内の `.dsl`, `.json`, `.md` の変更を監視し、外部エディタやAIエージェントがファイルを直接書き換えた場合も即座にWebフロントエンドへPush通知する。
  - **ACP / MCP ブリッジ**: フロントエンドのチャットUIからの指示を受け取り、ローカルの `agy acp` 等のエージェントプロセスへコンテキスト付きで中継する。同時に、エージェントが呼び出すための Structurizr MCP Server（`validate_dsl`, `inspect_model`, `get_view_context`）を提供する。
- **Frontend Canvas & Document Engine（React + React Flow + Monaco Editor）**
  - **React Flow カスタムノード群**:
    - `C4BoxNode`: C4標準の境界線・種別・技術スタックを表示。
    - `CloudResourceNode`: GCP/AWS/OCIのSVGアイコン、サービス名、インスタンス数（`x3`）を描画。
    - `DeploymentGroupNode`: VPC・サブネット・K8sクラスタ等の入れ子グループ（Parent-Childノード）を表現し、ドラッグ移動時に子要素も追従させる。
  - **Markdown ライブレンダラー（Unified / Remark / Rehype）**: Markdown内のカスタムコードブロックやディレクティブをReact Flowの読み取り専用ミニビューアコンポーネントに置換し、文書内で直接ズームイン・アウトやモード切替を可能にする。

---

## 5. データモデルとリポジトリ標準構成

Gitリポジトリ内には、ツール固有のロックインファイルを一切置かず、可読性の高い標準ファイルのみを配置する。

```text
repository-root/
├── src/                        # アプリケーション・IaCソースコード
└── docs/
    ├── architecture/
    │   ├── workspace.dsl       # [正] C4論理モデル・デプロイメント定義・テーマ指定
    │   ├── workspace.json      # [副] GUIで手動調整したノード座標・矢印Waypoint
    │   └── themes/             # 社内独自アイコン・カスタムテーマJSON（任意）
    ├── specs/
    │   ├── 01-overview.md      # システム概要（:::c4-view で図をライブ埋め込み）
    │   └── 02-infra-nw.md      # インフラ・NW設計書（Production-Detailビューを埋め込み）
    └── adr/
        ├── 0001-use-cloud-run.md
        └── 0002-async-event-bus.md
```

---

## 6. 開発フェーズとマイルストーン

リスクを最小化し、早期にドッグフーディング（自プロジェクトの設計管理への適用）を開始するため、以下の3段階で構築を進める。

1. **Phase 1: コアエンジン＆双方向ビューアMVP（目標：2〜3週間）**
   - Java 21（`structurizr-dsl`）によるDSLパース＆`workspace.json`座標マージAPIの実装。
   - React Flow ＋ Monaco Editor の2ペイン画面構築。ズームイン（階層遷移）とドラッグ座標の永続化を実現する。
2. **Phase 2: ドキュメント統合＆クラウドアイコン表現（目標：2〜3週間）**
   - 左ペインのドキュメントツリー（Markdown / ADR閲覧）と、Markdown内へのライブC4ビュー埋め込み機能の実装。
   - 公式テーマJSON（GCP/AWS等）の読み込み、C4モード／クラウドアイコンモードの切替、スナップ・整列ガイドの実装。
3. **Phase 3: AIエージェント（ACP / MCP）協調＆AST逆反映（目標：3〜4週間）**
   - Structurizr MCPサーバー（構文・Inspection検証ツール）の実装と `agy acp` 連携。
   - キャンバス選択範囲のコンテキスト送信、Unified Diff承認UI、GUIからの要素追加時のDSL自動追記（AST逆反映）の実装。
