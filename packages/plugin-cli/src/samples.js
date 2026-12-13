'use strict';

// The CLI exercises only search results that can be passed on as MusicItems.
function sampleSearchTypes(meta) {
  if (!meta.search) return [];
  const types = meta.lyric ? ['music', 'lyric'] : ['music'];
  return types.filter(type => !Array.isArray(meta.supportedSearchType) || meta.supportedSearchType.includes(type));
}

function isLyricCandidate(song) {
  return song?.id != null && String(song.id).trim() !== '' &&
    typeof song.title === 'string' && song.title.trim() !== '';
}

// Pick one tier for diagnostics. The shared JS runtime owns all URL resolution.
function sampleMediaTier(meta, song) {
  if (!song) return null;
  const qualities = song.qualities && typeof song.qualities === 'object' ? song.qualities : {};
  const declared = meta.supportedQualities || [];
  let tiers = Object.keys(qualities);
  if (!meta.media) {
    tiers = tiers.filter(key => qualities[key]?.url != null);
    if (!tiers.length && song.url == null) return null;
  } else if (declared.length) {
    const available = declared.filter(key => tiers.includes(key));
    tiers = available.length ? available : declared;
  }
  return tiers.includes('standard') ? 'standard' : tiers[0] || 'standard';
}

module.exports = { sampleSearchTypes, isLyricCandidate, sampleMediaTier };
