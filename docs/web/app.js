(() => {
  'use strict';

  const CINEMETA = 'https://v3-cinemeta.strem.io';
  const STORAGE_CFG = 'glassplayer_web_cfg_v1';
  const STORAGE_LIBRARY = 'glassplayer_web_library_v1';
  const STORAGE_HISTORY = 'glassplayer_web_history_v1';

  const state = {
    tab: 'home',
    searchType: 'all',
    searchRaw: [],
    heroItem: null,
    activeMeta: null,
    activeSeason: 1,
    activeEpisode: 1,
    activeStreams: [],
    cfg: loadConfig(),
    library: loadJson(STORAGE_LIBRARY, []),
    history: loadJson(STORAGE_HISTORY, [])
  };

  function loadJson(key, fallback) {
    try {
      const raw = localStorage.getItem(key);
      return raw ? JSON.parse(raw) : fallback;
    } catch (_) {
      return fallback;
    }
  }

  function saveJson(key, val) {
    try { localStorage.setItem(key, JSON.stringify(val)); } catch (_) {}
  }

  function loadConfig() {
    const saved = loadJson(STORAGE_CFG, {});
    return {
      player: saved.player || 'outplayer',
      addons: Array.isArray(saved.addons) ? saved.addons : []
    };
  }

  function normalizeAddonUrl(raw) {
    let s = String(raw || '').trim();
    if (!s) return null;
    if (/^stremio:\/\//i.test(s)) s = 'https://' + s.slice(10);
    if (!/^https?:\/\//i.test(s)) s = 'https://' + s;
    s = s.replace(/\/manifest\.json(\?.*)?$/i, '').replace(/\/+$/, '');
    try {
      const u = new URL(s);
      if (u.protocol !== 'http:' && u.protocol !== 'https:') return null;
      return u.origin + u.pathname.replace(/\/+$/, '');
    } catch (_) {
      return null;
    }
  }

  function esc(str) {
    return String(str || '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;')
      .replace(/'/g, '&#39;');
  }

  let toastTimer = null;
  function showToast(msg) {
    const el = document.getElementById('toast');
    if (!el) return;
    el.textContent = msg;
    el.classList.add('show');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.classList.remove('show'), 2600);
  }

  function updateSetupIndicators() {
    const needsSetup = state.cfg.addons.length === 0;
    document.getElementById('setup_dot').classList.toggle('hidden', !needsSetup);
    document.getElementById('setup_banner').classList.toggle('hidden', !needsSetup);
  }

  // --- Navigation ---
  function switchTab(tab) {
    state.tab = tab;
    document.querySelectorAll('.nav-pill[data-tab]').forEach(btn => {
      btn.classList.toggle('active', btn.dataset.tab === tab);
    });
    document.getElementById('tab_home').classList.toggle('hidden', tab !== 'home');
    document.getElementById('tab_search').classList.toggle('hidden', tab !== 'search');
    document.getElementById('tab_library').classList.toggle('hidden', tab !== 'library');
    if (tab === 'library') renderLibrary();
    if (tab === 'search') {
      const inp = document.getElementById('search_input');
      if (inp) setTimeout(() => inp.focus(), 60);
    }
    window.scrollTo({ top: 0, behavior: 'instant' });
  }

  // --- Watchlist & History ---
  function isInLibrary(id) {
    return state.library.some(x => x.id === id);
  }

  function toggleLibrary(item) {
    if (!item || !item.id) return;
    if (isInLibrary(item.id)) {
      state.library = state.library.filter(x => x.id !== item.id);
      showToast(`Removed "${item.name}" from Library`);
    } else {
      state.library.unshift({
        id: item.id,
        type: item.type,
        name: item.name,
        poster: item.poster || '',
        background: item.background || '',
        year: item.year || '',
        imdbRating: item.imdbRating || '',
        description: item.description || ''
      });
      state.library = state.library.slice(0, 120);
      showToast(`Saved "${item.name}" to Library`);
    }
    saveJson(STORAGE_LIBRARY, state.library);
    syncLibraryButtons();
    if (state.tab === 'library') renderLibrary();
  }

  function syncLibraryButtons() {
    if (state.heroItem) {
      const btn = document.getElementById('hero_watchlist');
      if (btn) btn.textContent = isInLibrary(state.heroItem.id) ? '✓ In Library' : '+ Library';
    }
    if (state.activeMeta) {
      const btn = document.getElementById('detail_watchlist');
      if (btn) btn.textContent = isInLibrary(state.activeMeta.id) ? '✓ In Library' : '+ Library';
    }
  }

  function recordHistory(meta, epLabel) {
    if (!meta || !meta.id) return;
    state.history = state.history.filter(x => x.id !== meta.id);
    state.history.unshift({
      id: meta.id,
      type: meta.type,
      name: meta.name,
      poster: meta.poster || '',
      background: meta.background || '',
      year: meta.year || '',
      imdbRating: meta.imdbRating || '',
      description: meta.description || '',
      epLabel: epLabel || ''
    });
    state.history = state.history.slice(0, 24);
    saveJson(STORAGE_HISTORY, state.history);
    renderContinueRow();
  }

  function renderContinueRow() {
    const sec = document.getElementById('sec_continue');
    const row = document.getElementById('row_continue');
    if (!state.history.length) {
      sec.classList.add('hidden');
      return;
    }
    sec.classList.remove('hidden');
    renderCards(row, state.history);
  }

  function renderLibrary() {
    const grid = document.getElementById('library_grid');
    const empty = document.getElementById('library_empty');
    if (!state.library.length) {
      grid.innerHTML = '';
      empty.classList.remove('hidden');
      return;
    }
    empty.classList.add('hidden');
    renderCards(grid, state.library);
  }

  // --- Card & Hero Rendering ---
  function cardHtml(item) {
    const year = item.year || (item.releaseInfo ? String(item.releaseInfo).slice(0, 4) : '');
    const rating = item.imdbRating ? `★ ${item.imdbRating}` : '';
    const sub = [year, item.epLabel || rating].filter(Boolean).join(' · ');
    const poster = item.poster || '';
    const badge = item.type === 'series' ? 'TV' : '';
    return `
      <article class="card" data-id="${esc(item.id)}" data-type="${esc(item.type)}">
        <div class="card-poster-wrap">
          ${poster ? `<img class="card-poster" src="${esc(poster)}" alt="${esc(item.name)}" loading="lazy">` : ''}
          ${badge ? `<span class="card-badge">${badge}</span>` : ''}
        </div>
        <div class="card-title">${esc(item.name)}</div>
        <div class="card-meta">${esc(sub)}</div>
      </article>
    `;
  }

  function renderCards(container, items) {
    container.innerHTML = items.map(cardHtml).join('');
    container.querySelectorAll('.card').forEach((el, idx) => {
      el.addEventListener('click', () => openDetail(items[idx]));
    });
  }

  function setHero(item) {
    if (!item) return;
    state.heroItem = item;
    const bg = item.background || item.poster || '';
    document.getElementById('hero_bg').style.backgroundImage = bg ? `url("${bg}")` : 'none';
    const year = item.year || (item.releaseInfo ? String(item.releaseInfo).slice(0, 4) : '');
    const rating = item.imdbRating ? `★ ${item.imdbRating}` : '';
    const kind = item.type === 'series' ? 'Featured Series' : 'Featured Film';
    document.getElementById('hero_eyebrow').textContent = [kind, year, rating].filter(Boolean).join(' · ');
    document.getElementById('hero_title').textContent = item.name || 'GlassPlayer';
    document.getElementById('hero_overview').textContent = item.description || '';
    syncLibraryButtons();
  }

  // --- Cinemeta API ---
  async function fetchCatalog(type, catalog) {
    const res = await fetch(`${CINEMETA}/catalog/${type}/${catalog}.json`);
    if (!res.ok) throw new Error(`Catalog HTTP ${res.status}`);
    const data = await res.json();
    return (data.metas || []).filter(m => m && m.id && m.poster).slice(0, 24).map(m => ({
      id: m.imdb_id || m.id,
      type: m.type || type,
      name: m.name || 'Untitled',
      poster: m.poster || '',
      background: m.background || '',
      year: m.releaseInfo ? String(m.releaseInfo).slice(0, 4) : '',
      imdbRating: m.imdbRating || '',
      description: m.description || ''
    }));
  }

  async function fetchMeta(type, id) {
    const res = await fetch(`${CINEMETA}/meta/${type}/${encodeURIComponent(id)}.json`);
    if (!res.ok) return null;
    const data = await res.json();
    return data.meta || null;
  }

  async function loadHome() {
    renderContinueRow();
    try {
      const [movies, series, topMovies, topSeries] = await Promise.all([
        fetchCatalog('movie', 'top'),
        fetchCatalog('series', 'top'),
        fetchCatalog('movie', 'imdbRating'),
        fetchCatalog('series', 'imdbRating')
      ]);
      if (movies.length) setHero(movies[0]);
      renderCards(document.getElementById('row_movies'), movies);
      renderCards(document.getElementById('row_series'), series);
      renderCards(document.getElementById('row_top_movies'), topMovies);
      renderCards(document.getElementById('row_top_series'), topSeries);
    } catch (e) {
      showToast('Could not load catalog — check your internet connection.');
    }
  }

  // --- Search ---
  async function runSearch(query) {
    const clean = query.trim();
    const status = document.getElementById('search_status');
    const grid = document.getElementById('search_results');
    document.getElementById('btn_search_clear').classList.toggle('hidden', !clean);
    if (!clean) {
      state.searchRaw = [];
      status.textContent = '';
      grid.innerHTML = '';
      return;
    }
    status.textContent = `Searching "${clean}"…`;
    try {
      const q = encodeURIComponent(clean);
      const [mRes, sRes] = await Promise.allSettled([
        fetch(`${CINEMETA}/catalog/movie/top/search=${q}.json`).then(r => r.json()),
        fetch(`${CINEMETA}/catalog/series/top/search=${q}.json`).then(r => r.json())
      ]);
      const merged = [];
      const seen = new Set();
      const pushList = (list, fallbackType) => {
        for (const m of (list || [])) {
          const id = m.imdb_id || m.id;
          if (!id || seen.has(id)) continue;
          seen.add(id);
          merged.push({
            id,
            type: m.type || fallbackType,
            name: m.name || 'Untitled',
            poster: m.poster || '',
            background: m.background || '',
            year: m.releaseInfo ? String(m.releaseInfo).slice(0, 4) : '',
            imdbRating: m.imdbRating || '',
            description: m.description || ''
          });
        }
      };
      if (mRes.status === 'fulfilled') pushList(mRes.value.metas, 'movie');
      if (sRes.status === 'fulfilled') pushList(sRes.value.metas, 'series');
      state.searchRaw = merged;
      renderSearchResults(clean);
    } catch (_) {
      status.textContent = 'Search failed. Try again.';
    }
  }

  function renderSearchResults(queryLabel) {
    const filtered = state.searchType === 'all'
      ? state.searchRaw
      : state.searchRaw.filter(x => x.type === state.searchType);
    const status = document.getElementById('search_status');
    const grid = document.getElementById('search_results');
    if (!filtered.length) {
      status.textContent = queryLabel ? `No results for "${queryLabel}".` : '';
      grid.innerHTML = '';
      return;
    }
    status.textContent = `${filtered.length} results`;
    renderCards(grid, filtered);
  }

  // --- Detail & Streams ---
  async function openDetail(item) {
    const modal = document.getElementById('detail_modal');
    modal.classList.remove('hidden');
    document.body.style.overflow = 'hidden';

    state.activeMeta = { ...item };
    state.activeStreams = [];
    renderDetailHeader(state.activeMeta);
    document.getElementById('episode_controls').classList.add('hidden');
    document.getElementById('stream_list').innerHTML = '';
    document.getElementById('streams_status').textContent = 'Loading details & streams…';

    const full = await fetchMeta(item.type, item.id).catch(() => null);
    if (full) {
      state.activeMeta = {
        ...state.activeMeta,
        name: full.name || item.name,
        poster: full.poster || item.poster,
        background: full.background || item.background,
        year: full.releaseInfo ? String(full.releaseInfo).slice(0, 4) : item.year,
        imdbRating: full.imdbRating || item.imdbRating,
        description: full.description || item.description,
        genres: full.genres || [],
        runtime: full.runtime || '',
        videos: full.videos || []
      };
      renderDetailHeader(state.activeMeta);
    }

    if (state.activeMeta.type === 'series' && Array.isArray(state.activeMeta.videos) && state.activeMeta.videos.length) {
      setupEpisodeSelectors(state.activeMeta.videos);
    } else {
      loadStreamsForActive();
    }
  }

  function renderDetailHeader(meta) {
    const bg = meta.background || meta.poster || '';
    document.getElementById('detail_hero').style.backgroundImage = bg ? `url("${bg}")` : 'none';
    document.getElementById('detail_title').textContent = meta.name || '';
    const bits = [
      meta.year,
      meta.runtime,
      meta.imdbRating ? `★ ${meta.imdbRating}` : '',
      Array.isArray(meta.genres) ? meta.genres.slice(0, 3).join(' · ') : ''
    ].filter(Boolean);
    document.getElementById('detail_meta').textContent = bits.join(' · ');
    document.getElementById('detail_overview').textContent = meta.description || '';
    syncLibraryButtons();
  }

  function setupEpisodeSelectors(videos) {
    const controls = document.getElementById('episode_controls');
    const seasonSel = document.getElementById('season_select');
    const epSel = document.getElementById('episode_select');

    const seasons = [...new Set(videos.map(v => Number(v.season)).filter(n => n > 0))].sort((a, b) => a - b);
    if (!seasons.length) {
      controls.classList.add('hidden');
      loadStreamsForActive();
      return;
    }
    controls.classList.remove('hidden');
    state.activeSeason = seasons[0];
    seasonSel.innerHTML = seasons.map(s => `<option value="${s}">Season ${s}</option>`).join('');

    const fillEpisodes = (seasonNum) => {
      const eps = videos
        .filter(v => Number(v.season) === seasonNum && Number(v.episode) > 0)
        .sort((a, b) => Number(a.episode) - Number(b.episode));
      epSel.innerHTML = eps.map(e =>
        `<option value="${e.episode}">E${e.episode}${e.title ? ' · ' + esc(e.title) : ''}</option>`
      ).join('');
      state.activeEpisode = eps.length ? Number(eps[0].episode) : 1;
      loadStreamsForActive();
    };

    seasonSel.onchange = () => {
      state.activeSeason = Number(seasonSel.value);
      fillEpisodes(state.activeSeason);
    };
    epSel.onchange = () => {
      state.activeEpisode = Number(epSel.value);
      loadStreamsForActive();
    };
    fillEpisodes(state.activeSeason);
  }

  function parseStreamInfo(rawStream, addonHost) {
    const text = [rawStream.name, rawStream.title, rawStream.description, rawStream.behaviorHints && rawStream.behaviorHints.filename]
      .filter(Boolean).join(' ');
    const upper = text.toUpperCase();
    const is4k = /2160P|4K|UHD/.test(upper);
    const is1080 = !is4k && /1080P|FHD/.test(upper);
    const is720 = !is4k && !is1080 && /720P/.test(upper);
    const res = is4k ? '4K' : is1080 ? '1080p' : is720 ? '720p' : 'HD';
    const isDv = /DOLBY\s*VISION|\bDV\b|DOVI/.test(upper);
    const isHdr = /HDR10|HDR/.test(upper);
    const isAtmos = /ATMOS|TRUEHD|DTS-HD/.test(upper);
    const sizeMatch = text.match(/(\d+(?:\.\d+)?)\s*(GB|MB)/i);
    const sizeLabel = sizeMatch ? `${sizeMatch[1]} ${sizeMatch[2].toUpperCase()}` : '';
    const isUncached = /⏳|DOWNLOADING|UNCACHED|NOT CACHED/i.test(text);
    const isInstant = !isUncached && /⚡|\[RD\+\]|\[TB\+\]|\[AD\+\]|\[PM\+\]|CACHED|INSTANT/i.test(text);
    const playableUrl = rawStream.url && /^https?:\/\//i.test(rawStream.url) ? rawStream.url : null;

    let score = 0;
    if (playableUrl) score += 1000;
    if (isInstant) score += 400;
    if (isUncached) score -= 600;
    if (is4k) score += 300;
    else if (is1080) score += 180;
    if (isHdr) score += 40;
    if (isDv) score += 30;
    if (isAtmos) score += 20;

    return {
      url: playableUrl,
      title: (rawStream.behaviorHints && rawStream.behaviorHints.filename) ||
        (rawStream.title || rawStream.description || rawStream.name || 'Direct Stream').split('\n')[0],
      res,
      is4k,
      isHdr: isHdr || isDv,
      hdrLabel: isDv && isHdr ? 'DV · HDR' : isDv ? 'DV' : isHdr ? 'HDR' : '',
      isAtmos,
      sizeLabel,
      isInstant,
      isUncached,
      source: addonHost,
      score
    };
  }

  async function loadStreamsForActive() {
    const meta = state.activeMeta;
    const status = document.getElementById('streams_status');
    const listEl = document.getElementById('stream_list');
    listEl.innerHTML = '';
    state.activeStreams = [];

    if (!state.cfg.addons.length) {
      status.innerHTML = 'No Addon Links configured yet. Tap <strong>Setup</strong> at the top to paste your Stremio addon link.';
      return;
    }

    const epSuffix = meta.type === 'series' ? `:${state.activeSeason}:${state.activeEpisode}` : '';
    const path = `/stream/${meta.type}/${encodeURIComponent(meta.id + epSuffix)}.json`;
    status.textContent = `Checking ${state.cfg.addons.length} addon${state.cfg.addons.length > 1 ? 's' : ''} in parallel…`;

    const results = await Promise.allSettled(
      state.cfg.addons.map(async (baseUrl) => {
        const host = new URL(baseUrl).hostname.replace(/^www\./, '').split('.')[0];
        const resp = await fetch(`${baseUrl}${path}`);
        if (!resp.ok) return [];
        const json = await resp.json();
        return (json.streams || []).map(s => parseStreamInfo(s, host));
      })
    );

    const all = [];
    const seenUrls = new Set();
    for (const r of results) {
      if (r.status !== 'fulfilled') continue;
      for (const s of r.value) {
        if (!s.url) continue;
        if (seenUrls.has(s.url)) continue;
        seenUrls.add(s.url);
        all.push(s);
      }
    }

    all.sort((a, b) => b.score - a.score);
    state.activeStreams = all;

    if (!all.length) {
      status.textContent = 'No direct playable streams found. Make sure your addon link has Real-Debrid / TorBox configured inside the addon.';
      return;
    }

    const playerName = playerLabel(state.cfg.player);
    status.textContent = `${all.length} stream${all.length > 1 ? 's' : ''} ready · Tap to open in ${playerName}`;

    listEl.innerHTML = all.slice(0, 24).map((s, idx) => `
      <div class="stream-row">
        <div class="stream-info">
          <div class="stream-badges">
            <span class="s-badge ${s.is4k ? 'uhd' : ''}">${esc(s.res)}</span>
            ${s.hdrLabel ? `<span class="s-badge hdr">${esc(s.hdrLabel)}</span>` : ''}
            ${s.isAtmos ? `<span class="s-badge">Atmos</span>` : ''}
            ${s.sizeLabel ? `<span class="s-badge">${esc(s.sizeLabel)}</span>` : ''}
            ${s.isUncached ? `<span class="s-badge warn">Caching</span>` : `<span class="s-badge ready">Instant</span>`}
            <span class="s-badge">${esc(s.source)}</span>
          </div>
          <div class="stream-name">${esc(s.title)}</div>
        </div>
        <div class="stream-actions">
          <button type="button" class="btn ghost small" data-copy="${idx}">Copy</button>
          <button type="button" class="btn primary small" data-play="${idx}">▶ Play</button>
        </div>
      </div>
    `).join('');

    listEl.querySelectorAll('[data-play]').forEach(btn => {
      btn.addEventListener('click', () => playStream(all[Number(btn.dataset.play)]));
    });
    listEl.querySelectorAll('[data-copy]').forEach(btn => {
      btn.addEventListener('click', () => copyUrl(all[Number(btn.dataset.copy)].url));
    });
  }

  function playerLabel(key) {
    return {
      outplayer: 'Outplayer',
      vlc: 'VLC',
      infuse: 'Infuse',
      copy: 'Clipboard'
    }[key] || 'Outplayer';
  }

  function buildPlayerUrl(streamUrl, player) {
    const encoded = encodeURIComponent(streamUrl);
    switch (player) {
      case 'vlc':
        return `vlc-x-callback://x-callback-url/stream?url=${encoded}`;
      case 'infuse':
        return `infuse://x-callback-url/play?url=${encoded}`;
      case 'outplayer':
      default:
        return `outplayer://${streamUrl}`;
    }
  }

  function copyUrl(url) {
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(url)
        .then(() => showToast('Stream URL copied — paste into VLC or Infuse'))
        .catch(() => showToast('Could not copy URL'));
    } else {
      showToast('Copy not supported in this browser');
    }
  }

  function playStream(stream) {
    if (!stream || !stream.url) return;
    const epLabel = state.activeMeta && state.activeMeta.type === 'series'
      ? `S${state.activeSeason}E${state.activeEpisode}`
      : '';
    recordHistory(state.activeMeta, epLabel);

    if (state.cfg.player === 'copy') {
      copyUrl(stream.url);
      return;
    }
    const target = buildPlayerUrl(stream.url, state.cfg.player);
    showToast(`Opening in ${playerLabel(state.cfg.player)}…`);
    window.location.href = target;
  }

  function closeDetail() {
    document.getElementById('detail_modal').classList.add('hidden');
    document.body.style.overflow = '';
  }

  // --- Settings Modal ---
  function openSettings() {
    document.getElementById('cfg_addons').value = state.cfg.addons.join('\n');
    document.querySelectorAll('.player-opt').forEach(btn => {
      btn.classList.toggle('active', btn.dataset.player === state.cfg.player);
    });
    document.getElementById('settings_modal').classList.remove('hidden');
    document.body.style.overflow = 'hidden';
  }

  function closeSettings() {
    document.getElementById('settings_modal').classList.add('hidden');
    document.body.style.overflow = '';
  }

  function saveSettings() {
    const rawLines = document.getElementById('cfg_addons').value.split(/[\n\r,]+/);
    const valid = [...new Set(rawLines.map(normalizeAddonUrl).filter(Boolean))];
    state.cfg.addons = valid;
    saveJson(STORAGE_CFG, state.cfg);
    updateSetupIndicators();
    closeSettings();
    showToast(valid.length ? `Saved ${valid.length} addon${valid.length > 1 ? 's' : ''} · ${playerLabel(state.cfg.player)}` : 'Settings saved');
    if (!document.getElementById('detail_modal').classList.contains('hidden')) {
      loadStreamsForActive();
    }
  }

  // --- Wire Events ---
  document.querySelectorAll('.nav-pill[data-tab]').forEach(btn => {
    btn.addEventListener('click', () => switchTab(btn.dataset.tab));
  });
  document.getElementById('btn_settings').addEventListener('click', openSettings);
  document.getElementById('btn_banner_setup').addEventListener('click', openSettings);
  document.getElementById('settings_close').addEventListener('click', closeSettings);
  document.getElementById('btn_close_settings').addEventListener('click', closeSettings);
  document.getElementById('btn_save_settings').addEventListener('click', saveSettings);
  document.getElementById('detail_close').addEventListener('click', closeDetail);

  document.getElementById('detail_modal').addEventListener('click', (e) => {
    if (e.target.id === 'detail_modal') closeDetail();
  });
  document.getElementById('settings_modal').addEventListener('click', (e) => {
    if (e.target.id === 'settings_modal') closeSettings();
  });

  document.querySelectorAll('.player-opt').forEach(btn => {
    btn.addEventListener('click', () => {
      state.cfg.player = btn.dataset.player;
      document.querySelectorAll('.player-opt').forEach(b => b.classList.toggle('active', b === btn));
    });
  });

  document.getElementById('hero_play').addEventListener('click', () => {
    if (state.heroItem) openDetail(state.heroItem);
  });
  document.getElementById('hero_watchlist').addEventListener('click', () => {
    if (state.heroItem) toggleLibrary(state.heroItem);
  });
  document.getElementById('detail_watchlist').addEventListener('click', () => {
    if (state.activeMeta) toggleLibrary(state.activeMeta);
  });
  document.getElementById('detail_quick_play').addEventListener('click', () => {
    if (state.activeStreams.length) {
      playStream(state.activeStreams[0]);
    } else if (!state.cfg.addons.length) {
      openSettings();
    } else {
      showToast('Waiting for playable streams…');
    }
  });
  document.getElementById('btn_clear_history').addEventListener('click', () => {
    state.history = [];
    saveJson(STORAGE_HISTORY, []);
    renderContinueRow();
    showToast('Continue Watching cleared');
  });

  let searchDebounce = null;
  const searchInput = document.getElementById('search_input');
  searchInput.addEventListener('input', () => {
    clearTimeout(searchDebounce);
    document.getElementById('btn_search_clear').classList.toggle('hidden', !searchInput.value);
    searchDebounce = setTimeout(() => runSearch(searchInput.value), 360);
  });
  document.getElementById('search_form').addEventListener('submit', (e) => {
    e.preventDefault();
    clearTimeout(searchDebounce);
    runSearch(searchInput.value);
  });
  document.getElementById('btn_search_clear').addEventListener('click', () => {
    searchInput.value = '';
    runSearch('');
    searchInput.focus();
  });
  document.querySelectorAll('#search_type_chips .chip').forEach(chip => {
    chip.addEventListener('click', () => {
      state.searchType = chip.dataset.stype;
      document.querySelectorAll('#search_type_chips .chip').forEach(c => c.classList.toggle('active', c === chip));
      renderSearchResults(searchInput.value.trim());
    });
  });

  document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') {
      closeDetail();
      closeSettings();
    }
  });

  updateSetupIndicators();
  loadHome();
})();
