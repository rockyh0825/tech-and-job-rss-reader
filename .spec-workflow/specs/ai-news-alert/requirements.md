# Requirements Document

> ステータス: フェーズ 1 を実装済み(2026-12-25)。フェーズ 2 以降は未着手。

## Introduction

AI 関連の公式発表を、発表からなるべく早く Discord へ通知する。既存ダイジェスト(毎朝 8:00 / 8:10)は 1 日 1 回のため、話題のニュースを知るのが最大で丸 1 日遅れる。

ただしすべてを即時に流すと通知が多すぎて見なくなる。そこで**重要なものだけ即通知し、残りは 1 日 1 回の AI ダイジェストにまとめる**。

| 種類 | 巡回間隔 | 届け方 |
|---|---|---|
| 公式発表(RSS あり) | 5 分 | 条件に合えば即通知、それ以外はダイジェスト |
| 公式発表(RSS なし。一覧ページの差分) | 10 分 | 同上 |
| 既存の tech / jobs / cncf フィード | 15 分(変更なし) | 既存どおり |

## Alignment with Product Vision

- product.md「技術トレンドの把握を日常のワークフローにする」の延長
- 既存のイベント駆動構成を活かす。`rss.items` を読む **3 つ目の consumer group(`alert`)** を足す。sink には手を入れず、live は重複配信の除外だけを加える
- CNCF ダイジェスト(spec `cncf-digest`)と同じく、専用カテゴリ・専用チャンネル・独立トグルとする

## 対象の情報源

2026-12-23 時点の調査結果。

| 情報源 | 取得方法 | URL | 確認状況 |
|---|---|---|---|
| OpenAI | RSS | `https://openai.com/news/rss.xml` | フィードの中身を確認済み |
| Google DeepMind | RSS | `https://deepmind.google/blog/rss.xml` | フィードの中身を確認済み |
| Anthropic | 一覧ページの差分 | `https://www.anthropic.com/news` | 一覧に記事名と日付あり。RSS なし。robots.txt に巡回の禁止・間隔指定なし |
| Mistral | RSS(後から追加) | `https://mistral.ai/news/rss` | 第三者の一覧で確認。中身は未確認 |
| Hugging Face | RSS(後から追加) | `https://huggingface.co/blog/feed.xml` | 第三者の一覧で確認。中身は未確認 |
| Meta AI | 見送り | `https://ai.meta.com/blog/` | RSS なし |

**最優先は GPT・Gemini・Claude の発表**。それぞれの一次情報である OpenAI・DeepMind・Anthropic の 3 つで始める。Claude の発表は Anthropic のページにしか出ないため、ページ差分方式も最初のフェーズに含める。

有志がスクレイピングで RSS 化したフィード([Olshansk/rss-feeds](https://github.com/Olshansk/rss-feeds) 等)は、生成が 1 時間ごとで即時性に欠けるため使わない。同リポジトリでも更新停止中のフィードが 3 つあり、ページ差分方式は壊れる前提で運用する。

## Requirements

### Requirement 1: AI フィードの収集

**User Story:** As a ユーザー, I want AI 各社の公式発表が短い間隔で収集されること, so that 発表をすぐに知れる

#### Acceptance Criteria

1. `ItemCategory` に `AI("ai")` を追加し、`feeds.toml` に `category = "ai"` のフィードを登録できること
2. `feeds.toml` のフィードごとに巡回間隔を指定できること。未指定なら従来どおり 15 分とする
3. AI フィードの巡回は、既存フィードの巡回や応答遅延に待たされないこと(現状は全フィードを 1 スレッドで直列に巡回している)
4. RSS のない情報源は、一覧ページから記事の URL・タイトル・日付を抽出する `FeedParser` 実装で扱い、以降は既存と同じ経路(Kafka → sink → DB)に流すこと。guid は記事 URL とする

### Requirement 2: 相手サイトへの配慮

**User Story:** As a 開発者, I want 短い間隔でも相手に負荷をかけないこと, so that ブロックされずに運用を続けられる

#### Acceptance Criteria

1. 相手が対応していれば条件付き GET(`ETag` / `Last-Modified`)を使い、304 のときは本文を取得しないこと
2. IF 429 または 403 が返った THEN そのフィードの巡回間隔を段階的に延ばし、成功したら元に戻すこと。`Retry-After` があれば従う
3. 既存の User-Agent(リポジトリ URL 入り)を引き続き名乗ること

> OpenAI のフィードは約 90 万文字あり、毎回全文を取ると 5 分間隔で 1 日 250 MB 前後になる。`ETag` に対応しているかは未確認なので、実装前に確かめる。非対応なら間隔を延ばすことも検討する。

### Requirement 3: 即時通知

**User Story:** As a ユーザー, I want 重要な発表だけがすぐ Discord に届くこと, so that 通知に埋もれずに速報を受け取れる

#### Acceptance Criteria

1. WHEN `alert` consumer が `category = "ai"` の item を受け取った THEN 即通知ルールに合うものを AI 用チャンネルへ 1 件ずつ投稿すること
2. 即通知ルールは次のとおりとし、語彙と除外パスは設定で変更できること
   - タイトルに **`GPT`・`Gemini`・`Claude`**、または `Introducing` を含む(単語境界を見る。`ChatGPT` は `GPT` に一致させない)
   - ただし URL が導入事例(`/customer-stories/`)のものは除外し、ダイジェストに回す
3. 新着かどうかは**公開日時ではなく guid**(`notify_posted` に無いこと)で判定すること
4. 公開から 48 時間(設定可能)を過ぎた item と、公開日時が不明な item は即通知しないこと(初回起動時やフィード追加時に過去記事が一斉に通知されるのを防ぐ)
5. 即通知はタイトルとリンクだけで送り、AI 要約を待たないこと。サイト導線の投稿も付けない
6. 時間帯による抑制はしないこと。夜間に鳴らすかどうかは Discord や端末側の設定に任せる

> 公開日時を新着判定に使わないのは、OpenAI のフィードに 0 時ちょうどの記事があるなど、実際の公開時刻とは限らないため。48 時間という幅も、日付しか持たない情報源のずれを吸収する意図がある。

### Requirement 4: AI ダイジェスト

**User Story:** As a ユーザー, I want 即通知されなかった AI 記事が 1 日 1 回まとまって届くこと, so that 取りこぼしなく流し読みできる

#### Acceptance Criteria

1. 毎日夜(既定 21:00、cron 設定可能)に、`notify_posted` に無い `category = "ai"` の記事を、AI 要約付きで投稿すること
2. 1 回の件数上限・要約・サムネイル・失敗時の扱いは CNCF ダイジェストに準じること
3. 即通知の投稿に失敗した記事は通知済みにせず、ダイジェストで必ず拾えること(即通知の安全網)

### Requirement 5: 取得が壊れたことに気づける

**User Story:** As a 開発者, I want 取得の失敗が通知されること, so that 静かに止まったまま放置されない

#### Acceptance Criteria

1. IF 同じフィードの取得が連続 N 回(既定 6 回)失敗した THEN AI 用チャンネルに 1 度だけ警告を投稿し、復旧時にも 1 度投稿すること
2. ページ差分方式で抽出が 0 件だった場合は、「新着なし」ではなく**失敗**として扱うこと(サイト改修による破損を検知するため)
3. フィードごとの最終成功時刻と失敗回数をメトリクスとして公開すること

### Requirement 6: 独立したトグル

#### Acceptance Criteria

1. IF `rss-watch.notify.ai.discord-webhook-url` が未設定 THEN `alert` consumer と AI ダイジェストの Bean は登録されず、アプリは通常起動すること
2. AI 用 Webhook のみ設定した構成でも起動すること(`ConditionalOnAnyNotifyEnabled` の条件に AI 側を加える)
3. AI の記事は、既存ダイジェストと `/api/report` の集計に混ざらないこと

## 設計上の注意点

design.md を書くときに必ず扱うこと。

- **条件付き GET と再送の両立**: 現状は毎サイクル同じ記事を再 publish しており、`KafkaItemPublisher` は送信失敗を「次周期で再度拾える」前提で握りつぶしている。304 のときに何も publish しないとこの前提が崩れるため、**前回のパース結果を再利用して publish を続ける**(design.md 参照)
- **重複通知**: 同じ記事が巡回のたびに `alert` へ流れてくる。`notify_posted` の照会は毎回行う
- **consumer のオフセット**: `alert` は `live` と同じく `latest` で始め、初回起動時に topic の過去分を読まない
- **スケジューラのスレッド数**: `spring.task.scheduling.pool.size` は 3。AI の巡回と AI ダイジェストを足すぶん増やす

## 進め方

1. **フェーズ 1**: OpenAI・DeepMind(RSS)と Anthropic(ページ差分)の巡回 + GPT・Gemini・Claude の即通知([design.md](design.md))
2. **フェーズ 2**: 取得失敗の警告(要件 5)。それまではログでのみ確認できる
3. **フェーズ 3**: AI ダイジェスト(要件 4)。それまで、即通知されない記事は DB と Web のリアルタイム表示でのみ見られる
4. **フェーズ 4**: 通知量を見て、情報源の追加と即通知ルールの調整

## Success Metrics

- 公式フィードに載ってから 5 分前後、ページ差分方式では 10 分前後で通知が届く
- 即通知が 1 日数件に収まり、見なくならない
- 同じ記事が二度通知されない

発表からフィードに載るまでの遅れは配信元しだいで、こちらでは縮められない。`items.fetched_at`(最初に検知した時刻)と実際の発表時刻を数日比べて把握する。

## スコープ外

- **話題度の判定**(複数の情報源での言及数、Hacker News の点数の伸び)。運用して通知量を見てから別 spec で検討する。Hacker News は既存フィードが 150 ポイント以上に絞って収集済み
- **ML による推薦**。フィードバック収集(issue #72)のデータが貯まってから、issue #70 で扱う
- X などの SNS からの収集

## 未決事項

- [x] OpenAI・DeepMind のフィードが `ETag` / `Last-Modified` に対応しているか → DeepMind のみ `ETag` に対応(design.md 設計判断 4)
- [x] Anthropic の一覧ページを jsoup(JavaScript 実行なし)で取得しても、記事の一覧が HTML に含まれるか → 含まれる(design.md 設計判断 2)
- [ ] OpenAI のフィードは CDN のキャッシュで 30 分以上古いことがある。通知の遅れが問題になるなら、別の取得方法を検討する
