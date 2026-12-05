# 韓国語ヘルパー（translation-keyboard）

どのアプリでも、日本語を選んで「韓国語に訳す」を押すと、韓国語の訳文と単語ごとの解説が出るAndroidアプリ。Galaxy Z Fold 8 での韓国語学習用。

**費用は0円**で動く構成にしている。

| 役割 | 使うもの | 費用 |
|---|---|---|
| すぐ出る翻訳・訳し戻し | Google ML Kit（スマホの中で動く） | 無料・オフライン可 |
| 丁寧さを指定した訳文・単語解説 | Cloudflare Workers AI（`worker/`） | 無料枠（1日10,000 Neurons）。超えたらその日は翻訳だけ表示 |
| APKのビルド | GitHub Actions | 無料 |

## 画面でできること

- 해요体／합니다体／반말 の切り替え
- 単語ごとの「読み（カタカナ）・意味・品詞・原形・メモ」
- 訳し戻し（韓国語→日本語）で意味のずれをチェック
- AIとML Kitの訳が違うときは並べて表示
- 「置き換え」で入力欄の日本語を韓国語に差し替え
- 訳した文の履歴（端末の中だけ）

## セットアップ

### 1. Worker（単語解説API）をCloudflareにつなぐ

1. Cloudflareダッシュボード → Workers & Pages → 作成 → 「Gitリポジトリをインポート」で `mako-jpg/translation-keyboard` を選ぶ
2. **Worker名** を `ko-helper-api`、**ルートディレクトリ** を `worker` にする（Worker名は `wrangler.jsonc` の `name` と同じにする必要がある。ビルド・デプロイコマンドは初期値のままでOK）
3. デプロイ後、Worker の「設定 → 変数とシークレット」で **Secret** `APP_TOKEN` を追加（好きな合言葉。長めのランダムな文字列がおすすめ）
4. Worker のURL（`https://ko-helper-api.○○.workers.dev`）を控える

以降は `worker/` を変更して push すると自動でデプロイされる。

### 2. アプリを入れる

1. `main` に push されると GitHub Actions が APK を作って、Releases の「latest」に `ko-helper.apk` を置く
2. スマホで GitHub の Releases → latest → `ko-helper.apk` をダウンロードしてインストール（「提供元不明のアプリ」の許可が必要）
3. アプリを開いて、Worker のURLと合言葉を保存
4. 「翻訳データをダウンロード」を押しておく（Wi-Fi推奨・60MBほど）

## 使い方

1. LINEなどの入力欄に日本語を打つ
2. 長押しで選択 → メニューの「韓国語に訳す」（見当たらなければ「︙」の中）
3. 解説を見て、よければ「置き換え」

## メモ

- 解説に使うモデルは `worker/wrangler.jsonc` の `MODEL` で差し替えられる
- AIの部分はあとから有料API（Claude Haiku など）に切り替えられるように、Worker側だけで完結させている
- APKは固定のデバッグ鍵（`app/debug.keystore`）で署名している。個人用に手元で入れる前提で、毎回同じ鍵なので上書きインストールできる
