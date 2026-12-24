# Design Document

> requirements.md のフェーズ 1(OpenAI・DeepMind・Anthropic の巡回 + GPT・Gemini・Claude の即通知)を対象とする。AI ダイジェストと取得失敗の警告は対象外。

## 全体像

```
feeds.toml (category = "ai", interval-minutes = 5 | 10)
  → FastFetchScheduler(1 分ごとに起動し、間隔が来たフィードだけ巡回)
      → FeedParser ─┬ RomeFeedParser(OpenAI・DeepMind)
                    └ HtmlListFeedParser(Anthropic)
  → Kafka(rss.items)
       ├─ sink  → DB                                     ← 無変更
       ├─ live  → SSE                                    ← 配信済み guid の除外を追加
       └─ alert → AlertConsumer(新規の consumer group)
                    → SendAiAlertUseCase
                        ├ AiAlertPolicy(即通知するかの判定)
                        ├ PostedGuidStore(notify_posted 共有)
                        ├ DigestMessageStore(フィードバック回収用。共有)
                        └ AiAlertPublisher → AiDiscordWebhookClient → DiscordPoster
```

## 主要な設計判断

### 1. 即通知ルール(`AiAlertPolicy`)

純 Kotlin の domain。次の**すべて**を満たす item を通知する。

1. `category == "ai"`
2. `publishedAt` があり、現在から 48 時間以内
3. URL のパスに除外文字列(既定 `/customer-stories/`)を含まない
4. タイトルが対象語(既定 `GPT` / `Gemini` / `Claude` / `Introducing`)のいずれかに一致する

対象語の境界は既存の `KeywordExtractor` と同じく「直前・直後が英数字でない」とする。これで `GPT-6.3` や `GPT‑6.2`(U+2011 の改行しないハイフン。OpenAI が実際に使っている)には一致し、`ChatGPT` には一致しない。

2026-12-22〜23 に取得した実際の記事に当てはめた結果:

| 記事 | 判定 | 理由 |
|---|---|---|
| Introducing GPT‑6.2 Cyber and cyber-critical models in Daybreak | 通知 | GPT |
| Pushing the frontier of natural conversations with Gemini Live 1 … | 通知 | Gemini |
| Introducing Claude Opus 5.6 and Claude Sonnet 5.6 | 通知 | Claude |
| Introducing OpenAI Voyager | 通知 | Introducing |
| Hebbia gets the right answer in 40% fewer steps with GPT-6.3 | 送らない | 導入事例の URL |
| How we built Intelligent UI in ChatGPT | 送らない | `ChatGPT` は対象外 |
| Meet Skydive | 送らない | 対象語なし。**製品発表でも漏れる例** |

12/14〜12/21 の OpenAI と Anthropic の記事では、それぞれ 4 件が該当する。DeepMind は直近 5 件中 3 件。合わせて 1 日 1〜2 件の見込みで、多すぎない。`Meet Skydive` のような漏れは受け入れ、フェーズ 3 のダイジェストで拾う。

### 2. Anthropic はページの一覧を正とし、`/news/` に限定しない

`HtmlListFeedParser` は一覧ページの記事リンクから URL・タイトル・日付を取り出す。

- **URL を `/news/` で絞ってはいけない**。「Introducing Claude Opus 5.6 and Claude Sonnet 5.6」のリンク先は `/claude-opus-5-6-and-sonnet-5-6`、「Introducing Claude Conjectures」は `/conjectures` で、最も通知したい発表ほど外れる
- 同じ理由で `sitemap.xml` の `/news/` を見る方式は採らない。`lastmod` は更新日時なので、古い記事の修正と新着も区別できない
- 記事かどうかは「見出しを含むリンクと日付が、同じカードにそろっている」ことで判定する。実際のページでは日付がリンクの外(`<time>`)にあるため、リンクから外側へたどり、別の記事のリンクが混ざる手前までを 1 枚のカードとみなす。クラス名は改修で変わりやすいので依存しない
- 日付(`Dec 21, 2026` 形式)は UTC の 0 時として扱う。解釈できなければ `null` とし、即通知の対象から外れる
- 抽出が 0 件なら例外を投げる(サイト改修の検知。既存の巡回と同じくログに残してスキップする)
- guid は記事 URL

一覧は JavaScript なしの HTML に含まれている(2026-12-24 に確認。30 件を抽出できた)。

`FeedParser` の振り分けは、`feeds.toml` の `type = "rss" | "html"`(省略時 `rss`)で行う(`FeedParserRouter`)。

### 3. 短い間隔の巡回は別スケジューラにする

```toml
[[feeds]]
name = "OpenAI News"
url = "https://openai.com/news/rss.xml"
category = "ai"
interval-minutes = 5

[[feeds]]
name = "Anthropic News"
url = "https://www.anthropic.com/news"
category = "ai"
type = "html"
interval-minutes = 10
```

- `interval-minutes` があるフィードは新設の `FastFetchScheduler`、ないフィードは既存の `FetchScheduler`(15 分)が担当する。既存側は対象の絞り込み以外、挙動を変えない
- 分ける理由は、既存の巡回が全フィードを直列に処理しており、応答の遅いサイトが 1 つあると後続が待たされるため
- 次回の巡回時刻はメモリに持つ。再起動直後に全件巡回しても害はない
- 429 / 403 を受けたフィードは間隔を 2 倍ずつ、最大 2 時間まで延ばし、成功したら戻す。`Retry-After` のほうが長ければそちらに従う
- `spring.task.scheduling.pool.size` を 3 → 4 にする

### 4. 条件付き GET では、304 のとき前回の結果を再利用する

`ETag` / `Last-Modified` と、前回のパース結果をフィード単位でメモリに持つ。304 なら前回の結果をそのまま返し、呼び出し側は**いつもどおり全件を publish する**。

何も返さない実装のほうが単純だが、次の 2 つの再送が失われるため採らない。

- `KafkaItemPublisher` の送信失敗は、次周期の再 publish で補う前提になっている
- Discord への投稿失敗も、次周期に同じ item が流れてくることで再試行できる

トラフィックを減らす効果は変わらず、再 publish の量も `max-entry-age-days` で絞られる。相手が `ETag` 等を返さなければ、毎回全文を取得する。

2026-12-24 の実測:

| 情報源 | `ETag` / `Last-Modified` | 1 回の転送量(gzip) |
|---|---|---|
| OpenAI | どちらもなし。毎回全文を取得する | 約 154 KB(非圧縮なら約 919 KB) |
| DeepMind | `ETag` あり。304 を返す | 約 16 KB |
| Anthropic | どちらもなし。毎回全文を取得する | 約 62 KB(非圧縮なら約 350 KB) |

- gzip を要求すれば OpenAI でも 1 日 約 44 MB に収まるため、5 分間隔のままとする
- DeepMind は要求しなくても gzip で返すため、展開は必須
- **OpenAI は CDN のキャッシュを返している**(`Age` が 30 分を超えていた)。5 分間隔で取得しても、キャッシュが更新されるまでの遅れは縮められない

ただし、副作用として Web のリアルタイム表示への対策が要る。`live` は届いた item をすべて SSE に流し、画面側も重複を除かずに最新 20 件を並べる。5 分ごとに AI 記事が全件流れると、表示が AI 記事で埋まってしまう。そこで `SseBroadcaster` に、**配信済み guid を直近 5,000 件までメモリに保持し、既に流したものは送らない**処理を加える。既存フィードが 15 分ごとに再表示される現状の挙動も、これで解消する。ただし除外だけでは、画面を開いた直後や再接続の後に、次の新着まで何も表示されない。そこで直近 20 件(画面に並ぶ件数)を覚えておき、接続時にまとめて送る。画面側は表示済みの guid を飛ばす。

### 5. `alert` は `latest` から読み、投稿済みは共有テーブルで見る

- コンテナファクトリは `liveKafkaListenerContainerFactory` を共用する(1 件ずつ・`latest`)。groupId は `alert`
- 判定(設計判断 1)を先に行い、通ったものだけ `PostedGuidStore.postedGuids(Instant.EPOCH)` を照会する
- 投稿できたら `markPosted` する。カテゴリが排他なので、既存ダイジェストとは干渉しない(spec `cncf-digest` の設計判断 5 と同じ)
- 初回起動時は、過去 48 時間以内の該当記事が届く(数件の見込み)。動作確認を兼ねるものとして許容する
- 投稿後・`markPosted` 前に落ちると同じ記事が 2 度届き得る。取りこぼすよりよいので許容する。`markPosted` だけが失敗した場合は、その guid をメモリに覚えておき、投稿を繰り返さずに記録だけを再試行する

### 6. 投稿

- `DiscordPoster.postArticles` は最後に必ず導線を送るため、`ctaEmbed` を `null` 許容にして、`null` なら送らないようにする
- embed は author に情報源の名前(例 `⚡ OpenAI News`)、title に記事名、url にリンク。要約とサムネイルは付けない
- 投稿に失敗しても例外は投げず、ログに残して次周期の再配信に任せる

### 7. トグル

- `@ConditionalOnAiNotifyEnabled`(`rss-watch.notify.ai.discord-webhook-url`)を新設し、`AlertConsumer` / `SendAiAlertUseCase` / `AiDiscordWebhookClient` に付ける
- `AnyNotifyEnabledCondition` に AI 用の条件を加え、AI のみの構成でも共有部品が登録されるようにする
- Webhook 未設定でも収集と蓄積は行う(CNCF と同じ)

## 新規・変更ファイル一覧

**新規(main)**
- `fetch/infrastructure/HtmlListFeedParser.kt` / `FeedParserRouter.kt`(`type` による振り分け)
- `fetch/infrastructure/ConditionalFeedClient.kt`(条件付き GET と前回結果の保持)
- `fetch/domain/FetchBackoff.kt`(次回巡回時刻と、失敗時に間隔を延ばす計算)/ `FeedThrottledException.kt`(429・403)
- `fetch/presentation/FastFetchScheduler.kt`
- `notify/ConditionalOnAiNotifyEnabled.kt`
- `notify/domain/AiAlertPolicy.kt` / `AiAlertPublisher.kt`
- `notify/application/SendAiAlertUseCase.kt` / `AiAlertProperties.kt`
- `live/application/RecentGuids.kt`
- `notify/infrastructure/AiDiscordWebhookClient.kt`
- `notify/presentation/AlertConsumer.kt`

**変更**
- `shared/contract/ItemCategory.kt`(`AI("ai")`)
- `fetch/domain/FeedDefinition.kt` / `fetch/infrastructure/FeedConfigLoader.kt`(`type`・`interval-minutes`)
- `fetch/infrastructure/RomeFeedParser.kt` / `fetch/application/FetchFeedsUseCase.kt`
- `notify/infrastructure/DiscordPoster.kt`(導線を省略可能に)
- `notify/ConditionalOnAnyNotifyEnabled.kt`
- `live/application/SseBroadcaster.kt`(配信済み guid の除外)
- `application.yml` / `feeds.toml` / `docs/notify.md`

**Flyway マイグレーション: なし**

## 設定

| キー | 意味 | デフォルト |
|---|---|---|
| `RSS_WATCH_NOTIFY_AI_DISCORD_WEBHOOK_URL` | AI 用 Webhook URL。設定時のみ有効 | (未設定) |
| `rss-watch.notify.ai.alert-keywords` | 即通知の対象語 | `[GPT, Gemini, Claude, Introducing]` |
| `rss-watch.notify.ai.exclude-url-parts` | 即通知から除外する URL の部分文字列 | `[/customer-stories/]` |
| `rss-watch.notify.ai.max-age-hours` | 公開からこの時間を過ぎたら即通知しない | `48` |

## Testing Strategy

- `AiAlertPolicyTest`: 設計判断 1 の表を、そのまま表駆動テストにする。48 時間の境界と `publishedAt = null` も含める
- `HtmlListFeedParserTest`: 実ページを保存した HTML で検証する。`/news/` 以外のリンクを拾えること、0 件で例外になることを含める
- `ConditionalFeedClientTest`: 200 → 304 で前回の結果が返ること、`ETag` のない応答では毎回取得することを、ローカルの HTTP サーバーで検証する
- `FetchBackoffTest`: 延長・上限・復帰・`Retry-After`
- `SseBroadcasterTest`: 同じ guid は 1 度しか配信しないこと、保持件数を超えたら古い guid から忘れること
- `AlertConsumer`: EmbeddedKafka で、同じ item が 2 回流れても投稿が 1 回であること、投稿失敗後の再配信で投稿されることを検証する
- `NotifyFeatureToggleTest`: 「AI のみ」の構成を追加する
