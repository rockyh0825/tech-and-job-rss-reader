package dev.rockyh.rsswatch.fetch.domain

import java.time.Duration

/**
 * 配信元が巡回を拒んだ(429 / 403)ことを表す。通常の失敗と違い、間隔を延ばして相手の負荷を減らす必要がある。
 *
 * @param retryAfter 配信元が指定した待機時間。指定がない・読み取れない場合は null
 */
class FeedThrottledException(statusCode: Int, val retryAfter: Duration?) :
    RuntimeException("配信元に巡回を拒否されました: HTTP $statusCode (Retry-After: ${retryAfter ?: "なし"})")
