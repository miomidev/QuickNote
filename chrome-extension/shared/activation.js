(function (root) {
  'use strict';

  var MASK_PUB = [
    107, -39, -107, -39, -23, 19, 19, -40, -53, 102, -16, -16, 22, 58, 105, -84,
    45, -104, 59, 39, 60, 101, -114, -83, -111, -8, 25, 56, 6, -93, 45, 100,
    -46, -29, -30, 67, -85, 112, -126, 90, -21, 29, -69, -32, -76, 55, 45, -126,
    30, -65, 59, 94, -19, -85, 26, 46, 109, -71, 93, 112, 108, -122, 78, 90,
    -36, 72, 27, 59, 124, -1, -77, -30, -99, -73, 11, 113, -113, -88, -112, -46,
    -3, 32, 99, -99, -60, 77, 14, -70, 30, 30, 32
  ];
  var MASK_PREFIX = [66, 118, 108];
  var MASK_STORE = [68, 52, 32, -59, -86, -102, 76, 78, 108, -35, -59, -96, -98, 116];

  function unmaskBytes(raw, seed) {
    var out = new Uint8Array(raw.length);
    for (var i = 0; i < raw.length; i++) {
      var mask = (i * 37 + seed) & 0xff;
      out[i] = ((raw[i] & 0xff) ^ mask) & 0xff;
    }
    return out;
  }

  function bytesToAscii(bytes) {
    var out = '';
    for (var i = 0; i < bytes.length; i++) {
      out += String.fromCharCode(bytes[i]);
    }
    return out;
  }

  function base64UrlToBytes(b64Url) {
    var normalized = b64Url.replace(/-/g, '+').replace(/_/g, '/');
    while (normalized.length % 4 !== 0) {
      normalized += '=';
    }
    var bin = atob(normalized);
    var out = new Uint8Array(bin.length);
    for (var i = 0; i < bin.length; i++) {
      out[i] = bin.charCodeAt(i);
    }
    return out;
  }

  // WebCrypto ECDSA subtle.verify requires raw 64-byte IEEE P1363 (r || s) instead of Java DER.
  function derSigToP1363(der) {
    if (!der || der.length < 8 || der[0] !== 0x30) {
      return null;
    }
    var offset = 2;
    if ((der[1] & 0x80) !== 0) {
      var lenBytes = der[1] & 0x7f;
      offset = 2 + lenBytes;
    }
    if (offset >= der.length || der[offset] !== 0x02) {
      return null;
    }
    var rLen = der[offset + 1];
    var rStart = offset + 2;
    var rEnd = rStart + rLen;
    if (rEnd >= der.length || der[rEnd] !== 0x02) {
      return null;
    }
    var sLen = der[rEnd + 1];
    var sStart = rEnd + 2;
    var sEnd = sStart + sLen;
    if (sEnd > der.length) {
      return null;
    }

    var out = new Uint8Array(64);
    var rBytes = der.slice(rStart, rEnd);
    var sBytes = der.slice(sStart, sEnd);

    if (rBytes.length > 32) {
      rBytes = rBytes.slice(rBytes.length - 32);
    }
    if (sBytes.length > 32) {
      sBytes = sBytes.slice(sBytes.length - 32);
    }
    out.set(rBytes, 32 - rBytes.length);
    out.set(sBytes, 64 - sBytes.length);
    return out;
  }

  var cachedKeyPromise = null;
  function getPublicKey() {
    if (!cachedKeyPromise) {
      var spkiBytes = unmaskBytes(MASK_PUB, 91);
      cachedKeyPromise = crypto.subtle.importKey(
        'spki',
        spkiBytes.buffer,
        { name: 'ECDSA', namedCurve: 'P-256' },
        false,
        ['verify']
      );
    }
    return cachedKeyPromise;
  }

  function storageKey() {
    return bytesToAscii(unmaskBytes(MASK_STORE, 53));
  }

  function normalizeToken(raw) {
    return String(raw || '').trim().replace(/\s+/g, '');
  }

  async function verify(rawToken) {
    var cleaned = normalizeToken(rawToken);
    if (!cleaned) {
      return { activated: false, subject: '', issuedAt: 0, expiresAt: 0, error: 'Token aktivasi belum dimasukkan.' };
    }

    var expectedPrefix = bytesToAscii(unmaskBytes(MASK_PREFIX, 19));
    var parts = cleaned.split('.');
    if (parts.length !== 3 || parts[0] !== expectedPrefix) {
      return { activated: false, subject: '', issuedAt: 0, expiresAt: 0, error: 'Format token aktivasi tidak valid.' };
    }

    var payloadB64 = parts[1];
    var sigB64 = parts[2];

    try {
      var derSig = base64UrlToBytes(sigB64);
      var p1363Sig = derSigToP1363(derSig);
      if (!p1363Sig) {
        return { activated: false, subject: '', issuedAt: 0, expiresAt: 0, error: 'Tanda tangan token rusak.' };
      }

      var key = await getPublicKey();
      var payloadAscii = new TextEncoder().encode(payloadB64);
      var ok = await crypto.subtle.verify(
        { name: 'ECDSA', hash: { name: 'SHA-256' } },
        key,
        p1363Sig.buffer,
        payloadAscii.buffer
      );

      if (!ok) {
        return {
          activated: false,
          subject: '',
          issuedAt: 0,
          expiresAt: 0,
          error: 'Token aktivasi ditolak atau bukan dari pemilik aplikasi.'
        };
      }

      var payloadJson = new TextDecoder('utf-8').decode(base64UrlToBytes(payloadB64));
      var obj = JSON.parse(payloadJson);
      var subject = (obj.sub && String(obj.sub).trim()) || 'Tim';
      var iat = Number(obj.iat || 0);
      var exp = Number(obj.exp || 0);
      var nowSec = Math.floor(Date.now() / 1000);

      if (exp > 0 && nowSec > exp) {
        return {
          activated: false,
          subject: subject,
          issuedAt: iat,
          expiresAt: exp,
          error: 'Masa berlaku token aktivasi untuk ' + subject + ' telah berakhir.'
        };
      }

      return {
        activated: true,
        subject: subject,
        issuedAt: iat,
        expiresAt: exp,
        error: ''
      };
    } catch (_err) {
      return { activated: false, subject: '', issuedAt: 0, expiresAt: 0, error: 'Token aktivasi rusak atau tidak terbaca.' };
    }
  }

  root.QuickNoteActivation = {
    storageKey: storageKey,
    normalizeToken: normalizeToken,
    verify: verify
  };
})(typeof self !== 'undefined' ? self : window);
