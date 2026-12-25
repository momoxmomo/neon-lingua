# 開発者向け:ビルド方法とコードの構成

YouTube(ライブ放送を含む)の英語音声を端末内で音声認識(Vosk)して日本語に翻訳し、
サイバーパンク風の字幕で表示するAndroidアプリです。Android 10以降で動きます。

- 音声認識:Vosk(端末内・無料)。任意で、1文ごとにPCの whisper.cpp サーバー(ポート8910、`/inference`)で認識し直す。1秒以内に返らなければ Vosk のまま
  - 例:`whisper-server -m ggml-large-v3-turbo-q5_0.bin --host 0.0.0.0 --port 8910 -l auto -nt -sns -nf -bs 1 -bo 1`
- 翻訳:まず ML Kit(端末内・無料)で訳し、続いて ローカルLLM(LM Studio)→ Gemini → DeepL の順に、より自然な口語訳へ差し替えます
  (どちらのAPIも設定画面でオン/オフできます。両方オフのときは ML Kit の訳だけを使います)
- 表示:原文が半角カタカナのノイズを経て訳文に変わる「解読」演出。新しい行が上に来ます

## 使い方
1. アプリを開いて、次のどちらかを押す
   - 「FLOAT」(他のアプリに字幕をつける):YouTubeアプリの上に字幕ウィンドウを重ねて表示する
   - 「TUBE」(アプリ内でYouTubeをみる):上にYouTube、下に字幕を並べた1画面で使う
2. 求められた権限(他のアプリの上に重ねて表示・マイク・通知・画面共有)を許可する
3. YouTubeで動画やライブを再生すると、字幕が表示される
4. 字幕の下にある操作バーで、文字サイズ(A− / A＋)、設定(CONFIG)、最小化(MINI)、終了(END)ができる
   - 下の「つまみ」をドラッグすると高さ、右下の角をドラッグすると幅と高さを変えられる
   - 2本の指でつまむと小さく、広げると大きくなる
   - キーボードが出ている間は、重ならないように上へよける
   - 最小化した字幕は、「字幕 タップで開く」の札をタップすると元に戻る

翻訳モデル(約30MB)は初回だけダウンロードするので、そのときはネット接続が必要です。

## 設定(CONFIG)
- 表示:テーマ(ノーマル / サイ◯ーパンク風 / ペ◯ルソナ４風)、文字サイズ、字幕ウィンドウの高さ
- 翻訳:Gemini と DeepL それぞれの「使う/使わない」とAPIキー
  (キーは最初は空欄。入力欄の下のリンクから無料で取得できる。入力したキーはアプリを更新しても残る)
- 文字の色:訳文か原文をプルダウンで選んでから、色をタップする(ほかの色はテーマで決まる)

## 公開用APKの作り方(リリース版)
1. Android Studio の Build > Select Build Variant… で、app を「release」にする
2. Build > Generate App Bundles or APKs > Generate APKs
3. デスクトップに `NeonLingua-v(バージョン).apk` ができる(公開用の署名鍵で署名済み)
4. 確認用に戻すときは、Build Variant を「debug」に戻す(デスクトップの `LiveTranslator.apk` になる)

更新版を出すときは、app/build.gradle.kts の versionCode を1つ増やし、versionName を変える。
署名鍵は `signing` フォルダにある。これをなくすと更新版を出せないので、必ず別の場所にもバックアップする。

## ほかの端末へのインストール
APKをスマホにコピーしてインストールする。
「他のアプリの上に重ねて表示」が許可できないときは、アプリ情報の右上「⋮」から「制限付き設定を許可」を選ぶ。

## ビルド方法(Android Studio)
1. 初回だけ、このフォルダで get-model.ps1(Windows)または get-model.sh(Linux)を実行し、音声認識モデルを配置する
2. Android Studioでこのフォルダを開く
3. メニューの Build > Generate App Bundles or APKs > Generate APKs
4. できたAPKは自動でデスクトップに `LiveTranslator.apk` としてコピーされる
5. USBでつないだ端末に直接入れるときは、実行ボタン(▶)を押す

GitHub Actions(.github/workflows/build.yml)でも自動ビルドできます。

## ファイルの役割(app/src/main/java/com/example/livetranslator)
| ファイル | 役割 |
|---|---|
| MainActivity.kt | 最初の画面(FLOAT・TUBE・CONFIG・END) |
| SettingsActivity.kt | 設定画面 |
| PlayerActivity.kt | アプリ内YouTubeモード(上にYouTube、下に字幕) |
| CaptionService.kt | 音声の取り込み・音声認識・翻訳・字幕ウィンドウの表示 |
| CyberDecode.kt | 原文が訳文に変わる「解読」演出 |
| NoiseView.kt | 変換中の行に重ねる走査線ノイズ |
| CyberUi.kt | 各画面で共通のボタン・スライダー・プルダウンなど |
| Theme.kt | テーマと字幕の色 |
| Pop.kt | ペ◯ルソナ４風テーマの絵(背景・札・タイル・角文字) |
| WhisperClient.kt | PCの whisper.cpp での再認識 |
| Prefs.kt | 設定の保存場所と項目名 |
| GeminiClient.kt / DeepLClient.kt | 各翻訳APIの呼び出し |
| LocalLlmClient.kt | 同じLANのPC(LM Studio)での翻訳 |
| TranslatePrompt.kt | Gemini とローカルLLMで共通の指示文 |

## 注意
APIキーはアプリ内(端末)にだけ保存され、ソースコードやAPKには含まれません。
アプリを上書き更新すると入力済みの設定は引き継がれますが、アンインストールすると消えます。
上書き更新するには、前と同じPC(同じ署名)でビルドしたAPKを使ってください。
