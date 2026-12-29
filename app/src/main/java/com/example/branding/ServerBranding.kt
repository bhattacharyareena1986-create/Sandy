package com.example.branding

/**
 * Single source of truth for Smart Gateway server branding across the Android client.
 * Matches `SERVER_BRAND_NAME`, `SERVER_SERVICE_NAME`, and `SERVER_VERSION` in `cloudflare-smart-gateway/src/providers.ts`.
 */
object ServerBranding {
    const val SERVER_BRAND_NAME: String = "Apex AI"
    const val SERVER_TAGLINE: String = "Hybrid Neural Cloud"
    const val SERVER_SERVICE_NAME: String = "apex-ai-smart-gateway"
    const val SERVER_VERSION: String = "2.0.0"
    const val CONNECTED_NOTICE: String = "Connected to $SERVER_BRAND_NAME — All Engines Ready"
}
