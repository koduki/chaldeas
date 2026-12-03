# Phase 2 詳細設計書：Living Documentation ポータル・ライブ図埋め込み・Rich Cloud 表現

Phase 2 では、Phase 1 で構築した単一 JVM バックエンド（JDK 25 + NGJ v0.3）および Studio キャンバスを基盤に、**設計ドキュメント（Markdown）・意思決定ログ（ADR）・アーキテクチャ図（C4 / Rich Cloud / Mermaid / D2）をシームレスに統合する Living Documentation 環境**を実装した。

---

## 1. Portal / Reader Mode と統合ナビゲーションツリー

### 1.1. 統合カタログ構築（`DocsBridge` + `DocsEngine.ngj`）
- **境界アダプタ（[DocsBridge.java](file:///home/antigravity/koduki/chaldeas/host-adapters/src/main/java/chaldeas/adapters/DocsBridge.java)）**:
  - `docs/` 配下の `**/*.md` のみを探索・読み書きし、パストラバーサル（`..`・絶対パス・`docs/` 外）は `SecurityException`（HTTP 403）として遮断する。
- **純粋ドメインエンジン（[DocsEngine.ngj](file:///home/antigravity/koduki/chaldeas/core/src/main/ngj/chaldeas/core/docs/DocsEngine.ngj)）**:
  - カテゴリ分類（`spec` / `adr` / `overview`）、見出し抽出、ADR メタデータ（Status / Date / Supersedes / Superseded By / Related Views / Related Elements）のパースを実施。
  - `:::c4-view{key="..." theme="..."}` ディレクティブを抽出し、ドキュメント ↔ ビュー（`viewLinks`）およびドキュメント ↔ モデル要素（`elementLinks`）の双方向リンクを構築。
- **統合ツリー UI（[NavigationTree.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/NavigationTree.tsx)）**:
  - `Architecture Views` / `Design Docs` / `Decision Log (ADR)` を折りたたみ可能な単一ナビゲーションツリーに統合し、ADR ステータス（`Accepted` / `Proposed` / `Superseded`）バッジを表示。

---

## 2. ライブ C4 埋め込み・マルチダイアグラム＆ADR 双方向リンク

- **Markdown AST プラグイン（[remarkC4Embed.ts](file:///home/antigravity/koduki/chaldeas/web/src/markdown/remarkC4Embed.ts)）**:
  - `:::c4-view{key="Production-Detail" theme="cloud"}` やフェンス記法（`:::c4-view{...}\n:::`）を Remark 段落 AST 上で安全に `<c4-view-embed>` へ変換し、後続の Markdown ブロックを巻き込まない。
- **独立ズーム状態付きライブ埋め込み（[LiveC4Embed.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/LiveC4Embed.tsx)）**:
  - 独立した `<ReactFlowProvider>` とパンくず状態を持ち、設計書内でダブルクリックによるドリルダウン、`Strict C4 ⇔ Rich Cloud` 切替、`Open in Studio ↗` 遷移が可能。
- **Mermaid & D2 WASM レンダリング（[MermaidBlock.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/MermaidBlock.tsx), [D2Block.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/D2Block.tsx)）**:
  - ` ```mermaid ` は `mermaid` 12.x（strict モード + ライトテーマ）で、` ```d2 ` は `@terrastruct/d2` WebAssembly ワーカーの遅延ロードでインライン SVG 描画。
- **ADR ライフサイクルバナー＆ノードバッジ（[MarkdownLiveViewer.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/MarkdownLiveViewer.tsx), [C4Node.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/C4Node.tsx)）**:
  - ADR 先頭にステータス・置換関係・関連ビュー/要素リンクを表示。キャンバス上の要素カードにも紐づく ADR 件数バッジ（`ADR (N)`）を表示し、ワンクリックで該当 ADR へジャンプ可能。

---

## 3. Structurizr Theme JSON と Strict C4 ⇔ Rich Cloud 切替

- **オフライン耐性テーマ解決（[ThemeCacheResolver.java](file:///home/antigravity/koduki/chaldeas/host-adapters/src/main/java/chaldeas/adapters/ThemeCacheResolver.java)）**:
  - DSL 内のローカルテーマパス（`themes/cloud-icons.json` 等）の解決に加え、外部 `http(s)://` テーマ JSON の SHA-256 ローカルキャッシュ（`.chaldeas-cache/themes/`）を提供し、オフライン時はキャッシュへフォールバック。
- **スタイル継承＆ネスト階層正規化（[StructurizrBridge.java](file:///home/antigravity/koduki/chaldeas/host-adapters/src/main/java/chaldeas/adapters/StructurizrBridge.java), [LayoutEngine.ngj](file:///home/antigravity/koduki/chaldeas/core/src/main/ngj/chaldeas/core/layout/LayoutEngine.ngj)）**:
  - `ContainerInstance` / `SoftwareSystemInstance` は元要素のタグ・説明・アイコン・配色の継承に対応。
  - `LayoutEngine.ngj` で親グループが常に子ノードより前に並ぶトポロジカル順序付け、ボトムアップのグループ矩形計算、および React Flow 用の親相対座標変換を実装。
- **Rich Cloud ノード描画（[CloudResourceNode.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/CloudResourceNode.tsx), [DeploymentGroupNode.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/DeploymentGroupNode.tsx), [cloudIcons.tsx](file:///home/antigravity/koduki/chaldeas/web/src/icons/cloudIcons.tsx)）**:
  - `Strict C4` モードと `Rich Cloud` モードをワンクリックで切替可能。`Rich Cloud` ではテーマ JSON の Base64 SVG アイコンまたは組込フォールバック SVG、インスタンス数バッジ（`×N`）、Region / VPC / Subnet 破線グループを表示。

---

## 4. 双方向 Studio の操作性強化

- **スマート整列ガイド（[AlignmentGuides.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/AlignmentGuides.tsx)）**:
  - ドラッグ中に他ノードの左端・中央・右端／上端・中央・下端との `6px` 以内の一致を検出し、ガイド線描画とドロップ時スナップを実行。
- **編集可能な矢印 Waypoint（[EditableWaypointEdge.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/EditableWaypointEdge.tsx)）**:
  - 選択したエッジ上で中間点 `+` クリックによる折れ点追加、ドラッグ移動、ダブルクリック削除を行い、`workspace.json` のみに永続化（`workspace.dsl` への副作用なし）。
- **クライアントサイド Dagre 自動整列 & 複数選択（[StudioCanvas.tsx](file:///home/antigravity/koduki/chaldeas/web/src/components/StudioCanvas.tsx)）**:
  - コンパウンドグラフ対応の `Auto Tidy` ボタンでグループ包含関係を保ったまま瞬時に整列。`Shift + Drag / Click` で複数ノード同時移動もサポート。
- **Markdown ライブ編集＆ファイル監視通知（[WorkspaceFileWatcher.java](file:///home/antigravity/koduki/chaldeas/server/src/main/java/chaldeas/server/WorkspaceFileWatcher.java)）**:
  - `docs/` 配下を再帰監視（`.chaldeas-cache/` 除外）し、外部エディタや AI による `.md` / `.dsl` / `.json` 更新を WebSocket JSON-RPC Push 通知。Studio 内では Monaco による Markdown 編集＋リアルタイムプレビューにも対応。
