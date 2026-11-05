package com.vkpdeveloper.ftw.links

import androidx.annotation.DrawableRes
import com.vkpdeveloper.ftw.R

/**
 * A site with a bundled monochrome icon (Simple Icons, CC0). Each domain also
 * matches its subdomains. A domain may carry a path prefix
 * ("docs.google.com/spreadsheets") when one host serves several products.
 */
data class LinkPlatform(
    val name: String,
    @DrawableRes val icon: Int,
    val domains: List<String>,
)

object LinkPlatforms {
    val all: List<LinkPlatform> = listOf(
        LinkPlatform("GitHub", R.drawable.ic_brand_github, listOf("github.com", "github.io", "githubusercontent.com")),
        LinkPlatform("GitLab", R.drawable.ic_brand_gitlab, listOf("gitlab.com")),
        LinkPlatform("Bitbucket", R.drawable.ic_brand_bitbucket, listOf("bitbucket.org")),
        LinkPlatform("YouTube", R.drawable.ic_brand_youtube, listOf("youtube.com", "youtu.be")),
        LinkPlatform("YouTube Music", R.drawable.ic_brand_youtubemusic, listOf("music.youtube.com")),
        LinkPlatform("X", R.drawable.ic_brand_x, listOf("x.com", "twitter.com")),
        LinkPlatform("Instagram", R.drawable.ic_brand_instagram, listOf("instagram.com", "instagr.am")),
        LinkPlatform("Threads", R.drawable.ic_brand_threads, listOf("threads.net", "threads.com")),
        LinkPlatform("Facebook", R.drawable.ic_brand_facebook, listOf("facebook.com", "fb.com", "fb.me")),
        LinkPlatform("Messenger", R.drawable.ic_brand_messenger, listOf("messenger.com", "m.me")),
        LinkPlatform("Reddit", R.drawable.ic_brand_reddit, listOf("reddit.com", "redd.it")),
        LinkPlatform("Notion", R.drawable.ic_brand_notion, listOf("notion.so", "notion.site", "notion.com")),
        LinkPlatform("Linear", R.drawable.ic_brand_linear, listOf("linear.app")),
        LinkPlatform("Figma", R.drawable.ic_brand_figma, listOf("figma.com")),
        LinkPlatform("Discord", R.drawable.ic_brand_discord, listOf("discord.com", "discord.gg", "discordapp.com")),
        LinkPlatform("Gmail", R.drawable.ic_brand_gmail, listOf("mail.google.com", "gmail.com")),
        LinkPlatform("Google Drive", R.drawable.ic_brand_googledrive, listOf("drive.google.com")),
        LinkPlatform("Google Docs", R.drawable.ic_brand_googledocs, listOf("docs.google.com", "docs.google.com/document")),
        LinkPlatform("Google Sheets", R.drawable.ic_brand_googlesheets, listOf("docs.google.com/spreadsheets", "sheets.google.com")),
        LinkPlatform("Google Slides", R.drawable.ic_brand_googleslides, listOf("docs.google.com/presentation", "slides.google.com")),
        LinkPlatform("Google Calendar", R.drawable.ic_brand_googlecalendar, listOf("calendar.google.com")),
        LinkPlatform("Google Maps", R.drawable.ic_brand_googlemaps, listOf("maps.google.com", "maps.app.goo.gl", "google.com/maps", "goo.gl/maps")),
        LinkPlatform("Google Meet", R.drawable.ic_brand_googlemeet, listOf("meet.google.com")),
        LinkPlatform("Google Photos", R.drawable.ic_brand_googlephotos, listOf("photos.google.com", "photos.app.goo.gl")),
        LinkPlatform("Google Keep", R.drawable.ic_brand_googlekeep, listOf("keep.google.com")),
        LinkPlatform("Gemini", R.drawable.ic_brand_googlegemini, listOf("gemini.google.com")),
        LinkPlatform("Google Translate", R.drawable.ic_brand_googletranslate, listOf("translate.google.com")),
        LinkPlatform("Google Play", R.drawable.ic_brand_googleplay, listOf("play.google.com")),
        LinkPlatform("Google", R.drawable.ic_brand_google, listOf("google.com")),
        LinkPlatform("Spotify", R.drawable.ic_brand_spotify, listOf("spotify.com", "spotify.link")),
        LinkPlatform("Netflix", R.drawable.ic_brand_netflix, listOf("netflix.com")),
        LinkPlatform("WhatsApp", R.drawable.ic_brand_whatsapp, listOf("whatsapp.com", "wa.me")),
        LinkPlatform("Telegram", R.drawable.ic_brand_telegram, listOf("telegram.org", "t.me", "telegram.me")),
        LinkPlatform("Signal", R.drawable.ic_brand_signal, listOf("signal.org", "signal.me")),
        LinkPlatform("Medium", R.drawable.ic_brand_medium, listOf("medium.com")),
        LinkPlatform("Substack", R.drawable.ic_brand_substack, listOf("substack.com")),
        LinkPlatform("Stack Overflow", R.drawable.ic_brand_stackoverflow, listOf("stackoverflow.com")),
        LinkPlatform("Hacker News", R.drawable.ic_brand_ycombinator, listOf("news.ycombinator.com")),
        LinkPlatform("Y Combinator", R.drawable.ic_brand_ycombinator, listOf("ycombinator.com")),
        LinkPlatform("Claude", R.drawable.ic_brand_claude, listOf("claude.ai", "claude.com")),
        LinkPlatform("Anthropic", R.drawable.ic_brand_anthropic, listOf("anthropic.com")),
        LinkPlatform("Perplexity", R.drawable.ic_brand_perplexity, listOf("perplexity.ai")),
        LinkPlatform("Hugging Face", R.drawable.ic_brand_huggingface, listOf("huggingface.co", "hf.co")),
        LinkPlatform("Vercel", R.drawable.ic_brand_vercel, listOf("vercel.com", "vercel.app")),
        LinkPlatform("Netlify", R.drawable.ic_brand_netlify, listOf("netlify.com", "netlify.app")),
        LinkPlatform("Cloudflare", R.drawable.ic_brand_cloudflare, listOf("cloudflare.com", "pages.dev", "workers.dev")),
        LinkPlatform("Supabase", R.drawable.ic_brand_supabase, listOf("supabase.com", "supabase.co")),
        LinkPlatform("Firebase", R.drawable.ic_brand_firebase, listOf("firebase.google.com", "firebase.com")),
        LinkPlatform("DigitalOcean", R.drawable.ic_brand_digitalocean, listOf("digitalocean.com")),
        LinkPlatform("Docker", R.drawable.ic_brand_docker, listOf("docker.com")),
        LinkPlatform("npm", R.drawable.ic_brand_npm, listOf("npmjs.com")),
        LinkPlatform("Jira", R.drawable.ic_brand_jira, listOf("atlassian.net/jira", "atlassian.net/browse", "jira.com")),
        LinkPlatform("Confluence", R.drawable.ic_brand_confluence, listOf("atlassian.net/wiki")),
        LinkPlatform("Atlassian", R.drawable.ic_brand_atlassian, listOf("atlassian.com", "atlassian.net")),
        LinkPlatform("Trello", R.drawable.ic_brand_trello, listOf("trello.com")),
        LinkPlatform("Asana", R.drawable.ic_brand_asana, listOf("asana.com")),
        LinkPlatform("Todoist", R.drawable.ic_brand_todoist, listOf("todoist.com")),
        LinkPlatform("Miro", R.drawable.ic_brand_miro, listOf("miro.com")),
        LinkPlatform("Obsidian", R.drawable.ic_brand_obsidian, listOf("obsidian.md")),
        LinkPlatform("Dropbox", R.drawable.ic_brand_dropbox, listOf("dropbox.com", "db.tt")),
        LinkPlatform("Pinterest", R.drawable.ic_brand_pinterest, listOf("pinterest.com", "pin.it")),
        LinkPlatform("Twitch", R.drawable.ic_brand_twitch, listOf("twitch.tv")),
        LinkPlatform("TikTok", R.drawable.ic_brand_tiktok, listOf("tiktok.com")),
        LinkPlatform("Bluesky", R.drawable.ic_brand_bluesky, listOf("bsky.app", "bsky.social")),
        LinkPlatform("Mastodon", R.drawable.ic_brand_mastodon, listOf("mastodon.social", "mastodon.online", "joinmastodon.org")),
        LinkPlatform("Tumblr", R.drawable.ic_brand_tumblr, listOf("tumblr.com")),
        LinkPlatform("Quora", R.drawable.ic_brand_quora, listOf("quora.com")),
        LinkPlatform("Snapchat", R.drawable.ic_brand_snapchat, listOf("snapchat.com")),
        LinkPlatform("Wikipedia", R.drawable.ic_brand_wikipedia, listOf("wikipedia.org")),
        LinkPlatform("Product Hunt", R.drawable.ic_brand_producthunt, listOf("producthunt.com")),
        LinkPlatform("Dribbble", R.drawable.ic_brand_dribbble, listOf("dribbble.com")),
        LinkPlatform("Behance", R.drawable.ic_brand_behance, listOf("behance.net")),
        LinkPlatform("DEV", R.drawable.ic_brand_devdotto, listOf("dev.to")),
        LinkPlatform("Hashnode", R.drawable.ic_brand_hashnode, listOf("hashnode.com", "hashnode.dev")),
        LinkPlatform("LeetCode", R.drawable.ic_brand_leetcode, listOf("leetcode.com")),
        LinkPlatform("Kaggle", R.drawable.ic_brand_kaggle, listOf("kaggle.com")),
        LinkPlatform("Replit", R.drawable.ic_brand_replit, listOf("replit.com", "repl.it")),
        LinkPlatform("Duolingo", R.drawable.ic_brand_duolingo, listOf("duolingo.com")),
        LinkPlatform("Strava", R.drawable.ic_brand_strava, listOf("strava.com")),
        LinkPlatform("Goodreads", R.drawable.ic_brand_goodreads, listOf("goodreads.com")),
        LinkPlatform("Letterboxd", R.drawable.ic_brand_letterboxd, listOf("letterboxd.com", "boxd.it")),
        LinkPlatform("IMDb", R.drawable.ic_brand_imdb, listOf("imdb.com")),
        LinkPlatform("SoundCloud", R.drawable.ic_brand_soundcloud, listOf("soundcloud.com")),
        LinkPlatform("Apple Music", R.drawable.ic_brand_applemusic, listOf("music.apple.com")),
        LinkPlatform("Airbnb", R.drawable.ic_brand_airbnb, listOf("airbnb.com")),
        LinkPlatform("Uber", R.drawable.ic_brand_uber, listOf("uber.com")),
        LinkPlatform("Zoom", R.drawable.ic_brand_zoom, listOf("zoom.us", "zoom.com")),
        LinkPlatform("PayPal", R.drawable.ic_brand_paypal, listOf("paypal.com", "paypal.me")),
        LinkPlatform("Stripe", R.drawable.ic_brand_stripe, listOf("stripe.com")),
        LinkPlatform("Shopify", R.drawable.ic_brand_shopify, listOf("shopify.com", "myshopify.com")),
        LinkPlatform("eBay", R.drawable.ic_brand_ebay, listOf("ebay.com")),
        LinkPlatform("Etsy", R.drawable.ic_brand_etsy, listOf("etsy.com")),
        LinkPlatform("Coursera", R.drawable.ic_brand_coursera, listOf("coursera.org")),
        LinkPlatform("Udemy", R.drawable.ic_brand_udemy, listOf("udemy.com")),
        LinkPlatform("Zomato", R.drawable.ic_brand_zomato, listOf("zomato.com")),
        LinkPlatform("Swiggy", R.drawable.ic_brand_swiggy, listOf("swiggy.com")),
        LinkPlatform("DuckDuckGo", R.drawable.ic_brand_duckduckgo, listOf("duckduckgo.com")),
        LinkPlatform("Proton Mail", R.drawable.ic_brand_protonmail, listOf("proton.me", "protonmail.com")),
        LinkPlatform("1Password", R.drawable.ic_brand_1password, listOf("1password.com")),
        LinkPlatform("Bitwarden", R.drawable.ic_brand_bitwarden, listOf("bitwarden.com")),
        LinkPlatform("Raycast", R.drawable.ic_brand_raycast, listOf("raycast.com")),
    )

    /**
     * The platform whose domain matches [url] most specifically: the host
     * equals the domain or is a subdomain of it, and the path starts with the
     * domain's path prefix if it has one. The longest such domain wins, so
     * music.youtube.com beats youtube.com and docs.google.com/spreadsheets
     * beats docs.google.com.
     */
    fun forUrl(url: String): LinkPlatform? {
        val host = LinkUrls.host(url)
        if (host.isEmpty()) return null
        val path = LinkUrls.path(url)
        var best: LinkPlatform? = null
        var bestLength = -1
        for (platform in all) {
            for (domain in platform.domains) {
                val domainHost = domain.substringBefore('/')
                val prefix = domain.substring(domainHost.length)
                val hostMatches = host == domainHost || host.endsWith(".$domainHost")
                val pathMatches = prefix.isEmpty() || path == prefix || path.startsWith("$prefix/")
                if (hostMatches && pathMatches && domain.length > bestLength) {
                    best = platform
                    bestLength = domain.length
                }
            }
        }
        return best
    }
}
