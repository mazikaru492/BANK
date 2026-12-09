# BANK 銀行シミュレーター

仮想銀行のWebフロントエンドです。現在はPC Bの配信サーバーから、PC AのJava APIへリクエストを転送します。以前のNode.js・DB実装もリポジトリ内に残っています。

## VercelからPC Aへ接続

公開先は https://bank-nu-eight.vercel.app です。Vercelの`BANK_API_MODE=java`で、サーバー側の`/api/bank`をHTTPS中継へ転送します。Cookieはブラウザと同じOriginで扱い、Secureを付与します。ブラウザへ中継用トークンは渡しません。

```text
ブラウザ → Vercel /api/bank → ngrok HTTPS
         → PC Bの認証付き中継 → PC AのJava → PC AのJSON
```

PC AではJava APIを起動し、PC Bでは`start-vercel-gateway.cmd`を実行してください。中継は127.0.0.1:18090だけで待ち受け、256ビットのトークンを検証します。別端末のJava APIへ接続する場合は、[バックエンドの起動手順](BANK-起動セット/backend/README.md)に従ってHTTPSとサービス間認証を設定し、Java APIのポートはPC Bだけが接続できるようにします。

PC Bの`.env.gateway.local`には中継トークンと接続設定があります。Git・Vercelの配布物には含めません。削除・共有しないでください。同じトークンをVercelの暗号化環境変数`BANK_GATEWAY_TOKEN`へ設定し、`BANK_BACKEND_URL`にはHTTPSトンネルURLを設定します。Vercelの環境変数は本番用に設定し、変更時は再デプロイします。接続失敗時に以前のDBへ切り替える動作はありません。

Java APIとPC Bの中継には、公開中継用とは別の `BANK_JAVA_SERVICE_TOKEN` を設定してください。同じ端末でJavaと中継を動かす場合も必要です。

**利用中はPC A・PC Bの両方を起動したままにしてください。** PC Bを終了した後は、再度中継を起動します。ngrok無料プランの利用上限を超えると接続できません。URLが変更された場合もVercelの接続先更新が必要です。中継をPC Aへ移すには、PC Aでのトンネル設定が別途必要です。

公開経由の試行制限はVercelで取得した接続元IPごとに適用されます。新規登録はIPごとに5回/15分、誤PINはIPごとに100回/15分、口座ごとに10回/15分です。

## Javaバックエンドと別端末で起動

PC Aでは、このリポジトリの[バックエンド起動手順](BANK-起動セット/backend/README.md)に沿ってJava APIを起動します。

PC B: Node.js 22以上で次を実行します。フロントエンドの配信とAPIの転送にNode.jsを使います。業務処理はPC AのJavaで実行します。

```powershell
$env:BANK_BACKEND_URL = "https://bank-api.example.test:8080"
# BANK_JAVA_SERVICE_TOKEN と、必要に応じて NODE_EXTRA_CA_CERTS を設定してから起動
npm start
```

PC Bのブラウザで http://localhost:8000 を開きます。接続先はPC Aの証明書に登録された名前に置き換えてください。同じPCで動かす場合の既定値は`http://127.0.0.1:8080`です。

```text
ブラウザ → PC B http://localhost:8000/api/bank
         → PC A HTTPS /api/bank
```

ブラウザのfetchは相対URLと `credentials: "include"` を使います。PC BのサーバーはCookie・Origin・JSON本文をJavaへ転送し、JavaのSet-Cookieをブラウザへ返します。接続失敗は502を返します。PC Bの `/api/bank` は旧Node.js APIではなくJavaに接続します。

Java側の `BANK_ALLOWED_ORIGINS` は、ブラウザで開くURLのOrigin（初期値 `http://localhost:8000`）と一致させます。PC Bのポートを変えた場合はJava側の設定も変えて再起動してください。HTMLを `file://` で開いたり、別の静的サーバーで配信した場合、この転送は利用できません。

Javaでセッションを実装する場合、Cookieは `Domain` を付けず、`Path=/; HttpOnly; SameSite=Strict` を指定します。HTTPS配信では `Secure` も指定します。別IPへ直接fetchする構成は、CORSを設定してもHTTP上のクロスサイトCookie制限を解消できないため、この配信サーバー経由の構成を使います。参考: [MDN CORS](https://developer.mozilla.org/en-US/docs/Web/HTTP/Guides/CORS)、[Set-Cookie](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Set-Cookie)。

Java API側に新規登録、PIN認証、8時間のセッション、退会、入出金・振込・履歴、出金上限、カード利用記録、株式の売買・注文取消、ファイルへの永続保存を実装しました。PC Aへは追加ファイルを含むバックエンドリポジトリ全体を反映し、必ず再コンパイルしてください。初回は「新規登録」で練習用口座を作成します。残高は0円で開始し、固定口座への自動ログインは行いません。MySQL/Supabaseの旧データは自動移行しません。

通信設定のテスト: `node --test test/java-proxy.test.mjs`。フロントエンドの静的ファイルを公開する場合も `/api/bank` をJavaへ転送するサーバー設定が必要です。`dist` の配置だけではAPIへ接続しません。

## 全銀TCPサンプルで銀行を指定して送信

銀行サイトから他行振込を試す場合は、[BANK-起動セットの起動手順](BANK-起動セット/起動手順.txt) に従って、銀行別の SQLite を用意してください。サイトの「振込」から全銀電文（21）を送り、指定口座の練習用残高を更新します。全銀中継と練習用受信先はバックエンドと一緒に起動します。

`ZenginSystemServer.java` は振込明細の4桁の金融機関コードを読み、`新しいフォルダー/bankinfo.txt` に登録されたホストとポートへ電文を転送します。JDK 11以上を使い、リポジトリのルートでコンパイルします。

```powershell
New-Item -ItemType Directory -Force .artifacts/zengin-routing | Out-Null
javac -encoding UTF-8 -d .artifacts/zengin-routing ZenginSystemServer.java '新しいフォルダー/Message.java' '新しいフォルダー/ReadBankInfo.java' '新しいフォルダー/ZenginReplyServer.java' '新しいフォルダー/ZenginSending.java'
```

PowerShellを分けて起動します。中継はリポジトリのルートで実行します。

```powershell
java -cp .artifacts/zengin-routing ZenginSystemServer
```

受信サーバー用のPowerShellでは、それぞれ `新しいフォルダー` に移動してから、試験用の受信先を起動します。

```powershell
Set-Location '新しいフォルダー'
java -cp ../.artifacts/zengin-routing ZenginReplyServer 0001
# もう一つのPowerShellでも同じフォルダーに移動して起動
java -cp ../.artifacts/zengin-routing ZenginReplyServer 0005
```

送信用のPowerShellでも `新しいフォルダー` に移動します。引数は送金元、振込先の順です。例では `0009` から `0001` と `0005` へ別々に送ります。

```powershell
Set-Location '新しいフォルダー'
java -cp ../.artifacts/zengin-routing ZenginSending 0009 0001
java -cp ../.artifacts/zengin-routing ZenginSending 0009 0005
```

応答のバイト数が表示されれば往復成功です。同じPCで受信先を追加する場合は、`bankinfo.txt` で中継の `5020` と重複しない個別のポートを指定し、変更後にサーバーを再起動します。複数の銀行宛ての明細は銀行ごとに別の電文で送信します。

以前の `11/ZenginClient.java` と `11/ZenginServer.java` で固定転送を試す場合は、それらをコンパイルし、中継を `ZenginSystemServer 5020 localhost 5021`、受信側を `ZenginServer 5021` で起動します。

`11/` と `new/` のサーバーは授業用の単体動作確認向けです。通常の起動は `BANK-起動セット/backend/run.ps1` を使います。このスクリプトは稼働用ソースを直接指定し、実験用サーバーや Spring のコントローラースタブをビルド対象に含めません。

この手順はサンプル電文の送受信用です。Web画面の操作には上記のJava HTTP APIを使います。

以下は旧Node.js・DB構成の参考情報です。現在の `npm start` はJavaへの転送用であり、以下のDB APIは呼び出しません。

## 旧Node.js構成のDBセットアップ（参考）

Node.js 22以上とMySQL 8を使います。`npm ci`を実行し、`.env.example`を`.env`にコピーしてMySQLの接続情報を入力してください。

```powershell
npm run db:import -- "C:\Users\yukij\BANK 1.sql"
npm start
```

http://localhost:8000 を開き、SQLの`kouza_master`にある銀行コード4桁、支店コード3桁、口座番号7桁、暗証番号4桁でログインします。先頭の0も入力してください。

## Supabaseに移行

Supabaseに専用プロジェクトを作成し、Connect → Direct → Transaction poolerのURIをコピーします。`.env.supabase.example`を`.env.supabase.local`にコピーし、`DATABASE_URL`にパスワードを含むURIを設定してください。パスワードに記号を含む場合はpercent-encodeが必要です。

```powershell
npm run db:supabase -- "C:\Users\yukij\BANK 1.sql"
```

MySQLのダンプを解析し、PostgreSQLの専用`bank`スキーマへ顧客・口座・取引を一括移行します。既存のデータは上書きしません。Data APIは不要です。テーブルにはRLSを設定し、ブラウザから直接アクセスせずサーバーのAPIで認証します。

## Vercelで公開

GitHubの`mazikaru492/BANK`を接続し、本番ブランチを`main`に設定します。FrameworkはOther、Install Commandは`npm ci`、Build Commandは`npm run build`、Output Directoryは`dist`です。`vercel.json`にも同じ設定と東京リージョンを指定しています。

VercelのProduction環境に、Supabaseの接続URIを`DATABASE_URL`というSecret変数として保存してください。`DATABASE_SCHEMA`は省略すると`bank`です。Supabase公式の公開CA証明書を同梱し、TLS証明書を検証します。証明書を更新する場合は`DATABASE_CA_CERT`で上書きできます。Previewに本番DBの接続情報を設定せず、変更したら再デプロイします。このPCのMySQLの接続情報はVercelで使えません。

接続設定がない場合はデモモード（暗証番号9314、初期残高0円）になります。DB接続が設定済みで接続に失敗した場合はエラーを表示します。

## 新規登録・ログイン

ヘッダーの「ログイン」の横にある「新規登録」から、お名前・フリガナ・4桁の暗証番号と確認用の番号を入力して、練習用の口座を作成できます。銀行コード`0000`・支店コード`001`・7桁の口座番号を自動発行し、残高は0円で開始します。登録直後にログインし、口座情報を表示します。入金・投資などはその口座の残高で行います。

DBモードでは顧客・口座・PINハッシュ・セッションを同じトランザクションで保存します。新規・既存口座ともに、ランダムsalt付きscryptハッシュでPINを照合します。既存口座も現在の暗証番号で再ログインできます。既存DBを使う場合は、Node APIの更新前に下記のDB更新コマンドを実行してください。

デモモードでは登録口座をこのブラウザに保存します。ログイン画面で口座を選び、その口座の暗証番号を入力します。PINはPBKDF2ハッシュで保存し、残高・保有株・明細・背景は口座別に保存します。以前からのデモ口座（9314）とそのデータも保持します。Web Locks対応ブラウザでは別タブの同時登録を直列化します。

## 投資・引き出し上限・背景・カード明細

上部メニューまたはお取引タブから「投資」「カード明細」「設定」を開けます。

- **日本株100社・27分野**: 日本の実在企業100社の事業・強み・リスクを比較し、架空価格で投資を練習できます。企業一覧を8社ずつのカードで表示し、企業名・証券コード・事業・英語名・かな・ブランドで検索できます。分野の絞り込み、企業名/証券コード/価格/値上がり率の並べ替え、買付可能/保有企業だけの表示にも対応しています。

「金額を指定して購入」では、入力した予算と買付可能額の範囲内で、手数料込みで買える整数株を1株から購入します。使用額は口座残高から差し引き、未使用の予算は口座に残ります。「株数を指定」では100株単位や指値も選べます。保有一覧の「売却へ」から売り注文を出すと、売却代金から手数料を引いた額が残高に戻り、利益・損失を確定します。値上がり後の売却で残高は増え、値下がりや手数料で減る場合もあります。

業種別の値動き、架空ニュース、ローソク足・10本移動平均・出来高、5段の気配板、基準価格に応じた値幅制限、取得原価・評価損益・実現損益・総資産を表示します。未約定注文は資金/株数を拘束し、取消・翌練習日の失効で解除します。通常の出金・振込でも拘束額を利用できません。旧MANABI インデックスの保有分は残し、全口売却できます。旧30社の市場データには70社の価格を追加し、既存の価格履歴・保有株・注文・残高を維持します。

株価・初期価格・板・出来高・ニュースはすべて架空です。約3秒を練習1分として、画面表示中の更新で進めます。実際の相場・営業日・証券会社とは連携しません。1円刻み・全量約定・即時残高反映の簡易モデルで、税、配当、信用取引、部分約定、受渡日は再現しません。練習手数料は約定代金の0.05%（切り上げ、最低1円）。企業説明は公式情報を参照した学習用の解釈です（各社へのリンク付き、2026年10月14日確認）。売買単位と値幅制限は[JPX売買制度](https://www.jpx.co.jp/equities/trading/index.html)を参照しています。

新規の株式保存テーブルは `npm run db:upgrade` で追加してください（既存の口座・取引・旧インデックス保有分は保持します）。デモではブラウザ、DBモードでは共有市場と口座別保有・注文をDBに保存します。

- **引き出し上限**: 「設定」で暗証番号を入力して1日の合計上限を保存します。日本時間0時からの出金だけが対象で、設定前の当日出金も含みます。0円で出金停止、空欄で上限なし。振込・投資には適用しません。DBモードでは口座行のロック中に上限をチェックするため、同時出金でも超過しません。
- **背景**: 桜・森・海の実写写真を選ぶと、その場で適用・保存されます。写真はアプリに同梱しています。標準・自由な色・PNG/JPEG/WebP画像（2MBまで）も選び、プレビューを確認して適用できます。このブラウザに口座ごとに保存します。保存容量が不足した場合はエラーを表示し、現在の背景を保ちます。
- **カード明細**: バーチャル／リアルカードと月を選び、サンプル明細・手入力の利用記録を表示します。それぞれの合計を分けて表示し、サンプルは非表示にもできます。手入力の記録は保存されます。カード会社の実請求・決済・口座引き落としは行いません。

デモモードでは残高・保有数量・当日の出金額・上限・手入力明細をブラウザに保存し、再読み込みや再ログイン後も復元します。DBモードではこれらを口座ごとにDBに保存します（背景のみブラウザ保存）。

DB更新コマンドは追加テーブルを作成し、旧口座のPINをハッシュ化して旧PIN列を削除します。先頭の0を含め、ログイン時の暗証番号や残高・取引履歴はそのままです。既存DBでは、書き込みを止めてバックアップを取り、DB更新後に新しいAPIを起動してください。

```powershell
# このPCのMySQL
npm run db:upgrade
# Supabase
node --env-file=.env.supabase.local scripts/upgrade-db.mjs
```

新規のSQLインポートでは、PINのハッシュ化と追加テーブルの作成を自動で行います。SupabaseではRLSを有効化し、ブラウザは認証済みAPIを使います。

## 動作と設定

口座名義・残高はDBから読み込みます。入金・出金・振込は口座行をロックし、残高と取引履歴を同じトランザクションで更新します。振込は送金先も更新し、失敗したらすべて取り消します。履歴は直近20件を表示し、ログイン状態はDBに保存した8時間有効のセッションで管理します。レシートは取引日時と口座情報を反映します。

内部振込・出金で応答が途切れた場合は、同じタブで同じ内容を再送すると最初のレシートが返ります。APIを直接呼ぶ場合は、最初の送信と再送で同じ `requestId`（UUID v4）を使います。新しい取引には別の番号を使います。

| 変数 | 用途 |
| --- | --- |
| DATABASE_URL | SupabaseのTransaction pooler URI。指定時はMySQLより優先 |
| DATABASE_SCHEMA | PostgreSQLのスキーマ。既定値bank |
| DATABASE_CA_CERT | TLS検証に使うPEM証明書 |
| DB_HOST / DB_PORT | ローカルMySQLのホストとポート（既定3306） |
| DB_NAME / DB_USER / DB_PASSWORD | ローカルMySQLのDB名・ユーザー・パスワード |
| DB_SSL | 外部MySQLでTLSを使う場合true |
| PORT | ローカルWebサーバーのポート（既定8000） |

取引コードは0=初期残高、1=入金、2=出金、3=振込、4=振込入金、5=投資購入、6=投資売却です。`torihiki_table.bank_id`は口座の`account_id`を参照します。金額は1円単位の非負整数で、JavaScriptで正確に表現できる範囲を検証します。

`.env`、`.env.supabase.local`、SQLの実データ、ログイン案内`.local-login.txt`はGitにもデプロイにも含めません。`supabase/schema.sql`にはテーブル定義だけを保存しています。

## 検証

```powershell
npm test
npm run build
# Supabaseへの接続情報が設定済みの場合
node --env-file=.env.supabase.local --test
```

DBテストはランダムな専用DB（MySQL）または専用スキーマ（PostgreSQL）に架空の口座を作り、ログイン・入力検証・同時更新・振込・ロールバック・ログアウトを確認して専用領域だけ削除します。MySQLのテストユーザーにはテストDBの作成権限が必要です。DB未設定時はDBテストをスキップします。

主要ファイルは`index.html`（画面）、`assets/stock-companies.mjs`（企業100社のデータ）、`assets/stocks.mjs`（株式練習エンジン）、`api/bank.mjs`（API）、`lib/bank.mjs`（取引処理）、`lib/db.mjs`（DB接続）、`scripts/serve.mjs`（ローカル起動）です。Java Swing版の`SimpleBankSystem.java`は別プログラムです。

参考: [Supabaseのサーバーレス接続](https://supabase.com/docs/guides/database/connecting-to-postgres/serverless-drivers)、[Vercel Node.js Functions](https://vercel.com/docs/functions/runtimes/node-js)
