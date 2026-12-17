/**
 * PermaLAN — puente de Google Drive (v2).
 *
 * Guarda los archivos del mundo en la carpeta "PermaLAN" de TU Google Drive.
 * Permiso reducido (drive.file, ver appsscript.json): el script SOLO puede ver
 * y tocar los archivos que él mismo ha creado; el resto de tu Drive le es
 * invisible. Quien tenga la URL del despliegue puede leer, escribir y borrar
 * dentro de la carpeta PermaLAN: compártela solo con tus amigos.
 *
 * Operaciones (campo "op" del JSON enviado por POST):
 *   ping                             -> espacio usado/total y hora del servidor
 *   put    {path, data}              -> crea o sobrescribe (data en base64)
 *   get    {path, offset?, length?}  -> lee un rango (base64)
 *   read   {path}                    -> {data, etag} o {absent:true}
 *   cas    {path, data, expected}    -> escritura condicional (expected = etag o null)
 *   list   {prefix}                  -> archivos de esa carpeta
 *   delete {path}
 */

var ROOT_NAME = 'PermaLAN';
var API = 'https://www.googleapis.com/drive/v3/files';
var UPLOAD = 'https://www.googleapis.com/upload/drive/v3/files';
var FOLDER = 'application/vnd.google-apps.folder';

// Ejecuta esta función una vez desde el editor para conceder los permisos.
// Está la primera a propósito: así es la que sale elegida en el desplegable de funciones.
function autorizar() {
  var id = rootId_();
  var q = quota_();
  Logger.log('Carpeta PermaLAN lista (id ' + id.slice(0, 6) + '…). Espacio: ' +
    (q.total > 0 ? Math.round((q.total - q.used) / 1048576) + ' MiB libres' : 'no visible con el permiso reducido'));
}

function doGet(e) {
  return json_({ ok: true, hint: 'usa POST con JSON', version: 3, time: Date.now() });
}

function doPost(e) {
  var started = Date.now();
  try {
    var req = JSON.parse(e.postData.contents);
    var res = handle_(req);
    res.ok = true;
    res.ms = Date.now() - started;
    return json_(res);
  } catch (err) {
    return json_({ ok: false, error: String(err && err.message || err), ms: Date.now() - started });
  }
}

function handle_(req) {
  switch (req.op) {
    case 'ping': {
      var q = quota_();
      return { time: Date.now(), used: q.used, total: q.total };
    }
    case 'put': {
      var bytes = Utilities.base64Decode(req.data);
      writeFile_(req.path, bytes);
      return { size: bytes.length };
    }
    case 'get':
      return getRange_(req.path, req.offset, req.length);
    case 'read': {
      var f = findFile_(req.path);
      if (!f) return { absent: true };
      return { data: Utilities.base64Encode(download_(f.id, null)), etag: etagOf_(req.path) };
    }
    case 'cas':
      return cas_(req.path, req.data, req.expected === undefined ? null : req.expected);
    case 'list':
      return { files: list_(req.prefix || '') };
    case 'delete': {
      var d = findFile_(req.path);
      // Borrado definitivo: lo que va a la papelera sigue ocupando espacio.
      if (d) {
        try { api_('delete', API + '/' + d.id, null, null); } catch (e) { if (String(e).indexOf('HTTP 404') < 0) throw e; }
      }
      var sp = split_(req.path);
      idDel_('f:' + sp.dirs.concat([sp.name]).join('/'));
      PropertiesService.getScriptProperties().deleteProperty('v:' + req.path);
      return { deleted: !!d };
    }
    // ---- acceso directo (v3): el cliente habla con la API de Drive con este token ----
    // El token solo vale para archivos creados por este script (permiso drive.file) y caduca en ~1 h.
    case 'token':
      return { token: ScriptApp.getOAuthToken(), expiresAt: Date.now() + 50 * 60 * 1000 };
    case 'folder':
      return { id: folderId_(split_(req.dir + '/x').dirs, true) };
    case 'locate': {
      var ids = {};
      (req.paths || []).forEach(function (p) { var f = findFile_(p); ids[p] = f ? f.id : null; });
      return { ids: ids };
    }
    case 'register': {
      (req.entries || []).forEach(function (en) {
        var sp = split_(en.path);
        idSet_('f:' + sp.dirs.concat([sp.name]).join('/'), en.id);
      });
      return { registered: (req.entries || []).length };
    }
    default:
      throw new Error('op desconocida: ' + req.op);
  }
}

// ---- escritura condicional (lease) -------------------------------------------

function cas_(path, data, expected) {
  var lock = LockService.getScriptLock();
  if (!lock.tryLock(20000)) throw new Error('lock ocupado');
  try {
    var props = PropertiesService.getScriptProperties();
    var exists = !!findFile_(path);
    var current = exists ? (props.getProperty('v:' + path) || '0') : null;
    if (current !== expected) return { conflict: true, current: current };
    writeFile_(path, Utilities.base64Decode(data));
    var next = String(Number(current || '0') + 1);
    props.setProperty('v:' + path, next);
    return { etag: next };
  } finally {
    lock.releaseLock();
  }
}

function etagOf_(path) {
  return PropertiesService.getScriptProperties().getProperty('v:' + path) || '0';
}

// ---- lectura -----------------------------------------------------------------

function getRange_(path, offset, length) {
  var f = findFile_(path);
  if (!f) throw new Error('no existe: ' + path);
  if (offset === undefined || offset === null) {
    return { data: Utilities.base64Encode(download_(f.id, null)) };
  }
  return { data: Utilities.base64Encode(download_(f.id, 'bytes=' + offset + '-' + (offset + length - 1))), status: 206 };
}

function download_(id, range) {
  var headers = { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() };
  if (range) headers.Range = range;
  var resp = UrlFetchApp.fetch(API + '/' + id + '?alt=media', { headers: headers, muteHttpExceptions: true });
  var code = resp.getResponseCode();
  if (code !== 200 && code !== 206) throw new Error('lectura HTTP ' + code);
  return resp.getContent();
}

// ---- rutas -> carpetas/archivos ---------------------------------------------

function split_(path) {
  var parts = String(path).split('/').filter(function (p) { return p.length > 0; });
  if (parts.length === 0) throw new Error('ruta vacía');
  return { dirs: parts.slice(0, -1), name: parts[parts.length - 1] };
}

function q_(s) {
  return "'" + String(s).replace(/\\/g, '\\\\').replace(/'/g, "\\'") + "'";
}

function findChild_(parentId, name, folder) {
  var q = q_(parentId) + ' in parents and name = ' + q_(name) + ' and trashed = false and mimeType ' +
    (folder ? '= ' : '!= ') + q_(FOLDER);
  var res = api_('get', API + '?q=' + encodeURIComponent(q) +
    '&orderBy=createdTime&pageSize=10&fields=' + encodeURIComponent('files(id,name,size)'), null, null);
  return res.files && res.files.length ? res.files[0] : null;
}

function rootId_() {
  var props = PropertiesService.getScriptProperties();
  var id = props.getProperty('rootId');
  if (id) return id;
  return withLock_(function () {
    var again = props.getProperty('rootId');
    if (again) return again;
    var found = findChild_('root', ROOT_NAME, true);
    var created = found ? found.id : createFolder_('root', ROOT_NAME);
    props.setProperty('rootId', created);
    return created;
  });
}

// Drive tarda segundos en mostrar en los listados lo recién creado, así que el id de cada
// carpeta/archivo se guarda en las propiedades del script al crearlo (eso es inmediato) y el
// listado solo se usa como respaldo.
function idGet_(key) { return PropertiesService.getScriptProperties().getProperty(key); }
function idSet_(key, id) { PropertiesService.getScriptProperties().setProperty(key, id); }
function idDel_(key) { PropertiesService.getScriptProperties().deleteProperty(key); }

/** Devuelve el id de la carpeta de una ruta; con create=true la crea (bajo lock: nunca duplica). */
function folderId_(dirs, create) {
  var id = rootId_();
  for (var i = 0; i < dirs.length; i++) {
    var key = 'd:' + dirs.slice(0, i + 1).join('/');
    var cached = idGet_(key);
    if (cached) { id = cached; continue; }
    var parent = id;
    var child = findChild_(parent, dirs[i], true);
    if (child) { idSet_(key, child.id); id = child.id; continue; }
    if (!create) return null;
    var name = dirs[i];
    id = withLock_(function () {
      var again = idGet_(key) || ((findChild_(parent, name, true) || {}).id);
      if (!again) again = createFolder_(parent, name);
      idSet_(key, again);
      return again;
    });
  }
  return id;
}

function createFolder_(parentId, name) {
  return api_('post', API + '?fields=id', JSON.stringify({ name: name, mimeType: FOLDER, parents: [parentId] }),
    'application/json').id;
}

function findFile_(path) {
  var key = 'f:' + split_(path).dirs.concat([split_(path).name]).join('/');
  var cached = idGet_(key);
  if (cached) return { id: cached };
  var s = split_(path);
  var folder = folderId_(s.dirs, false);
  var f = folder ? findChild_(folder, s.name, false) : null;
  if (f) idSet_(key, f.id);
  return f;
}

function writeFile_(path, bytes) {
  var s = split_(path);
  var key = 'f:' + s.dirs.concat([s.name]).join('/');
  var existing = findFile_(path);
  if (existing) {
    try {
      api_('patch', UPLOAD + '/' + existing.id + '?uploadType=media&fields=id', bytes, 'application/octet-stream');
      return;
    } catch (e) {
      if (String(e).indexOf('HTTP 404') < 0) throw e;
      idDel_(key);   // el id guardado ya no existe (borrado a mano): se crea de nuevo
    }
  }
  var folder = folderId_(s.dirs, true);
  var boundary = 'permalan' + Utilities.getUuid().replace(/-/g, '');
  var meta = JSON.stringify({ name: s.name, parents: [folder] });
  var head = Utilities.newBlob('--' + boundary + '\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n' + meta +
    '\r\n--' + boundary + '\r\nContent-Type: application/octet-stream\r\n\r\n').getBytes();
  var tail = Utilities.newBlob('\r\n--' + boundary + '--').getBytes();
  var created = api_('post', UPLOAD + '?uploadType=multipart&fields=id', head.concat(bytes, tail),
    'multipart/related; boundary=' + boundary);
  idSet_(key, created.id);
}

function list_(prefix) {
  var parts = String(prefix).split('/').filter(function (p) { return p.length > 0; });
  var folder = folderId_(parts, false);
  if (!folder) return [];
  var out = [];
  var token = null;
  do {
    var q = q_(folder) + ' in parents and trashed = false and mimeType != ' + q_(FOLDER);
    var url = API + '?q=' + encodeURIComponent(q) + '&pageSize=1000&fields=' +
      encodeURIComponent('nextPageToken,files(name,size)') + (token ? '&pageToken=' + encodeURIComponent(token) : '');
    var res = api_('get', url, null, null);
    (res.files || []).forEach(function (f) {
      var p = parts.concat([f.name]).join('/');
      out.push({ path: p, size: Number(f.size || 0), etag: etagOf_(p) });
    });
    token = res.nextPageToken;
  } while (token);
  return out;
}

// ---- utilidades --------------------------------------------------------------

function withLock_(fn) {
  var lock = LockService.getScriptLock();
  if (!lock.tryLock(20000)) throw new Error('lock ocupado');
  try { return fn(); } finally { lock.releaseLock(); }
}

function api_(method, url, payload, contentType) {
  var opts = {
    method: method,
    headers: { Authorization: 'Bearer ' + ScriptApp.getOAuthToken() },
    muteHttpExceptions: true
  };
  if (payload !== null) {
    opts.payload = payload;
    opts.contentType = contentType;
  }
  var resp = UrlFetchApp.fetch(url, opts);
  var code = resp.getResponseCode();
  if (code >= 300) throw new Error('Drive ' + method + ' HTTP ' + code + ': ' + resp.getContentText().slice(0, 200));
  var text = resp.getContentText();
  return text ? JSON.parse(text) : {};
}

// El espacio libre no siempre es visible con el permiso reducido: si no lo es, -1.
function quota_() {
  try {
    var q = api_('get', 'https://www.googleapis.com/drive/v3/about?fields=storageQuota', null, null).storageQuota;
    return { used: Number(q.usage || 0), total: Number(q.limit || 0) };
  } catch (e) {
    return { used: -1, total: -1 };
  }
}

function json_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}
