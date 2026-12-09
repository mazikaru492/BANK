# BANK Java API

仮想銀行の学習用バックエンドです。JDK 17以上で動作し、他行振込を設定する場合は SQLite JDBC を使用します。フロントエンドはPC Bで配信し、APIはPC Aで起動します。

## PC Aで起動

**今回追加したJavaファイルを含め、リポジトリ全体をPC Aへ反映してください。** `BankServer.java`だけのコピーでは動きません。既存の`out`にあるクラスは旧版なので、必ず再コンパイルします。

配布ZIPを使う場合は、PC Aで旧APIのコンソールをCtrl+Cで停止し、ZIPを別のフォルダへ展開して `start.cmd` をダブルクリックします。初期設定のままなら環境変数の手入力は不要です。起動中はコンソールを開いたままにします。既存の保存データがある場合は先にバックアップし、同じ `BANK_DATA_DIR` を明示してください。旧仮実装の固定残高は取り込みません。

リポジトリで次を実行します。

```powershell
$env:BANK_ALLOWED_ORIGINS = "http://localhost:8000"
$env:BANK_DATA_DIR = Join-Path $PWD "data"
powershell -ExecutionPolicy Bypass -File .\run.ps1
```

他行振込用の SQLite を設定していない場合は、スクリプトを使わずに起動できます。

```powershell
$sources = Get-ChildItem -LiteralPath 'src/main/java/com/example/bank','zengin' -Filter '*.java' -File
javac --release 17 -encoding UTF-8 -d .build $sources.FullName
java -cp .build BankStartup
```

`run.ps1` はJava APIと `zengin` 内の全銀練習用通信をコンパイルして起動します。MavenやSpring Bootの導入は不要です。

## 他行振込（全銀電文 21）

1. PC Aの `BANK_DATA_DIR/zengin`（既定は `backend/data/zengin`）に、授業用の `bankinfo.txt` を置きます。リポジトリから起動する場合は `新しいフォルダー/bankinfo.txt` も参照できます。
2. 添付の `bankdb.db` を銀行ごとにコピーし、4桁の銀行コードをファイル名にします。例えば `0001.db` と `0005.db` を用意すると、それぞれ独立した残高を持ちます。既存の銀行別DBは上書きせず、バックアップは送金元の `state.json` と銀行別DBをまとめて取ります。
3. `start.cmd` または `run.ps1` で起動します。初回は Maven Central から SQLite JDBC を取得します。銀行一覧とDBの両方に登録されたローカル銀行が、画面の振込先案内に表示されます。

中継と受信先はループバックの空きポートで動きます。銀行コードと名称は `bankinfo.txt` を使います。振込先の支店・口座番号は `Account_info` で照合し、`Account_balance` と受信記録を一緒に更新します。添付DBには口座名義の列がないため、他行の名義照合には対応していません。

「振込結果を確定できません」と表示された場合は、同じ内容で再実行します。受信済みの振込は受信記録から応答を返し、再入金を防ぎます。ブラウザーの通信自体が途切れた場合は、先に取引明細で完了済みか確認してください。

## PC Bで起動

フロントエンド側のリポジトリで次を実行し、ブラウザで http://localhost:8000 を開きます。

```powershell
$env:BANK_BACKEND_URL = "https://bank-api.example.test:8080"
npm start
```

ブラウザ → PC Bの `/api/bank` → PC AのJava APIの順に通信します。Node.jsはPC Bのファイル配信とAPI転送だけに使います。ブラウザのCookieは同じOriginで扱い、Java側が認証・取引・保存を担当します。

同じPCでは既定の `http://127.0.0.1:8080` を利用できます。別PCでは、PC AのLANアドレスを `BANK_BIND_ADDRESS` に指定し、そのアドレスまたは名前をSANに含む証明書を用意します。PC AのWindowsファイアウォールで、Java APIのポートはPC BのIPからだけ接続を許可してください。

PC Aにキーストアとパスワードを設定し、PC A・PC Bに同じ `BANK_JAVA_SERVICE_TOKEN` を設定します。PC Bの `BANK_BACKEND_URL` は証明書の名前に合うHTTPS URLに変更してください。社内CAなどの証明書を使う場合は、Node.js起動前にPC Bの `NODE_EXTRA_CA_CERTS` をCAのPEMに設定します。Vercel経由の場合はPC Bの `.env.gateway.local` にもJavaのURLとサービス用トークンを設定し、中継プロセスにCA設定を引き継ぎます。公開中継用の `BANK_GATEWAY_TOKEN` には別の値を使用します。

初回は未ログインです。画面の「新規登録」から作成してください。銀行コード`0000`、支店コード`001`、ランダムな7桁の口座番号を発行し、残高0円で開始します。登録時に自動ログインします。既定の口座・暗証番号・実データの取り込みはありません。

## 設定

| 変数 | 初期値・意味 |
|---|---|
| BANK_PORT | `8080` |
| BANK_BIND_ADDRESS | 既定は `127.0.0.1`。別PCから接続する場合はPC Aの専用LANアドレス |
| BANK_TLS_KEYSTORE | PKCS#12キーストアのパス。LAN受け付け時に必須 |
| BANK_TLS_PASSWORD | キーストアと秘密鍵のパスワード |
| BANK_JAVA_SERVICE_TOKEN | JavaとPC Bで共有する256ビット以上のBase64URL値。LAN受け付け時に必須 |
| BANK_ALLOWED_ORIGINS | `http://localhost:8000`。PC Bのブラウザで開くOriginをカンマ区切りで指定。末尾`/`、`*`、`null`は禁止 |
| BANK_DATA_DIR | `data`。作業ディレクトリからの相対パス、または絶対パス |
| BANK_ZENGIN_BANK_INFO | 省略可。練習用の `bankinfo.txt` を別の場所から読む場合に指定 |
| BANK_COOKIE_SECURE | `false`。HTTPS構成では`true`にし、CookieにSecureを付与 |

フロントエンドのポートやURLを変えた場合は、許可Originも変えてJavaを再起動してください。ブラウザを`file://`で開く方式には対応しません。CORSは認証の代わりにはなりません。

実際の認証情報を扱う場合はPC間を含めHTTPSを用意してください。このサーバーはHTTPを提供するため、HTTPS終端には別途リバースプロキシ等が必要です。保存先は公開フォルダや共有フォルダを避け、OS側でアクセスを制限してください。4桁PINの学習用仕様であり、実銀行の運用水準を保証するものではありません。

## 実装済みAPI

共通URLは `/api/bank?action=操作名`。POSTはJSON本文と許可されたOriginが必要です。認証は`bank_session` Cookieを使い、利用者指定のaccountIdは信用しません。

| メソッド | 操作 | 内容 |
|---|---|---|
| GET | session | 未ログインは`account: null`、認証済みは自分の口座情報 |
| POST | register / login / logout / delete-account | 登録・認証・ログアウト・PINと確認付き退会 |
| POST | balance / deposit / withdraw / transfer | PIN付き照会・出金・振込、学習用入金。振込は送受双方を同時更新 |
| GET | history | 自分の直近20件の取引履歴 |
| GET / POST | settings | 東京日付の日次出金上限・使用額・残額。変更時はPIN確認 |
| GET / POST | statements / card-entry | 自分のカード利用記録。記録は残高を変更しない |
| GET | stocks | 100銘柄の架空市場、保有株、注文、旧保有分。成立した指値注文を約定 |
| POST | stock-order / stock-cancel | 成行・指値、1株/100株単位、予算指定、取消。注文時はPIN確認 |
| GET / POST | investment / invest-buy / invest-sell | 旧インデックスの参照・売買との互換API |

株式手数料は金額の0.05%切上げ（最低1円）。未約定買い注文は資金、売り注文は株数を拘束します。出金・振込・旧投資購入も拘束額を利用できません。営業日変更で注文は失効し、株式画面を開かなくても次の操作で拘束を解除します。市場・ニュースはすべて架空です。

## 認証・保存

- PINはランダムsalt付きPBKDF2-HMAC-SHA256、600,000反復で保存します。平文PINは保存しません。参考: [OWASP Password Storage](https://cheatsheetseries.owasp.org/cheatsheets/Password_Storage_Cheat_Sheet.html)。
- セッションはランダム256bit、8時間有効。保存するのはトークンのSHA-256ハッシュです。CookieはHttpOnly・SameSite=Strict・Path=/、Domainなし。ログアウト・退会で無効化し、同一口座の同時セッションは20件までです。
- 誤PINは口座単位10回/15分、接続元IPごと100回/15分で制限します。登録は接続元IPごと5回/15分。サービス間認証が成功した場合は中継が渡したIPを使います。制限はメモリ上で管理し、Java再起動でリセットされます。
- 金額は整数円、最大`9,007,199,254,740,991`。残高・取引・日次出金累計など、画面に返す値の上限を超える操作は保存前に拒否します。日次上限は東京の午前0時に切り替わります。
- `BANK_DATA_DIR/state.json`に口座・セッション・履歴・注文・市場を保存します。同じ保存先での同時起動は排他ロックで拒否します。
- JSONは口座ごとに改行・字下げして保存します。登録するたびに全口座を保持した状態で再保存し、ファイル末尾へ別のJSONを追記する方式ではありません。以前の1行形式も読み込め、次の保存から整形されます。編集ソフトで開いたままの場合は、最新のファイルを再読み込みしてください。
- 操作はコピー上で検証し、ファイルの強制同期と原子的置換に成功してからメモリへ反映します。保存失敗時は残高も履歴も変更しません。原子的置換非対応のファイルシステムでは保存を拒否します。ディレクトリの強制同期やハードウェアの停電耐性までは保証しません。
- 破損したJSONや不正な残高・認証情報・注文を検出した場合、データを初期化せず起動を拒否します。復旧前にJavaを停止してデータを保全し、確認済みバックアップから復元してください。定期バックアップは別途運用が必要です。
- 保存後に通信が切れた場合、操作済みか不明になることがあります。POSTの自動再送は行いません。残高・履歴を確認してから再操作してください。永続的な冪等性キーによる重複排除は未対応です。

JSONファイル方式は単一プロセス・学習用途向けです。複数サーバーや大きなデータ量を扱う際は、DBトランザクションへ置き換える必要があります。既存のMySQL/Supabaseデータは自動移行しません。

## テスト

```powershell
powershell -ExecutionPolicy Bypass -File .\test.ps1
```

専用の一時フォルダとローカルの空きポートで実行し、実口座データを使いません。厳密JSON・保存失敗・同時更新・認証と失効・入出金と振込・日付切替・株式・CORS・HTTP入力検証を含みます。
