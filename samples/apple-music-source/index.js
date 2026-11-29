(function () {
  'use strict';

  const WEB_USER_AGENT = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15';
  const PUBLIC_TOKEN_RE = /eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+/;
  const SCRIPT_RE = /src="([^"]*?\/assets\/[^\"]*?\.js)"/g;
  const TYPE_TO_API = { track: 'songs', album: 'albums', artist: 'artists', playlist: 'playlists' };

  function normalizeStorefront(value) {
    const code = String(value || '').trim().toLowerCase();
    return /^[a-z]{2}$/.test(code) ? code : 'cn';
  }

  function storefront(context) {
    return normalizeStorefront(context.config && context.config.storefront);
  }

  function storefrontLabel(value) {
    const code = normalizeStorefront(value);
    const labels = { cn: '中国大陆', hk: '中国香港', mo: '中国澳门', tw: '中国台湾',
      jp: '日本', us: '美国', sg: '新加坡', kr: '韩国', gb: '英国', ca: '加拿大', au: '澳大利亚' };
    return (labels[code] || '其他地区') + '（' + code.toUpperCase() + '）';
  }

  function accountVerificationText(accountStorefront, catalogStorefront) {
    return 'Bearer Developer Token 与 Music User Token 已通过 Apple Music API 联合验证；账号商店区域：' +
      storefrontLabel(accountStorefront) + '；目录商店区域：' + storefrontLabel(catalogStorefront) + '。';
  }

  function boundedInteger(value, fallback, min, max) {
    const number = Number(value);
    return Number.isFinite(number) ? Math.max(min, Math.min(max, Math.floor(number))) : fallback;
  }

  function queryString(values) {
    return Object.keys(values).filter(function (key) {
      return values[key] !== undefined && values[key] !== null && values[key] !== '';
    }).map(function (key) {
      return encodeURIComponent(key) + '=' + encodeURIComponent(String(values[key]));
    }).join('&');
  }

  function apiSpec(operation, params, region, apiStep) {
    const cursor = String(params.cursor || '');
    const offset = /^\d+$/.test(cursor) ? boundedInteger(cursor, 0, 0, 1000000) : boundedInteger(params.offset, 0, 0, 1000000);
    const limit = boundedInteger(params.limit, 25, 1, 100);
    const id = encodeURIComponent(String(params.trackId || params.albumId || params.artistId || params.playlistId || ''));
    if (operation === 'catalog.search') {
      const type = TYPE_TO_API[String(params.type || 'track')];
      if (!type) return null;
      return {
        path: 'v1/catalog/' + region + '/search',
        query: { term: String(params.query || '').trim() || 'a', types: type, limit: Math.min(25, limit), offset: offset, l: 'zh-CN' },
        resultType: type,
        offset: offset,
        pageLimit: Math.min(25, limit)
      };
    }
    if (operation === 'catalog.track') return { path: 'v1/catalog/' + region + '/songs/' + id, query: {} };
    if (operation === 'artwork.motion') return apiStep === 'motion'
      ? { path: 'v1/catalog/' + region + '/albums/' + id, query: { extend: 'editorialVideo' } }
      : { path: 'v1/catalog/' + region + '/songs/' + id, query: { include: 'albums' } };
    if (operation === 'album.get') return { path: 'v1/catalog/' + region + '/albums/' + id, query: { include: 'tracks' } };
    if (operation === 'album.tracks') return { path: 'v1/catalog/' + region + '/albums/' + id + '/tracks', query: { limit: Math.min(limit, 100), offset: offset }, offset: offset, pageLimit: Math.min(limit, 100) };
    if (operation === 'artist.get') return { path: 'v1/catalog/' + region + '/artists/' + id, query: { extend: 'editorialNotes,editorialArtwork', l: 'zh-CN', platform: 'web' } };
    if (operation === 'artist.tracks') return { path: 'v1/catalog/' + region + '/artists/' + id + '/view/top-songs', query: { limit: Math.min(limit, 50), offset: offset }, offset: offset, pageLimit: Math.min(limit, 50) };
    if (operation === 'artist.albums') return { path: 'v1/catalog/' + region + '/artists/' + id + '/albums', query: { limit: Math.min(limit, 50), offset: offset }, offset: offset, pageLimit: Math.min(limit, 50) };
    if (operation === 'playlist.get') return { path: 'v1/catalog/' + region + '/playlists/' + id, query: { include: 'tracks' } };
    if (operation === 'playlist.tracks') return { path: 'v1/catalog/' + region + '/playlists/' + id + '/tracks', query: { limit: Math.min(limit, 100), offset: offset }, offset: offset, pageLimit: Math.min(limit, 100) };
    if (operation === 'feed.discover' && apiStep === 'genres') return {
      path: 'v1/catalog/' + region + '/genres', query: { l: 'zh-CN', limit: 100 }
    };
    if (operation === 'feed.discover' && apiStep === 'editorial') return {
      path: 'v1/editorial/' + region + '/groupings',
      query: { name: 'music', l: 'zh-CN', platform: 'web', include: 'tabs', extend: 'editorialArtwork',
        'art[url]': 'f', 'limit[contents]': 24 }
    };
    if (operation === 'radio.sections' && apiStep === 'editorial') return {
      path: 'v1/editorial/' + region + '/groupings',
      query: { name: 'radio', l: 'zh-CN', platform: 'web', include: 'tabs', extend: 'editorialArtwork',
        'art[url]': 'f', 'limit[contents]': 24 }
    };
    if (operation === 'radio.sections' && apiStep === 'search') return {
      path: 'v1/catalog/' + region + '/search',
      query: { term: 'Apple Music', types: 'stations,playlists', limit: 25, l: 'zh-CN' }
    };
    if (operation === 'feed.home' || operation === 'feed.discover') {
      const query = { types: 'albums,playlists,songs', limit: Math.min(25, Math.max(1, limit)), l: 'zh-CN' };
      const genre = operation === 'feed.discover' ? String(params.categoryId || '') : '';
      if (/^\d{1,8}$/.test(genre)) query.genre = genre;
      return { path: 'v1/catalog/' + region + '/charts', query: query };
    }
    if (operation === 'lyrics.get') return { path: 'v1/catalog/' + region + '/songs/' + id, query: { include: 'lyrics' } };
    return null;
  }

  function hostRequest(url, headers, state) {
    return {
      request: { url: url, method: 'GET', headers: headers, errorResponse: true },
      state: state
    };
  }

  function startApi(operation, params, region, token, customToken, apiStep, categories) {
    const step = apiStep || (operation === 'feed.discover' ? 'genres' : operation === 'radio.sections' ? 'editorial' : 'catalog');
    const spec = apiSpec(operation, params, region, step);
    if (!spec) return { error: 'UNSUPPORTED' };
    const searchHost = operation === 'catalog.search' ? 'amp-api.music.apple.com' : 'amp-api-edge.music.apple.com';
    const base = customToken ? 'https://api.music.apple.com/' : 'https://' + searchHost + '/';
    const url = base + spec.path + (Object.keys(spec.query).length ? '?' + queryString(spec.query) : '');
    return hostRequest(url, {
      Authorization: 'Bearer ' + token,
      Accept: 'application/json',
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.7',
      Origin: 'https://music.apple.com',
      Referer: 'https://music.apple.com/',
      'User-Agent': WEB_USER_AGENT
    }, { phase: 'api', operation: operation, params: params, region: region, resultType: spec.resultType || '',
      customToken: customToken, apiStep: step, publicToken: !customToken ? token : '',
      categories: categories || [], pageOffset: spec.offset, fetchLimit: spec.pageLimit });
  }

  function begin(operation, params, context) {
    const region = storefront(context);
    const suppliedToken = String((context.config && context.config.developerToken) || '').trim();
    if (suppliedToken) return startApi(operation, params, region, suppliedToken, true);
    return hostRequest('https://music.apple.com/', {
      Accept: 'text/html,application/xhtml+xml',
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.7',
      'User-Agent': WEB_USER_AGENT
    }, { phase: 'web-home', operation: operation, params: params, region: region });
  }

  function validUserToken(value) {
    const token = String(value || '').trim();
    return token.length > 0 && token.length <= 8192 && !/[\u0000-\u001f\u007f]/.test(token) ? token : '';
  }

  function storedUserToken(context) {
    return validUserToken(context && context.storage && context.storage.musicUserToken);
  }

  function boundedFavoriteArtistIds(values) {
    let result = Array.from(new Set(values.filter(function (id) {
      return typeof id === 'string' && id.length > 0 && id.length <= 2048;
    }))).slice(-2000);
    while (result.length && JSON.stringify(result).length > 48 * 1024) result.shift();
    return result;
  }

  function favoriteArtistIds(context) {
    let values = [];
    try {
      values = JSON.parse(String(context && context.storage && context.storage.favoriteArtistIds || '[]'));
    } catch (_) { return []; }
    return Array.isArray(values) ? boundedFavoriteArtistIds(values) : [];
  }

  function collectionSaved(params, context) {
    const type = String(params.type || '');
    const id = String(params.id || '').trim();
    if (type !== 'artist' || !id || id.length > 2048) return { error: 'UNSUPPORTED' };
    return favoriteArtistIds(context).indexOf(id) >= 0;
  }

  function collectionSave(params, context) {
    const type = String(params.type || '');
    const id = String(params.id || '').trim();
    if (type !== 'artist' || !id || id.length > 2048 || typeof params.saved !== 'boolean') {
      return { error: 'UNSUPPORTED' };
    }
    const values = new Set(favoriteArtistIds(context));
    values.delete(id);
    if (params.saved) values.add(id);
    const storage = Object.assign({}, context.storage || {}, {
      favoriteArtistIds: JSON.stringify(boundedFavoriteArtistIds(Array.from(values)))
    });
    return { result: true, storage: storage };
  }

  function requestUserStorefront(developerToken, userToken, authFlow, catalogStorefront) {
    return hostRequest('https://api.music.apple.com/v1/me/storefront', {
      Authorization: 'Bearer ' + developerToken,
      'Music-User-Token': userToken,
      Accept: 'application/json',
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.7',
      Origin: 'https://music.apple.com',
      Referer: 'https://music.apple.com/',
      'User-Agent': WEB_USER_AGENT
    }, { phase: 'user-api', authFlow: authFlow, userToken: userToken,
      catalogStorefront: normalizeStorefront(catalogStorefront) });
  }

  function beginUserVerification(userToken, context, authFlow) {
    const checked = validUserToken(userToken);
    if (!checked) return { error: 'AUTH_REQUIRED' };
    const developerToken = String((context.config && context.config.developerToken) || '').trim();
    if (developerToken) return requestUserStorefront(developerToken, checked, authFlow, storefront(context));
    return hostRequest('https://music.apple.com/', {
      Accept: 'text/html,application/xhtml+xml',
      'Accept-Language': 'zh-CN,zh;q=0.9,en;q=0.7',
      'User-Agent': WEB_USER_AGENT
    }, { phase: 'web-home', operation: 'account.get', params: {}, region: storefront(context),
      authFlow: authFlow, userToken: checked });
  }

  function featureInvoke(params, context) {
    const feature = String(params.feature || '');
    const action = String(params.action || '');
    const input = params.parameters || {};
    if (feature === 'artwork.motion') {
      const trackId = String(input.trackId || '').trim();
      if (action !== 'resolve' || !/^[A-Za-z0-9._-]{1,128}$/.test(trackId)) return { error: 'UNSUPPORTED' };
      return begin('artwork.motion', { trackId: trackId }, context);
    }
    if (feature === 'radio') {
      if (action !== 'sections') return { error: 'UNSUPPORTED' };
      return begin('radio.sections', {}, context);
    }
    if (feature === 'web') {
      if (action !== 'openPage') return { error: 'UNSUPPORTED' };
      const continuation = params.$continuation;
      if (!continuation) {
        const stationMatch = /^station:([A-Za-z0-9._-]{1,128})$/.exec(String(input.page || '').trim());
        if (!stationMatch) return { error: 'INVALID_RESPONSE' };
        return {
          hostEffect: { type: 'web.page', parameters: {
            url: 'https://music.apple.com/' + storefront(context) + '/station/' + encodeURIComponent(stationMatch[1]),
            title: 'Apple Music 电台',
            allowedHosts: ['music.apple.com', 'idmsa.apple.com', 'appleid.apple.com'],
            cookieHosts: ['music.apple.com']
          } },
          continuation: { flow: 'apple-music-radio-page' }
        };
      }
      if (continuation.effect && continuation.effect.result && continuation.effect.result.loginRequested === true) {
        return { result: { status: 'login_required' } };
      }
      return { result: { status: 'closed' } };
    }
    if (feature !== 'login') return { error: 'UNSUPPORTED' };
    if (action === 'logout') {
      const storage = Object.assign({}, context.storage || {});
      delete storage.musicUserToken;
      return { result: true, storage: storage };
    }
    if (action === 'importToken') return beginUserVerification(input.token, context, 'login');
    if (action !== 'webLogin') return { error: 'UNSUPPORTED' };

    const continuation = params.$continuation;
    if (!continuation) return {
      hostEffect: { type: 'web.auth', parameters: {
        url: 'https://music.apple.com/', title: 'Apple Music 登录',
        allowedHosts: ['music.apple.com', 'idmsa.apple.com', 'appleid.apple.com'], cookieHosts: ['music.apple.com'],
        cookieNames: ['media-user-token']
      } },
      continuation: { flow: 'apple-music-login' }
    };
    if (!continuation.effect || continuation.effect.ok !== true) {
      return { error: continuation.effect && continuation.effect.code === 'CANCELLED' ? 'CANCELLED' : 'AUTH_REQUIRED' };
    }
    const cookies = continuation.effect.result && continuation.effect.result.cookies;
    const userToken = validUserToken(cookies && cookies['media-user-token']);
    if (!userToken) return { error: 'AUTH_REQUIRED' };
    return beginUserVerification(userToken, context, 'login');
  }

  function accountGet(params, context) {
    const userToken = storedUserToken(context);
    return userToken ? beginUserVerification(userToken, context, 'account') : null;
  }

  function nextScript(state, scripts, index) {
    if (index >= scripts.length || index >= 2) return { error: 'UNAVAILABLE' };
    let url = scripts[index];
    if (url.indexOf('//') === 0) url = 'https:' + url;
    else if (url.charAt(0) === '/') url = 'https://music.apple.com' + url;
    else if (url.indexOf('http') !== 0) url = 'https://music.apple.com/' + url;
    return hostRequest(url, { Accept: '*/*', 'User-Agent': WEB_USER_AGENT }, {
      phase: 'web-script', operation: state.operation, params: state.params, region: state.region,
      scripts: scripts, scriptIndex: index, authFlow: state.authFlow || '', userToken: state.userToken || ''
    });
  }

  function mapArtwork(attributes) {
    const art = attributes && attributes.artwork;
    if (!art || !art.url) return undefined;
    return String(art.url).replace(/\{w\}/g, '800').replace(/\{h\}/g, '800').replace(/\{f\}/g, 'jpg');
  }

  function mapTrack(item) {
    if (!item || !item.id || !item.attributes) return null;
    const a = item.attributes;
    const title = String(a.name || '').trim();
    if (!title) return null;
    const artists = [];
    const primaryArtist = String(a.artistName || '').trim();
    if (primaryArtist) artists.push(primaryArtist);
    else artists.push('未知歌手');
    const albumTitle = String(a.albumName || '').trim();
    const track = {
      trackId: String(item.id),
      title: title,
      artists: artists,
      durationMs: Math.max(0, Number(a.durationInMillis) || 0)
    };
    const artworkUrl = mapArtwork(a);
    if (artworkUrl) track.artworkUrl = artworkUrl;
    if (albumTitle) track.album = { title: albumTitle };
    if (a.isrc) track.isrc = String(a.isrc);
    if (String(a.contentRating || '').toLowerCase() === 'explicit') track.explicit = true;
    return track;
  }

  function mapAlbum(item) {
    if (!item || !item.id || !item.attributes) return null;
    const a = item.attributes;
    const title = String(a.name || '').trim();
    if (!title) return null;
    const album = { albumId: String(item.id), title: title };
    const artworkUrl = mapArtwork(a);
    if (artworkUrl) album.artworkUrl = artworkUrl;
    if (a.artistName) album.artists = [String(a.artistName)];
    if (Number(a.trackCount) > 0) album.trackCount = Number(a.trackCount);
    const description = a.editorialNotes && (a.editorialNotes.standard || a.editorialNotes.short);
    if (description) album.description = stripHtml(description);
    if (a.releaseDate) {
      const publishedAtMs = Date.parse(String(a.releaseDate));
      if (Number.isFinite(publishedAtMs)) album.publishedAtMs = publishedAtMs;
    }
    return album;
  }

  function mapArtist(item) {
    if (!item || !item.id || !item.attributes) return null;
    const a = item.attributes;
    const name = String(a.name || '').trim();
    if (!name) return null;
    const artist = { artistId: String(item.id), name: name };
    const artworkUrl = mapArtwork(a);
    if (artworkUrl) artist.artworkUrl = artworkUrl;
    const notes = a.editorialNotes && (a.editorialNotes.standard || a.editorialNotes.short);
    if (notes) artist.description = stripHtml(notes);
    return artist;
  }

  function mapPlaylist(item) {
    if (!item || !item.id || !item.attributes) return null;
    const a = item.attributes;
    const title = String(a.name || '').trim();
    if (!title) return null;
    const playlist = { playlistId: String(item.id), title: title };
    const artworkUrl = mapArtwork(a);
    if (artworkUrl) playlist.artworkUrl = artworkUrl;
    if (a.curatorName) {
      playlist.creatorName = String(a.curatorName);
      playlist.subtitle = String(a.curatorName);
    }
    const description = a.description && (a.description.standard || a.description.short);
    if (description) playlist.description = stripHtml(description);
    if (Number(a.trackCount) > 0) playlist.trackCount = Number(a.trackCount);
    return playlist;
  }

  function stripHtml(value) {
    return String(value).replace(/<br\s*\/?>/gi, '\n').replace(/<[^>]*>/g, ' ')
      .replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"').replace(/&#39;|&apos;/g, "'")
      .replace(/\s+/g, ' ').trim();
  }

  function mapItem(item, type) {
    if (type === 'songs') {
      const track = mapTrack(item);
      return track ? { type: 'track', track: track } : null;
    }
    if (type === 'albums') {
      const album = mapAlbum(item);
      return album ? { type: 'album', album: album } : null;
    }
    if (type === 'artists') {
      const artist = mapArtist(item);
      return artist ? { type: 'artist', artist: artist } : null;
    }
    if (type === 'playlists') {
      const playlist = mapPlaylist(item);
      return playlist ? { type: 'playlist', playlist: playlist } : null;
    }
    return null;
  }

  function rows(value) {
    return Array.isArray(value) ? value.filter(function (item) { return item && typeof item === 'object'; }) : [];
  }

  function pageResult(root, rawItems, mapper, params, state) {
    const items = rows(rawItems).map(mapper).filter(Boolean);
    const rawRows = rows(rawItems);
    const offset = boundedInteger(state.pageOffset, boundedInteger(params.offset, 0, 0, 1000000), 0, 1000000);
    const limit = boundedInteger(params.limit, 25, 1, 100);
    const fetchLimit = boundedInteger(state.fetchLimit, limit, 1, 100);
    const meta = root && root.meta;
    const total = meta && Number(meta.total);
    const hasMore = Number.isFinite(total) && total >= 0
      ? offset + rawRows.length < total
      : Boolean(root && root.links && root.links.next) || rawRows.length >= fetchLimit;
    const result = { items: items.slice(0, limit), hasMore: hasMore };
    if (hasMore && rawRows.length) result.nextCursor = String(offset + rawRows.length);
    return result;
  }

  function dataFirst(root) {
    return root && Array.isArray(root.data) && root.data.length ? root.data[0] : null;
  }

  function relatedAlbumId(song) {
    const albums = song && song.relationships && song.relationships.albums && song.relationships.albums.data;
    const album = Array.isArray(albums) && albums.find(function (item) {
      return item && typeof item.id === 'string' && item.id.length > 0 && item.id.length <= 2048;
    });
    return album ? album.id : '';
  }

  function extractMotionVideoUrl(item) {
    const editorial = item && item.attributes && item.attributes.editorialVideo;
    if (!editorial || typeof editorial !== 'object') return null;
    const names = ['motionDetailSquare', 'motionSquareVideo1x1', 'motionDetailTall', 'motionTallVideo3x4', 'motionTallVideo'];
    for (const name of names) {
      const candidate = editorial[name];
      const url = candidate && typeof candidate.video === 'string' ? candidate.video.trim() : '';
      if (/^https:\/\/[A-Za-z0-9.-]+\.mzstatic\.com\/[^\s"'<>]+\.m3u8(?:\?[^\s"'<>]*)?$/i.test(url) && url.length <= 4096) {
        return url;
      }
    }
    return null;
  }

  function chartRows(value) {
    if (Array.isArray(value)) return value.reduce(function (all, chart) {
      return all.concat(rows(chart && chart.data));
    }, []);
    return rows(value && value.data);
  }

  function mapGenre(item) {
    if (!item || !item.id || !item.attributes) return null;
    const title = String(item.attributes.name || '').trim();
    return title ? { id: String(item.id), title: title } : null;
  }

  function mapEditorialArtwork(attributes) {
    const editorial = attributes && attributes.editorialArtwork;
    if (editorial && typeof editorial === 'object') {
      const names = ['subscriptionHero', 'storeFlowcase', 'superHeroWide', 'bannerUber', 'originalFlowcase', 'contentTile'];
      for (const name of names) {
        const candidate = editorial[name];
        if (candidate && candidate.url) return mapArtwork({ artwork: candidate });
      }
    }
    return mapArtwork(attributes);
  }

  function radioStation(item) {
    const type = String(item && item.type || '');
    const id = String(item && item.id || '');
    const attributes = item && item.attributes;
    if (!id || !attributes) return null;
    const title = String(attributes.name || attributes.title || '').trim();
    if (!title) return null;
    const notes = attributes.editorialNotes || {};
    const description = attributes.description || {};
    const note = String(notes.short || notes.standard || description.standard || '').trim();
    const station = {
      id: id,
      contentType: type === 'playlists' || type === 'albums' ? type : 'stations',
      resourceId: id,
      title: title,
      subtitle: type === 'playlists'
        ? String(attributes.curatorName || note || 'Apple Music 广播')
        : type === 'albums'
          ? String(attributes.artistName || 'Apple Music')
          : String(note || attributes.mediaKind || 'Apple Music 电台'),
      artworkUrl: mapEditorialArtwork(attributes) || '',
      editorialNote: note,
      isLive: Boolean(attributes.isLive)
    };
    return station;
  }

  function parseRadioEditorial(root) {
    const grouping = rows(root && root.data)[0];
    const tab = rows(grouping && grouping.relationships && grouping.relationships.tabs &&
      grouping.relationships.tabs.data)[0];
    const children = rows(tab && tab.relationships && tab.relationships.children &&
      tab.relationships.children.data);
    return children.map(function (child) {
      const attributes = child && child.attributes;
      const title = String(attributes && (attributes.name || attributes.title) || '').trim();
      if (!title) return null;
      const relationships = child.relationships || {};
      const direct = rows(relationships.contents && relationships.contents.data);
      const nested = rows(relationships.children && relationships.children.data).reduce(function (all, entry) {
        return all.concat(rows(entry && entry.relationships && entry.relationships.contents &&
          entry.relationships.contents.data));
      }, []);
      const stations = direct.concat(nested).map(radioStation).filter(Boolean);
      const unique = [];
      const seen = new Set();
      stations.forEach(function (station) {
        if (!seen.has(station.id)) { seen.add(station.id); unique.push(station); }
      });
      return unique.length ? {
        id: String(child.id || title), title: title, stations: unique
      } : null;
    }).filter(Boolean);
  }

  function parseRadioSearch(root) {
    const results = root && root.results || {};
    const stations = rows(results.stations && results.stations.data).map(radioStation).filter(Boolean);
    const playlists = rows(results.playlists && results.playlists.data).map(radioStation).filter(Boolean);
    const sections = [];
    if (stations.length) sections.push({ id: 'am-stations', title: 'Apple Music 电台', stations: stations });
    if (playlists.length) sections.push({ id: 'am-radio-shows', title: '精选广播节目', stations: playlists });
    return sections;
  }

  function editorialRows(item, relationship) {
    return rows(item && item.relationships && item.relationships[relationship] &&
      item.relationships[relationship].data);
  }

  function editorialDescendants(item, relationship) {
    const result = [];
    const pending = editorialRows(item, relationship).map(function (node) { return { node: node, depth: 0 }; });
    while (pending.length && result.length < 256) {
      const current = pending.shift();
      result.push(current.node);
      if (current.depth >= 6) continue;
      editorialRows(current.node, relationship).forEach(function (node) {
        pending.push({ node: node, depth: current.depth + 1 });
      });
    }
    return result;
  }

  function editorialContents(item) {
    const direct = editorialRows(item, 'contents');
    if (direct.length) return direct;
    return editorialDescendants(item, 'children').reduce(function (all, child) {
      return all.concat(editorialRows(child, 'contents'));
    }, []);
  }

  function parseEditorialFeed(root, categories) {
    const grouping = dataFirst(root);
    const tabs = editorialRows(grouping, 'tabs');
    const children = tabs.reduce(function (all, tab) {
      return all.concat(editorialDescendants(tab, 'children'));
    }, []);
    const sections = [];
    const featured = children.find(function (child) {
      return String(child.attributes && child.attributes.editorialElementKind) === '316';
    });

    if (featured) {
      const featuredCards = editorialDescendants(featured, 'children');
      for (const card of featuredCards) {
        const content = editorialContents(card)[0];
        if (!content || content.type !== 'playlists') continue;
        const playlist = mapPlaylist(content);
        if (!playlist) continue;
        const attributes = content.attributes || {};
        playlist.artworkUrl = mapEditorialArtwork(attributes) || playlist.artworkUrl;
        const note = attributes.editorialNotes &&
          (attributes.editorialNotes.short || attributes.editorialNotes.standard);
        if (note) playlist.description = stripHtml(note);
        playlist.subtitle = playlist.creatorName || 'Apple Music';
        sections.push({ id: 'apple-music-editorial-featured', title: '精选', subtitle: '来自 Apple Music',
          layout: 'hero', items: [{ type: 'playlist', playlist: playlist }] });
        break;
      }
    }

    children.forEach(function (child, index) {
      const attributes = child.attributes || {};
      const kind = String(attributes.editorialElementKind || '');
      if (kind !== '326' && kind !== '327') return;
      const title = String(attributes.name || attributes.title || '').trim();
      const contents = editorialContents(child);
      const groups = { playlists: [], songs: [], albums: [] };
      contents.forEach(function (content) {
        const type = String(content && content.type || '');
        if (!groups[type]) return;
        const mapped = mapItem(content, type);
        if (!mapped) return;
        const key = type === 'songs' ? 'track' : type === 'playlists' ? 'playlist' : 'album';
        mapped[key].artworkUrl = mapEditorialArtwork(content.attributes || {}) || mapped[key].artworkUrl;
        groups[type].push(mapped);
      });
      if (groups.playlists.length) sections.push({ id: 'apple-music-editorial-playlists-' + index,
        title: title || '精选歌单', subtitle: '来自 Apple Music', layout: 'playlists', items: groups.playlists });
      if (groups.albums.length) sections.push({ id: 'apple-music-editorial-albums-' + index,
        title: '瞩目之星', subtitle: title && title !== '瞩目之星' ? title : '来自 Apple Music',
        layout: 'albums', items: groups.albums });
      if (groups.songs.length) sections.push({ id: 'apple-music-editorial-songs-' + index,
        title: title || '编辑精选', subtitle: '来自 Apple Music', layout: 'tracks', items: groups.songs });
    });
    return { sections: sections, categories: categories || [], hasMore: false };
  }

  function lyricText(attrs) {
    const ttml = String(attrs.ttml || '');
    const lines = [];
    const paragraph = /<p\b([^>]*)>([\s\S]*?)<\/p>/gi;
    let match;
    while ((match = paragraph.exec(ttml)) !== null) {
      const begin = /(?:^|\s)begin\s*=\s*["']([^"']+)["']/i.exec(match[1]);
      if (!begin) continue;
      const raw = begin[1].trim();
      let milliseconds = null;
      const clock = /^(?:(\d+):)?(\d+):(\d+(?:[.,]\d+)?)(?:s)?$/.exec(raw);
      if (clock) {
        const hours = Number(clock[1] || 0);
        const minutes = Number(clock[2] || 0);
        const seconds = Number(clock[3].replace(',', '.'));
        milliseconds = Math.floor(((hours * 3600 + minutes * 60) + seconds) * 1000);
      } else {
        const secondsOnly = /^(\d+(?:[.,]\d+)?)s$/.exec(raw);
        if (secondsOnly) milliseconds = Math.floor(Number(secondsOnly[1].replace(',', '.')) * 1000);
      }
      if (milliseconds === null || !Number.isFinite(milliseconds)) continue;
      const text = stripHtml(match[2]);
      if (!text) continue;
      const minutes = Math.floor(milliseconds / 60000);
      const seconds = (milliseconds % 60000) / 1000;
      lines.push('[' + String(minutes).padStart(2, '0') + ':' + seconds.toFixed(2).padStart(5, '0') + ']' + text);
    }
    if (lines.length) return lines.join('\n');
    const plain = String(attrs.text || '').trim();
    return plain;
  }

  function parseApiResult(operation, root, state) {
    const params = state.params || {};
    if (operation === 'catalog.search') {
      const result = root && root.results && root.results[state.resultType];
      return pageResult(result, result && result.data, function (item) { return mapItem(item, state.resultType); }, params, state);
    }
    if (operation === 'radio.sections') {
      return { sections: state.apiStep === 'search' ? parseRadioSearch(root) : parseRadioEditorial(root) };
    }
    if (operation === 'catalog.track') {
      const item = dataFirst(root);
      return item ? mapTrack(item) : null;
    }
    if (operation === 'album.get') {
      const item = dataFirst(root);
      return item ? mapAlbum(item) : null;
    }
    if (operation === 'playlist.get') {
      const item = dataFirst(root);
      return item ? mapPlaylist(item) : null;
    }
    if (operation === 'artist.get') {
      const item = dataFirst(root);
      return item ? mapArtist(item) : null;
    }
    if (operation === 'album.tracks' || operation === 'artist.tracks' || operation === 'playlist.tracks') {
      return pageResult(root, root && root.data, mapTrack, params, state);
    }
    if (operation === 'artist.albums') return pageResult(root, root && root.data, mapAlbum, params, state);
    if (operation === 'feed.home' || operation === 'feed.discover') {
      const charts = root && root.results;
      const playlists = chartRows(charts && charts.playlists).map(mapPlaylist).filter(Boolean);
      const tracks = chartRows(charts && charts.songs).map(mapTrack).filter(Boolean);
      const albums = chartRows(charts && charts.albums).map(mapAlbum).filter(Boolean);
      const discovery = operation === 'feed.discover';
      const sections = [];
      if (playlists.length) sections.push({
        id: 'apple-music-chart-playlists', title: discovery ? '精选' : '专属精选推荐',
        subtitle: '来自 Apple Music', layout: discovery ? 'playlists' : 'hero',
        items: playlists.map(function (playlist) { return { type: 'playlist', playlist: playlist }; })
      });
      if (tracks.length) sections.push({
        id: 'apple-music-chart-songs', title: discovery ? '热门歌曲' : '为你推荐',
        subtitle: discovery ? undefined : '新歌', layout: 'tracks',
        items: tracks.map(function (track) { return { type: 'track', track: track }; })
      });
      if (albums.length) sections.push({
        id: 'apple-music-chart-albums', title: discovery ? '瞩目之星' : '热门专辑', layout: 'albums',
        items: albums.map(function (album) { return { type: 'album', album: album }; })
      });
      return { sections: sections, categories: discovery ? rows(state.categories) : [], hasMore: false };
    }
    if (operation === 'lyrics.get') {
      const song = dataFirst(root);
      const lyricRows = song && song.relationships && song.relationships.lyrics && song.relationships.lyrics.data;
      const attrs = rows(lyricRows)[0] && rows(lyricRows)[0].attributes;
      if (!attrs) return null;
      const text = lyricText(attrs);
      return text ? { text: text } : null;
    }
    return { error: 'UNSUPPORTED' };
  }

  function failed(response) {
    if (!response || response.error) return { error: response && response.error === 'TIMEOUT' ? 'TIMEOUT' : 'NETWORK' };
    const status = Number(response.status || 0);
    if (status === 401 || status === 403) return { error: 'AUTH_EXPIRED' };
    if (status === 404) return { error: 'NOT_FOUND' };
    if (status < 200 || status >= 300) return { error: 'NETWORK' };
    return null;
  }

  function discoverChartsFallback(state, context) {
    const token = state.customToken
      ? String((context.config && context.config.developerToken) || '').trim()
      : String(state.publicToken || '');
    return token ? startApi(state.operation, state.params, state.region, token, state.customToken, 'charts', state.categories)
      : { error: 'AUTH_EXPIRED' };
  }

  globalThis.sourcePlugin = {
    'account.get': accountGet,
    'collection.saved': collectionSaved,
    'collection.save': collectionSave,
    'catalog.search': function (params, context) { return begin('catalog.search', params, context); },
    'catalog.track': function (params, context) { return begin('catalog.track', params, context); },
    'lyrics.get': function (params, context) { return begin('lyrics.get', params, context); },
    'feed.home': function (params, context) { return begin('feed.home', params, context); },
    'feed.discover': function (params, context) { return begin('feed.discover', params, context); },
    'album.get': function (params, context) { return begin('album.get', params, context); },
    'album.tracks': function (params, context) { return begin('album.tracks', params, context); },
    'artist.get': function (params, context) { return begin('artist.get', params, context); },
    'artist.tracks': function (params, context) { return begin('artist.tracks', params, context); },
    'artist.albums': function (params, context) { return begin('artist.albums', params, context); },
    'playlist.get': function (params, context) { return begin('playlist.get', params, context); },
    'playlist.tracks': function (params, context) { return begin('playlist.tracks', params, context); },
    'feature.invoke': featureInvoke,
    onResponse: function (operation, response, state, context) {
      const issue = failed(response);
      if (issue) {
        const editorialUnavailable = state && state.phase === 'api' && state.operation === 'feed.discover' &&
          state.apiStep === 'editorial' && ['NETWORK', 'TIMEOUT', 'NOT_FOUND'].indexOf(issue.error) >= 0;
        const radioUnavailable = state && state.phase === 'api' && state.operation === 'radio.sections' &&
          state.apiStep === 'editorial' && ['NETWORK', 'TIMEOUT', 'NOT_FOUND'].indexOf(issue.error) >= 0;
        if (editorialUnavailable) return discoverChartsFallback(state, context);
        if (radioUnavailable) {
          const token = state.customToken
            ? String((context.config && context.config.developerToken) || '').trim()
            : String(state.publicToken || '');
          return token ? startApi('radio.sections', {}, state.region, token, state.customToken, 'search') : issue;
        }
        return issue;
      }
      if (state.phase === 'web-home') {
        const inlineToken = PUBLIC_TOKEN_RE.exec(String(response.body || ''));
        if (inlineToken) return state.authFlow
          ? requestUserStorefront(inlineToken[0], state.userToken, state.authFlow, state.region)
          : startApi(state.operation, state.params, state.region, inlineToken[0], false);
        const scripts = [];
        let match;
        SCRIPT_RE.lastIndex = 0;
        const html = String(response.body || '');
        while ((match = SCRIPT_RE.exec(html)) !== null && scripts.length < 2) {
          if (scripts.indexOf(match[1]) < 0) scripts.push(match[1]);
        }
        return nextScript(state, scripts, 0);
      }
      if (state.phase === 'web-script') {
        const tokenMatch = PUBLIC_TOKEN_RE.exec(String(response.body || ''));
        if (tokenMatch) return state.authFlow
          ? requestUserStorefront(tokenMatch[0], state.userToken, state.authFlow, state.region)
          : startApi(state.operation, state.params, state.region, tokenMatch[0], false);
        return nextScript(state, state.scripts || [], Number(state.scriptIndex || 0) + 1);
      }
      if (state.phase === 'user-api') {
        let root;
        try { root = JSON.parse(String(response.body || '')); }
        catch (_) { return { error: 'INVALID_RESPONSE' }; }
        const storefrontData = dataFirst(root);
        if (!storefrontData || !storefrontData.id) return { error: 'AUTH_EXPIRED' };
        const accountStorefront = normalizeStorefront(storefrontData.id);
        const catalogStorefront = normalizeStorefront(state.catalogStorefront);
        const statusText = accountVerificationText(accountStorefront, catalogStorefront);
        if (state.authFlow === 'login') return {
          result: { authenticated: true, statusText: statusText },
          storage: Object.assign({}, context.storage || {}, { musicUserToken: state.userToken })
        };
        if (state.authFlow === 'account') return {
          accountId: 'apple-music-user', displayName: 'Apple Music', statusText: statusText
        };
        return { error: 'INVALID_RESPONSE' };
      }
      if (state.phase === 'api') {
        let root;
        try { root = JSON.parse(String(response.body || '')); }
        catch (_) {
          return state.operation === 'feed.discover' && state.apiStep === 'editorial'
            ? discoverChartsFallback(state, context) : { error: 'INVALID_RESPONSE' };
        }
        if (state.operation === 'artwork.motion') {
          if (state.apiStep === 'catalog') {
            const albumId = relatedAlbumId(dataFirst(root));
            if (!albumId) return null;
            const token = state.customToken
              ? String((context.config && context.config.developerToken) || '').trim()
              : String(state.publicToken || '');
            if (!token) return { error: 'AUTH_EXPIRED' };
            return startApi('artwork.motion', { albumId: albumId }, state.region, token, state.customToken, 'motion');
          }
          if (state.apiStep === 'motion') return extractMotionVideoUrl(dataFirst(root));
          return null;
        }
        if (state.operation === 'feed.discover' && state.apiStep === 'genres') {
          const categories = rows(root && root.data).map(mapGenre).filter(Boolean);
          const token = state.customToken
            ? String((context.config && context.config.developerToken) || '').trim()
            : String(state.publicToken || '');
          if (!token) return { error: 'AUTH_EXPIRED' };
          if (/^\d{1,8}$/.test(String(state.params && state.params.categoryId || ''))) {
            return startApi(state.operation, state.params, state.region, token, state.customToken, 'charts', categories);
          }
          return startApi(state.operation, state.params, state.region, token, state.customToken, 'editorial', categories);
        }
        if (state.operation === 'feed.discover' && state.apiStep === 'editorial') {
          const feed = parseEditorialFeed(root, state.categories);
          if (feed.sections.length) return feed;
          return discoverChartsFallback(state, context);
        }
        if (state.operation === 'radio.sections' && state.apiStep === 'editorial') {
          const sections = parseRadioEditorial(root);
          if (sections.length) return { sections: sections };
          const token = state.customToken
            ? String((context.config && context.config.developerToken) || '').trim()
            : String(state.publicToken || '');
          return token ? startApi('radio.sections', {}, state.region, token, state.customToken, 'search') : { sections: [] };
        }
        return parseApiResult(state.operation || operation, root, state);
      }
      return { error: 'INVALID_RESPONSE' };
    }
  };
})();
