# Apple Music source plugin

This API 2 source adapts Apple's public catalog endpoints to the existing `.meisource` contract. It supports typed search for songs, albums, artists and playlists; charts; album/artist/playlist pages; lyrics; and an in-app WebView for Apple Music radio station pages.

The default storefront is `cn`. You can set the two-letter `storefront` value in the source's configuration. An Apple Music Developer Token can also be supplied; when it is blank, the source follows the same public-web-token discovery flow used by the upstream Apple Music client.

The account page supports Apple Music web sign-in through the host's allowlisted `media-user-token` cookie, or manual Music User Token entry. The plugin validates the token against Apple's `/v1/me/storefront` endpoint before saving it as an account session. This currently establishes and verifies the account only; personal library browsing and full-track playback are not implemented. Phone-to-TV QR pairing is also not included because it requires a native local pairing server and a separate MusicKit JS authorization page.

This plugin intentionally does not claim native full-track playback. The upstream Android client delegates subscribed playback to Apple's MusicKit Android SDK, while the current source-plugin contract only accepts a resolved audio URL and has no Apple MusicKit playback bridge. Radio stations now stay in the app's WebView; actual stream playback there still depends on Apple's web player, account, and subscription. Preview URLs are not treated as full songs.

Package the source with `python3 package.py`. `index.js` is the only executable file in the `.meisource` archive.
