# Phase 1 詳細設計書：コアエンジン＆双方向ビューア MVP

## 1. スコープと完了条件（Definition of Done）

Phase 1 で実現する機能と検証基準：

1. **Gradle マルチモジュール + NGJ `v0.3` ビルド基盤**
   - `:host-adapters`（Java 25）→ `:core`（NGJ `v0.3`, `dev.ngj`, `target = "java25"`）→ `:server`（Java 25 / Javalin）の単一 JVM ビルドが通ること。
   - `web/`（React 19 + TS + Vite）がビルドでき、`:server` から配信できること。
2. **Structurizr DSL パース＆`workspace.json` 座標マージ API**
   - `workspace.dsl` を本家 `structurizr-dsl` でインメモリパースし、既存の `workspace.json` に保存された要素座標 (`x`, `y`) および関係線 Waypoint (`vertices`) を維持して React Flow 向けグラフ JSON を返す。
   - GUI からのドラッグ配置変更時は `workspace.json` のみを更新し、`workspace.dsl` を一切書き換えない。
   - `structurizr-inspection` の検査結果をレスポンスに含める。
3. **2ペイン Studio UI（Monaco Editor ＋ React Flow Canvas）**
   - DSL 編集から 300ms デバウンスで `dsl/preview` を実行し、500ms 以内にキャンバスを差分更新（構文エラー時は直前の正常グラフを維持しエラー箇所を明示）。
   - ノードのダブルクリックで下位ビュー（例：`SystemContext` → `Containers` → `CoreComponents`）へズームインでき、パンくずリストで上位ビューへズームアウトできる。
   - ノードドラッグ終了時に `layout/save` で座標を `workspace.json` へ永続化し、ページリロード後も配置が保持される。
   - 自動整列リセット（`layout/reset`）で手動座標をクリアして再配置できる。
4. **ファイル監視と `localhost` セキュリティ**
   - `WatchService` が `docs/architecture/` 配下の外部変更を検知し、WebSocket 経由で `workspace/changed` 通知を Push する。
   - `127.0.0.1` バインド、`Origin` 検証、セッション CSRF トークン検証、およびリポジトリルート外へのパストラバーサル拒否を備える。

---

## 2. モジュール責務と境界設計

```text
:server (Java 25 / Javalin)
  ├── ChaldeasServer         : HTTP/WS ルーティング、Origin/トークン検証、静的アセット配信
  ├── WorkspaceFileWatcher   : docs/architecture/ 監視 -> WS ブロードキャスト
  └── JsonRpcDispatcher      : JSON-RPC 2.0 エンベロープ解釈 -> :core 呼び出し

:core (NGJ v0.3, --target=java25)
  ├── chaldeas.core.model    : @derive(JsonCodec) 値型 DTO 群
  ├── chaldeas.core.layout   : 純粋関数 (effects()) — 座標マージ・階層パンくず解決・自動配置・ビューフィルタ
  ├── chaldeas.core.bridge   : @java_adapter extern fn 宣言 (FsRead / FsWrite / Clock)
  └── chaldeas.core.service  : ユースケース関数群 (loadWorkspace / previewDsl / saveDsl / saveLayout / resetLayout)

:host-adapters (Java 25)
  ├── StructurizrBridge      : structurizr-dsl / client / inspection 呼び出しと DTO JSON 変換
  └── ConfinedFileBridge     : リポジトリルート閉じ込め付き UTF-8 ファイル読み書き・時刻取得
```

### 境界データ契約（`:host-adapters` ⇔ `:core`）

- NGJ の `@java_adapter` 境界はプリミティブ・`String`・`Option`・`Result<..., AdapterError>` に限定されるため、構造化データは `@derive(JsonCodec)` 準拠の正規化 JSON 文字列で受け渡す。
- Structurizr 本家 `workspace.json` の読み書きは `:host-adapters` 内の `WorkspaceUtils`（`structurizr-client`）が担当し、本家 100% 互換性を保証する。

---

## 3. WebSocket / HTTP JSON-RPC 2.0 プロトコル（Phase 1）

### クライアント → サーバー（Request）

| method | params | result | 説明 |
| :--- | :--- | :--- | :--- |
| `workspace/load` | `{ "viewKey"?: string }` | `WorkspaceLoadResponse` (`dsl`, `state`) | ディスク上の `workspace.dsl` + `workspace.json` を読み込み |
| `dsl/preview` | `{ "dsl": string, "viewKey"?: string }` | `WorkspaceState` | 未保存 DSL をインメモリパースし座標マージ済みグラフを返却 |
| `dsl/save` | `{ "dsl": string, "viewKey"?: string }` | `WorkspaceState` | `workspace.dsl` を保存して再パース結果を返却 |
| `layout/save` | `{ "viewKey": string, "nodes": [{id, x, y}], "edges": [{id, vertices}] }` | `LayoutSaveResult` | `workspace.json` のみに手動座標・Waypoint を永続化 |
| `layout/reset` | `{ "viewKey": string }` | `WorkspaceState` | 指定ビューの手動座標をリセットして再計算結果を返却 |

### サーバー → クライアント（Notification）

| method | params | 説明 |
| :--- | :--- | :--- |
| `workspace/changed` | `{ "file": "workspace.dsl" \| "workspace.json", "timestamp": number }` | 外部エディタや AI エージェントによるファイル更新を通知 |

---

## 4. 座標マージ・階層解決アルゴリズム（NGJ `effects()` 純粋コア）

1. **既存座標の優先**: `workspace.json` から引き継がれた `hasManualPos == true` のノードは `(x, y)` をそのまま維持する。
2. **新規ノード／未配置ビューのフォールバック配置**: 未配置ノードは C4 種別ごとにレイヤー分類（`Person` → 上段、`SoftwareSystem` / `Container` / `Component` → 中段、`External` / `Database` → 下段）し、既存ノードと重ならない位置に決定論的グリッド配置する。
3. **階層ズーム＆パンくずリスト**:
   - 各要素について「その要素をスコープとする下位ビュー（例：`SoftwareSystem` → `ContainerView`、`Container` → `ComponentView`）」が存在する場合に `drilldownViewKey` を付与する。
   - `parentViewKey` をルートまで辿り、`List.reverse()` でパンくず配列（例：`SystemContext` → `Containers` → `CoreComponents`）を生成する。
