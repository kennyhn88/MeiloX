import assert from 'node:assert/strict';
import fs from 'node:fs';
import vm from 'node:vm';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.dirname(fileURLToPath(import.meta.url));
const manifest = JSON.parse(fs.readFileSync(path.join(root, 'manifest.json'), 'utf8'));
const script = fs.readFileSync(path.join(root, manifest.entry), 'utf8');
const token = 'eyJhbGciOiJIUzI1NiJ9.eyJleHAiOjM5OTk5OTk5OTl9.signature';

function pluginFor(config = {}, storage = {}) {
  const isolated = vm.createContext({});
  vm.runInContext(script, isolated, { timeout: 1000 });
  isolated.context = { apiVersion: 2, config, storage, secureRandomBase64: '' };
  isolated.sourcePlugin.context = isolated.context;
  return isolated.sourcePlugin;
}

function response(body, status = 200) {
  return { status, headers: {}, body: JSON.stringify(body), setCookies: [] };
}

const configured = pluginFor({ storefront: 'jp', developerToken: 'manual-token' });
const searchRequest = configured['catalog.search']({ query: '宇多田光', type: 'track', offset: 0, limit: 20 }, configured.context);
assert.match(searchRequest.request.url, /^https:\/\/api\.music\.apple\.com\/v1\/catalog\/jp\/search\?/);
assert.equal(searchRequest.request.headers.Authorization, 'Bearer manual-token');
const searchPayload = {
  results: { songs: { data: [{ id: '12345', attributes: {
    name: 'First Love', artistName: '宇多田ヒカル', albumName: 'First Love', durationInMillis: 260000,
    isrc: 'JPTO09800001', artwork: { url: 'https://is1-ssl.mzstatic.com/image/{w}x{h}bb.jpg' }
  } }], meta: { total: 1 } } }
};
const searchPage = configured.onResponse('catalog.search', response(searchPayload), searchRequest.state, configured.context);
assert.equal(searchPage.items.length, 1);
assert.equal(searchPage.items[0].type, 'track');
assert.equal(searchPage.items[0].track.trackId, '12345');
assert.equal(searchPage.items[0].track.artworkUrl, 'https://is1-ssl.mzstatic.com/image/800x800bb.jpg');
assert.equal(searchPage.items[0].track.isrc, 'JPTO09800001');

const publicSource = pluginFor({});
const home = publicSource['catalog.search']({ query: 'test', type: 'album', offset: 0, limit: 10 }, publicSource.context);
assert.equal(home.request.url, 'https://music.apple.com/');
const scriptRequest = publicSource.onResponse('catalog.search', {
  status: 200, headers: {}, body: '<html><script src="/assets/main-bundle.js"></script></html>', setCookies: []
}, home.state, publicSource.context);
assert.equal(scriptRequest.state.phase, 'web-script');
assert.match(scriptRequest.request.url, /^https:\/\/music\.apple\.com\/assets\/main-bundle\.js$/);
const apiRequest = publicSource.onResponse('catalog.search', {
  status: 200, headers: {}, body: 'var token="' + token + '";', setCookies: []
}, scriptRequest.state, publicSource.context);
assert.equal(apiRequest.state.phase, 'api');
assert.match(apiRequest.request.url, /^https:\/\/amp-api\.music\.apple\.com\/v1\/catalog\/cn\/search\?/);
assert.equal(apiRequest.request.headers.Authorization, 'Bearer ' + token);
const albumResult = publicSource.onResponse('catalog.search', response({
  results: { albums: { data: [{ id: 'album-1', attributes: { name: 'Album', artistName: 'Artist', trackCount: 9 } }], meta: { total: 1 } } }
}), apiRequest.state, publicSource.context);
assert.equal(albumResult.items[0].type, 'album');
assert.equal(albumResult.items[0].album.albumId, 'album-1');

const lyricsRequest = configured['lyrics.get']({ trackId: '12345' }, configured.context);
const lyricsResult = configured.onResponse('lyrics.get', response({ data: [{ relationships: { lyrics: { data: [{ attributes: {
  ttml: '<tt><body><p begin="00:00:01.250">Line &amp; one</p><p begin="00:00:03.500">Second line</p></body></tt>'
} }] } } }] }), lyricsRequest.state, configured.context);
assert.equal(lyricsResult.text, '[00:01.25]Line & one\n[00:03.50]Second line');

const homeRequest = configured['feed.home']({ offset: 0, limit: 10 }, configured.context);
const feed = configured.onResponse('feed.home', response({ results: {
  playlists: [{ data: [{ id: 'pl-1', attributes: { name: 'Daily', trackCount: 20 } }] }],
  songs: [{ data: [{ id: 'song-2', attributes: { name: 'Song', artistName: 'Singer', durationInMillis: 1000 } }] }],
  albums: [{ data: [{ id: 'album-3', attributes: { name: 'Album', artistName: 'Singer', trackCount: 9 } }] }]
} }), homeRequest.state, configured.context);
assert.deepEqual(JSON.parse(JSON.stringify(feed.sections.map(section => section.layout))), ['hero', 'tracks', 'albums']);
assert.equal(feed.sections[0].title, '专属精选推荐');
assert.equal(feed.sections[0].subtitle, '来自 Apple Music');
assert.equal(feed.sections[1].title, '为你推荐');
assert.equal(feed.sections[1].subtitle, '新歌');
assert.ok(manifest.capabilities.includes('feed.home'));
assert.ok(manifest.capabilities.includes('feed.discover'));
assert.ok(manifest.capabilities.includes('lyrics.get'));
assert.ok(!manifest.capabilities.includes('playback.resolve'));
assert.deepEqual(JSON.parse(JSON.stringify(manifest.features['artwork.motion'])), ['resolve']);
assert.deepEqual(JSON.parse(JSON.stringify(manifest.features.radio)), ['sections']);
assert.deepEqual(JSON.parse(JSON.stringify(manifest.features.web)), ['openPage']);
assert.ok(manifest.permissions.effects.includes('web.page'));

const motionStart = configured['feature.invoke']({ feature: 'artwork.motion', action: 'resolve',
  parameters: { trackId: '12345' } }, configured.context);
assert.match(motionStart.request.url, /\/v1\/catalog\/jp\/songs\/12345\?include=albums$/);
const motionAlbum = configured.onResponse('feature.invoke', response({ data: [{ id: '12345', relationships: {
  albums: { data: [{ id: 'motion-album', type: 'albums' }] }
} }] }), motionStart.state, configured.context);
assert.match(motionAlbum.request.url, /\/v1\/catalog\/jp\/albums\/motion-album\?extend=editorialVideo$/);
const preferredMotionUrl = 'https://a1.mzstatic.com/video/feature-motion.m3u8';
const motionResult = configured.onResponse('feature.invoke', response({ data: [{ attributes: { editorialVideo: {
  motionDetailSquare: { video: preferredMotionUrl },
  motionSquareVideo1x1: { video: 'https://a1.mzstatic.com/video/lower-priority.m3u8' }
} } }] }), motionAlbum.state, configured.context);
assert.equal(motionResult, preferredMotionUrl);

const missingAlbumMotion = configured.onResponse('feature.invoke', response({ data: [{ id: '12345', relationships: {
  albums: { data: [] }
} }] }), motionStart.state, configured.context);
assert.equal(missingAlbumMotion, null);
const motionWithoutVideo = configured.onResponse('feature.invoke', response({ data: [{ attributes: {
  editorialVideo: { motionDetailSquare: { video: 'https://example.com/not-apple.m3u8' } }
} }] }), motionAlbum.state, configured.context);
assert.equal(motionWithoutVideo, null);
const motionRequestFailure = configured.onResponse('feature.invoke', response({}, 503), motionAlbum.state, configured.context);
assert.equal(motionRequestFailure.error, 'NETWORK');

const radioRequest = configured['feature.invoke']({ feature: 'radio', action: 'sections' }, configured.context);
assert.match(radioRequest.request.url, /^https:\/\/api\.music\.apple\.com\/v1\/editorial\/jp\/groupings\?/);
assert.match(radioRequest.request.url, /name=radio/);
const radioPayload = {
  data: [{
    id: 'radio-root',
    relationships: {
      tabs: {
        data: [{
          relationships: {
            children: {
              data: [{
                id: 'radio-featured',
                attributes: { name: '精选广播节目' },
                relationships: {
                  contents: { data: [
                    { id: 'radio-playlist', type: 'playlists', attributes: { name: '今晚精选', curatorName: 'Apple Music',
                      artwork: { url: 'https://img.example/{w}x{h}bb.jpg' } } },
                    { id: 'radio-live', type: 'stations', attributes: { name: 'Apple Music 1', isLive: true,
                      editorialNotes: { short: '24 小时直播' } } }
                  ] }
                }
              }]
            }
          }
        }]
      }
    }
  }]
};
const radioHome = configured.onResponse('feature.invoke', response(radioPayload), radioRequest.state, configured.context);
assert.equal(radioHome.sections.length, 1);
assert.equal(radioHome.sections[0].title, '精选广播节目');
assert.equal(radioHome.sections[0].stations[0].contentType, 'playlists');
assert.equal(radioHome.sections[0].stations[0].artworkUrl, 'https://img.example/800x800bb.jpg');
assert.equal(radioHome.sections[0].stations[1].contentType, 'stations');
assert.equal(radioHome.sections[0].stations[1].isLive, true);
const radioFallback = configured.onResponse('feature.invoke', response({ data: [] }), radioRequest.state, configured.context);
assert.equal(radioFallback.state.apiStep, 'search');
assert.match(radioFallback.request.url, /types=stations%2Cplaylists/);
const radioSearchResult = configured.onResponse('feature.invoke', response({ results: {
  stations: { data: [{ id: 'radio-fallback', type: 'stations', attributes: { name: 'Fallback Station' } }] }
} }), radioFallback.state, configured.context);
assert.equal(radioSearchResult.sections[0].title, 'Apple Music 电台');
assert.equal(radioSearchResult.sections[0].stations[0].title, 'Fallback Station');

const stationPage = configured['feature.invoke']({ feature: 'web', action: 'openPage',
  parameters: { page: 'station:ra.12345' } }, configured.context);
assert.equal(stationPage.hostEffect.type, 'web.page');
assert.equal(stationPage.hostEffect.parameters.url, 'https://music.apple.com/jp/station/ra.12345');
assert.equal(stationPage.hostEffect.parameters.title, 'Apple Music 电台');
assert.ok(stationPage.hostEffect.parameters.allowedHosts.includes('music.apple.com'));
const stationPageClosed = configured['feature.invoke']({ feature: 'web', action: 'openPage',
  parameters: { page: 'station:ra.12345' },
  $continuation: { effect: { ok: true, result: { cookies: {} } } } }, configured.context);
assert.equal(stationPageClosed.result.status, 'closed');
const stationPageLoginRequired = configured['feature.invoke']({ feature: 'web', action: 'openPage',
  parameters: { page: 'station:ra.12345' },
  $continuation: { effect: { ok: true, result: { loginRequested: true } } } }, configured.context);
assert.equal(stationPageLoginRequired.result.status, 'login_required');
const rejectedStationPage = configured['feature.invoke']({ feature: 'web', action: 'openPage',
  parameters: { page: 'https://example.com/not-an-apple-station' } }, configured.context);
assert.equal(rejectedStationPage.error, 'INVALID_RESPONSE');

const discoverStart = publicSource['feed.discover']({ limit: 10 }, publicSource.context);
assert.equal(discoverStart.request.url, 'https://music.apple.com/');
const discoverScript = publicSource.onResponse('feed.discover', {
  status: 200, headers: {}, body: '<html><script src="/assets/main-bundle.js"></script></html>', setCookies: []
}, discoverStart.state, publicSource.context);
const discoverGenres = publicSource.onResponse('feed.discover', {
  status: 200, headers: {}, body: 'var token="' + token + '";', setCookies: []
}, discoverScript.state, publicSource.context);
assert.match(discoverGenres.request.url, /^https:\/\/amp-api-edge\.music\.apple\.com\/v1\/catalog\/cn\/genres\?/);
const discoverEditorial = publicSource.onResponse('feed.discover', response({ data: [
  { id: '34', attributes: { name: '音乐' } },
  { id: '1250', attributes: { name: 'C-Pop' } }
] }), discoverGenres.state, publicSource.context);
assert.match(discoverEditorial.request.url, /^https:\/\/amp-api-edge\.music\.apple\.com\/v1\/editorial\/cn\/groupings\?/);
assert.match(discoverEditorial.request.url, /name=music/);
assert.equal(discoverEditorial.state.apiStep, 'editorial');
const editorialUnavailable = publicSource.onResponse('feed.discover', response({}, 503), discoverEditorial.state, publicSource.context);
assert.match(editorialUnavailable.request.url, /^https:\/\/amp-api-edge\.music\.apple\.com\/v1\/catalog\/cn\/charts\?/);
assert.equal(editorialUnavailable.state.apiStep, 'charts');
const malformedEditorial = publicSource.onResponse('feed.discover', {
  status: 200, headers: {}, body: 'not-json', setCookies: []
}, discoverEditorial.state, publicSource.context);
assert.equal(malformedEditorial.state.apiStep, 'charts');
const discoverPayload = {
  data: [{
    relationships: {
      tabs: { data: [{
        relationships: {
          children: { data: [
            {
              id: 'spotlight',
              attributes: { editorialElementKind: '316' },
              relationships: { children: { data: [{
                id: 'feature-card',
                relationships: { contents: { data: [{
                  id: 'discover-pl', type: 'playlists', attributes: {
                    name: 'Discover playlist', curatorName: 'Apple Music', trackCount: 12,
                    editorialArtwork: { subscriptionHero: { url: 'https://img.example/{w}x{h}bb.jpg' } }
                  }
                }] } }
              }] } }
            },
            {
              id: 'nested-wrapper',
              relationships: { children: { data: [{
                id: 'star-shelf',
                attributes: { editorialElementKind: '327', name: 'New albums' },
                relationships: { contents: { data: [{
                  id: 'discover-album', type: 'albums',
                  attributes: { name: 'Discover album', artistName: 'Singer', trackCount: 8 }
                }] } }
              }] } }
            }
          ] }
        }
      }] }
    }
  }]
};
const discoverFeed = publicSource.onResponse('feed.discover', response(discoverPayload), discoverEditorial.state, publicSource.context);
assert.deepEqual(JSON.parse(JSON.stringify(discoverFeed.categories)), [
  { id: '34', title: '音乐' }, { id: '1250', title: 'C-Pop' }
]);
assert.deepEqual(JSON.parse(JSON.stringify(discoverFeed.sections.map(section => section.layout))), ['hero', 'albums']);
assert.equal(discoverFeed.sections[0].title, '精选');
assert.equal(discoverFeed.sections[0].items[0].playlist.subtitle, 'Apple Music');
assert.equal(discoverFeed.sections[0].items[0].playlist.artworkUrl, 'https://img.example/800x800bb.jpg');
assert.equal(discoverFeed.sections[1].title, '瞩目之星');

const emptyEditorial = publicSource.onResponse('feed.discover', response({ data: [] }), discoverEditorial.state, publicSource.context);
assert.match(emptyEditorial.request.url, /^https:\/\/amp-api-edge\.music\.apple\.com\/v1\/catalog\/cn\/charts\?/);
assert.equal(emptyEditorial.state.apiStep, 'charts');
const chartFallback = publicSource.onResponse('feed.discover', response({ results: {
  playlists: [{ data: [{ id: 'fallback-pl', attributes: { name: 'Fallback playlist' } }] }]
} }), emptyEditorial.state, publicSource.context);
assert.equal(chartFallback.sections[0].title, '精选');

const genreDiscover = configured['feed.discover']({ categoryId: '1250', limit: 10 }, configured.context);
const genreCharts = configured.onResponse('feed.discover', response({ data: [
  { id: '1250', attributes: { name: 'C-Pop' } }
] }), genreDiscover.state, configured.context);
assert.match(genreCharts.request.url, /\/v1\/catalog\/jp\/charts\?/);
assert.match(genreCharts.request.url, /genre=1250/);
assert.equal(genreCharts.state.apiStep, 'charts');

const pagedStart = configured['catalog.search']({ query: 'long result', type: 'track', offset: 0, limit: 30 }, configured.context);
const manySongs = Array.from({ length: 25 }, (_, index) => ({ id: 'track-' + index, attributes: {
  name: 'Song ' + index, artistName: 'Artist', durationInMillis: 1000
} }));
const firstPage = configured.onResponse('catalog.search', response({
  results: { songs: { data: manySongs, meta: { total: 40 } } }
}), pagedStart.state, configured.context);
assert.equal(firstPage.items.length, 25);
assert.equal(firstPage.hasMore, true);
assert.equal(firstPage.nextCursor, '25');
const nextPageStart = configured['catalog.search']({
  query: 'long result', type: 'track', offset: 30, limit: 30, cursor: firstPage.nextCursor
}, configured.context);
assert.match(nextPageStart.request.url, /limit=25&offset=25/);
const lastPage = configured.onResponse('catalog.search', response({
  results: { songs: { data: manySongs.slice(0, 15), meta: { total: 40 } } }
}), nextPageStart.state, configured.context);
assert.equal(lastPage.items.length, 15);
assert.equal(lastPage.hasMore, false);
assert.equal(lastPage.nextCursor, undefined);

const trackRows = (start, count) => Array.from({ length: count }, (_, index) => ({
  id: 'paged-' + (start + index),
  attributes: { name: 'Paged ' + (start + index), artistName: 'Artist', durationInMillis: 1000 }
}));
const albumFirstRequest = configured['album.tracks']({ albumId: 'album-1', offset: 0, limit: 30 }, configured.context);
const albumFirstPage = configured.onResponse('album.tracks', response({
  data: trackRows(0, 30), meta: { total: 60 }
}), albumFirstRequest.state, configured.context);
assert.equal(albumFirstPage.items.length, 30);
assert.equal(albumFirstPage.nextCursor, '30');
const albumSecondRequest = configured['album.tracks']({
  albumId: 'album-1', offset: 30, limit: 30, cursor: albumFirstPage.nextCursor
}, configured.context);
assert.match(albumSecondRequest.request.url, /\/albums\/album-1\/tracks\?limit=30&offset=30/);
const albumSecondPage = configured.onResponse('album.tracks', response({
  data: trackRows(30, 30), meta: { total: 60 }
}), albumSecondRequest.state, configured.context);
assert.equal(albumSecondPage.items[0].trackId, 'paged-30');
assert.equal(albumSecondPage.hasMore, false);

const playlistFirstRequest = configured['playlist.tracks']({ playlistId: 'playlist-1', offset: 0, limit: 30 }, configured.context);
const playlistFirstPage = configured.onResponse('playlist.tracks', response({
  data: trackRows(0, 30), meta: { total: 45 }
}), playlistFirstRequest.state, configured.context);
assert.equal(playlistFirstPage.nextCursor, '30');
const playlistSecondRequest = configured['playlist.tracks']({
  playlistId: 'playlist-1', offset: 30, limit: 30, cursor: playlistFirstPage.nextCursor
}, configured.context);
assert.match(playlistSecondRequest.request.url, /\/playlists\/playlist-1\/tracks\?limit=30&offset=30/);
const playlistSecondPage = configured.onResponse('playlist.tracks', response({
  data: trackRows(30, 15), meta: { total: 45 }
}), playlistSecondRequest.state, configured.context);
assert.equal(playlistSecondPage.items.length, 15);
assert.equal(playlistSecondPage.hasMore, false);

assert.ok(manifest.capabilities.includes('account.get'));
assert.ok(manifest.capabilities.includes('feature.invoke'));
assert.ok(manifest.capabilities.includes('collection.saved'));
assert.ok(manifest.capabilities.includes('collection.save'));
assert.deepEqual(manifest.collectionTypes, ['artist']);
assert.deepEqual(manifest.features.login, ['webLogin', 'importToken', 'logout']);
assert.ok(manifest.sessionKeys.includes('musicUserToken'));

const userToken = 'music-user-token-example';
const authSource = pluginFor();
const manualStart = authSource['feature.invoke']({ feature: 'login', action: 'importToken',
  parameters: { token: userToken } }, authSource.context);
assert.equal(manualStart.state.phase, 'web-home');
assert.equal(manualStart.state.authFlow, 'login');
const manualVerify = authSource.onResponse('feature.invoke', {
  status: 200, headers: {}, body: 'var token="' + token + '";', setCookies: []
}, manualStart.state, authSource.context);
assert.equal(manualVerify.state.phase, 'user-api');
assert.equal(manualVerify.request.url, 'https://api.music.apple.com/v1/me/storefront');
assert.equal(manualVerify.request.headers.Authorization, 'Bearer ' + token);
assert.equal(manualVerify.request.headers['Music-User-Token'], userToken);
const manualSuccess = authSource.onResponse('feature.invoke', response({
  data: [{ id: 'cn', type: 'storefronts' }]
}), manualVerify.state, authSource.context);
assert.equal(manualSuccess.result.authenticated, true);
assert.equal(manualSuccess.storage.musicUserToken, userToken);
assert.match(manualSuccess.result.statusText, /Bearer Developer Token 与 Music User Token/);
assert.match(manualSuccess.result.statusText, /目录商店区域：中国大陆（CN）/);

const loggedInSource = pluginFor({}, manualSuccess.storage);
const accountStart = loggedInSource['account.get']({}, loggedInSource.context);
assert.equal(accountStart.state.authFlow, 'account');
const accountVerify = loggedInSource.onResponse('account.get', {
  status: 200, headers: {}, body: 'var token="' + token + '";', setCookies: []
}, accountStart.state, loggedInSource.context);
const account = loggedInSource.onResponse('account.get', response({
  data: [{ id: 'cn', type: 'storefronts' }]
}), accountVerify.state, loggedInSource.context);
assert.equal(account.accountId, 'apple-music-user');
assert.equal(account.displayName, 'Apple Music');
assert.match(account.statusText, /账号商店区域：中国大陆（CN）/);
assert.match(account.statusText, /Music User Token 已通过/);

const favoriteArtist = '300117743';
const favoriteWrite = loggedInSource['collection.save']({ type: 'artist', id: favoriteArtist, saved: true }, loggedInSource.context);
assert.equal(favoriteWrite.result, true);
assert.equal(favoriteWrite.storage.musicUserToken, userToken);
const favoriteReader = pluginFor({}, favoriteWrite.storage);
assert.equal(favoriteReader['collection.saved']({ type: 'artist', id: favoriteArtist }, favoriteReader.context), true);
const favoriteRemoval = favoriteReader['collection.save']({ type: 'artist', id: favoriteArtist, saved: false }, favoriteReader.context);
const favoriteAfterRemoval = pluginFor({}, favoriteRemoval.storage);
assert.equal(favoriteAfterRemoval['collection.saved']({ type: 'artist', id: favoriteArtist }, favoriteAfterRemoval.context), false);

const webLogin = authSource['feature.invoke']({ feature: 'login', action: 'webLogin', parameters: {} }, authSource.context);
assert.equal(webLogin.hostEffect.type, 'web.auth');
assert.deepEqual(JSON.parse(JSON.stringify(webLogin.hostEffect.parameters.cookieNames)), ['media-user-token']);
assert.deepEqual(JSON.parse(JSON.stringify(webLogin.hostEffect.parameters.allowedHosts)), [
  'music.apple.com', 'idmsa.apple.com', 'appleid.apple.com'
]);
const webVerify = authSource['feature.invoke']({ feature: 'login', action: 'webLogin', parameters: {},
  '$continuation': { state: webLogin.continuation, effect: { ok: true, result: { cookies: { 'media-user-token': userToken } } }, token: 'host-token' }
}, authSource.context);
assert.equal(webVerify.state.authFlow, 'login');
const webTokenCheck = authSource.onResponse('feature.invoke', {
  status: 200, headers: {}, body: 'var token="' + token + '";', setCookies: []
}, webVerify.state, authSource.context);
assert.equal(webTokenCheck.request.headers['Music-User-Token'], userToken);
const webSuccess = authSource.onResponse('feature.invoke', response({
  data: [{ id: 'cn', type: 'storefronts' }]
}), webTokenCheck.state, authSource.context);
assert.equal(webSuccess.result.authenticated, true);
assert.equal(webSuccess.storage.musicUserToken, userToken);
const missingCookie = authSource['feature.invoke']({ feature: 'login', action: 'webLogin', parameters: {},
  '$continuation': { state: webLogin.continuation, effect: { ok: true, result: { cookies: {} } }, token: 'host-token' }
}, authSource.context);
assert.equal(missingCookie.error, 'AUTH_REQUIRED');

const logout = loggedInSource['feature.invoke']({ feature: 'login', action: 'logout', parameters: {} }, loggedInSource.context);
assert.equal(logout.result, true);
assert.equal(logout.storage.musicUserToken, undefined);

console.log('Apple Music source: public catalog, account flows, artist favorites, artwork, lyrics, radio sections and station WebView routing, charts and pagination passed.');
