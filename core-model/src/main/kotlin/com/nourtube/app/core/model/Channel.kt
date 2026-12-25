package com.nourtube.app.core.model

/**
 * A channel's identity + header metadata.
 *
 * The last four fields are the NourTube 4 channel-page header (banner, subscriber count,
 * description, verified badge) — all defaulted so every pre-existing construction site keeps
 * compiling and keeps its old meaning: an empty banner/description means "not loaded / none",
 * and [subscriberCount] `-1` means "unknown" (the extractor's own convention), never zero.
 */
data class Channel(
    val id: String,
    val name: String,
    val avatarUrl: String,
    val bannerUrl: String = "",
    /** `-1` = unknown (not "zero subscribers"). */
    val subscriberCount: Long = -1L,
    val description: String = "",
    val isVerified: Boolean = false,
)
