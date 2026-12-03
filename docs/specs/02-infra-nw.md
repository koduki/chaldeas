# 02. インフラ・ネットワーク・セキュリティ設計書

本仕様書では、Chaldeas のデプロイメント構成（VPC・サブネット・インスタンス数）と、ローカルブリッジサーバーのセキュリティ境界を定義します。

## 本番クラウド＆ネットワークトポロジ（Rich Cloud Mode）

以下の埋め込みビューは `theme="cloud"` を既定としており、リージョン／VPC／サブネットの入れ子グループ、クラウドアイコン、およびインスタンス数バッジ（`×3`, `×2`）を描画します。

:::c4-view{key="Production-Detail" theme="cloud"}

---

## ネットワーク境界とローカルセキュリティ（D2）

```d2
direction: right

browser: Browser / PWA (localhost) {
  shape: page
}

guard: LocalSecurityGuard {
  shape: diamond
  label: "Host / Origin /\nX-Chaldeas-Token"
}

server: ":server (127.0.0.1:4173)" {
  rest: HTTP REST API
  ws: WebSocket JSON-RPC
}

confined: ":host-adapters\nConfinedFileBridge" {
  root: "Repo Root Confinement\n(toRealPath check)"
}

browser -> guard: "HTTP + WS"
guard -> server: "Verified local origin"
server -> confined: "docs/ & workspace/*"
```

## セキュリティコントロール一覧

| 境界 | 対策 | 目的 |
| :--- | :--- | :--- |
| バインドアドレス | `127.0.0.1` 既定 | 外部ネットワークからの直接到達を防止 |
| HTTP / WS ハンドシェイク | `Host` + `Origin` + `Sec-Fetch-Site` 検証 | DNS Rebinding および Cross-Site WebSocket Hijacking 防止 |
| API 認証 | セッションごとの `X-Chaldeas-Token`（定数時間比較） | 悪意あるタブからの CSRF 実行防止 |
| ファイルシステム | `ConfinedFileBridge.resolveConfined` / `DocsBridge` | リポジトリ外・`docs/` 外へのパストラバーサル / symlink 脱出防止 |
