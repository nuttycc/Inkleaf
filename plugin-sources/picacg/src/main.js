// PicACG mobile API. The packager prepends shared/runtime.js to this file.
// Protocol references: github.com/raoxwup/haka_comic (lib/network) and
// github.com/ZPC2048/pica-go (config.go, client.go). Only the selected API
// endpoint receives credentials. Media requests never carry API headers.

/*
 * Protocol constants from pica-go, MIT License
 * Copyright (c) 2024-2024 ZPC2048
 * Copyright (c) 2021-2021 niuhuan
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
const API_KEY = "C69BAF41DA5ABD1FFEDC6D2FEA56B";
const NONCE = "b1ab87b4800d4d4590a11701b8551afa";
const SIGNING_KEY = "~d}$Q7$eIni=V)9\\RK/P.RM4;9[7|@/CA}b~OW!3?EV`:<>M7pddUBL5n|0/*Cn";
const SESSION_KEY = "auth.session";

// The isolate has no dependency loader. Keep the SHA-256 compression function
// local to this source, using big-endian words as specified in FIPS 180-4.
const SHA256_K = [
  0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5,
  0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174,
  0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
  0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967,
  0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85,
  0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
  0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
  0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2,
];

function rotr(word, bits) {
  return (word >>> bits) | (word << (32 - bits));
}

function sha256(bytes) {
  const state = new Uint32Array([
    0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
  ]);
  const padded = new Uint8Array(Math.ceil((bytes.length + 9) / 64) * 64);
  padded.set(bytes);
  padded[bytes.length] = 0x80;
  const input = new DataView(padded.buffer);
  input.setUint32(padded.length - 8, bytes.length >>> 29);
  input.setUint32(padded.length - 4, bytes.length * 8);
  const w = new Uint32Array(64);
  for (let offset = 0; offset < padded.length; offset += 64) {
    for (let i = 0; i < 16; i++) w[i] = input.getUint32(offset + 4 * i);
    for (let i = 16; i < 64; i++) {
      const x = w[i - 15];
      const y = w[i - 2];
      const s0 = rotr(x, 7) ^ rotr(x, 18) ^ (x >>> 3);
      const s1 = rotr(y, 17) ^ rotr(y, 19) ^ (y >>> 10);
      w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    let [a, b, c, d, e, f, g, h] = state;
    for (let i = 0; i < 64; i++) {
      const sum1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
      const t1 = h + sum1 + ((e & f) ^ (~e & g)) + SHA256_K[i] + w[i];
      const sum0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
      const t2 = sum0 + ((a & b) ^ (a & c) ^ (b & c));
      h = g; g = f; f = e; e = (d + t1) >>> 0;
      d = c; c = b; b = a; a = (t1 + t2) >>> 0;
    }
    [a, b, c, d, e, f, g, h].forEach((word, i) => { state[i] += word; });
  }
  const digest = new DataView(new ArrayBuffer(32));
  state.forEach((word, i) => digest.setUint32(i * 4, word));
  return new Uint8Array(digest.buffer);
}

function utf8(value) {
  const binary = encodeURIComponent(value).replace(/%([0-9A-F]{2})/g, (_, hex) =>
    String.fromCharCode(parseInt(hex, 16))
  );
  return Uint8Array.from(binary, character => character.charCodeAt(0));
}

function signature(path, time, method) {
  // HMAC-SHA256 over the exact encoded path and query, without the leading slash.
  const message = utf8((path + time + NONCE + method + API_KEY).toLowerCase());
  const key = utf8(SIGNING_KEY);
  const block = new Uint8Array(64);
  block.set(key.length > 64 ? sha256(key) : key);
  const inner = block.map(byte => byte ^ 0x36);
  const outer = block.map(byte => byte ^ 0x5c);
  const hash = sha256(concatBytes([inner, message], inner.length + message.length));
  const mac = sha256(concatBytes([outer, hash], outer.length + hash.length));
  return Array.from(mac, byte => byte.toString(16).padStart(2, "0")).join("");
}

function jsonBody(value) {
  const bytes = utf8(JSON.stringify(value));
  const alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  let output = "";
  for (let i = 0; i < bytes.length; i += 3) {
    const word = (bytes[i] << 16) | (bytes[i + 1] << 8) | (bytes[i + 2] || 0);
    output += alphabet[word >>> 18] + alphabet[(word >>> 12) & 63];
    output += i + 1 < bytes.length ? alphabet[(word >>> 6) & 63] : "=";
    output += i + 2 < bytes.length ? alphabet[word & 63] : "=";
  }
  return output;
}

const ROUTES = [
  { id: "picacomic", title: "直连 · picaapi.picacomic.com" },
  { id: "go2778", title: "备用 · picaapi.go2778.com" },
];
const QUALITIES = [
  { id: "original", title: "原图" },
  { id: "high", title: "高清" },
  { id: "medium", title: "标清" },
  { id: "low", title: "省流量" },
];

function choice(options, value) {
  return options.some(option => option.id === value) ? value : options[0].id;
}

// Resolve the route, session and quality once per invocation. In particular,
// all requests for one chapter must use the same account and image quality.
async function clientFor(signal, login = false) {
  const [route, quality, stored] = await Promise.all([
    inkleaf.host.settings.get("route", signal),
    inkleaf.host.settings.get("quality", signal),
    login ? null : inkleaf.host.kv.get({ key: SESSION_KEY }, signal),
  ]);
  const selected = choice(ROUTES, route);
  const session = asObject(stored);
  if (!login && !session.token) {
    throw pluginError("AUTH_REQUIRED", "请先在哔咔漫画的源设置中登录。", false);
  }
  if (!login && session.route !== selected) {
    throw pluginError("AUTH_REQUIRED", "哔咔线路已切换，请在源设置中重新登录。", false);
  }
  return { route: selected, quality: choice(QUALITIES, quality), session, signal };
}

function invalidResponse(field) {
  return pluginError("PLUGIN_PROTOCOL", "哔咔返回的" + field + "格式异常。", false);
}

async function api(client, path, method = "GET", payload) {
  const time = String(Math.floor(Date.now() / 1000));
  const headers = {
    "Accept": "application/vnd.picacomic.com.v1+json",
    "Content-Type": "application/json; charset=UTF-8",
    "User-Agent": "okhttp/3.8.1",
    "app-version": "2.2.1.3.3.4",
    "app-build-version": "45",
    "app-platform": "android",
    "app-uuid": "defaultUuid",
    "app-channel": "1",
    "api-key": API_KEY,
    "image-quality": client.quality,
    nonce: NONCE,
    time,
    signature: signature(path, time, method),
  };
  if (client.session.token) headers.authorization = client.session.token;
  const request = { url: "https://picaapi." + client.route + ".com/" + path, method, headers };
  if (payload !== undefined) request.bodyBase64 = jsonBody(payload);
  const response = await requestText(request, client.signal);
  let result;
  try {
    result = asObject(JSON.parse(response.body));
  } catch (_) {
    // A proxy can return an HTML error. Preserve the HTTP status in that case.
    if (response.statusCode === 200) throw invalidResponse("接口数据");
    result = {};
  }
  const code = response.statusCode === 200 ? Number(result.code) : response.statusCode;
  if (path === "auth/sign-in" && (code === 400 || code === 401)) {
    throw pluginError("AUTH_REQUIRED", "哔咔登录失败，请检查账号和密码。", false);
  }
  if (code === 401) throw pluginError("AUTH_REQUIRED", "哔咔登录已过期，请重新登录。", false);
  if (code === 404) throw pluginError("NOT_FOUND", "哔咔未找到该内容。", false);
  if (code === 429) throw pluginError("HTTP", "哔咔请求过于频繁，请稍后重试。", true);
  if (!Number.isInteger(code)) throw invalidResponse("状态码");
  if (code !== 200) {
    throw pluginError("HTTP", "哔咔请求失败（" + code + "），请检查线路和设备时间。", code >= 500);
  }
  if (!result.data || typeof result.data !== "object") throw invalidResponse("接口数据");
  return result.data;
}

async function login(input, signal) {
  const account = text(input.account) || text(await inkleaf.host.settings.get("account", signal));
  const password = input.password || await inkleaf.host.settings.get("password", signal);
  if (!account || !password) {
    throw pluginError("INVALID_ARGUMENT", "请填写哔咔账号和密码。", false);
  }
  const client = await clientFor(signal, true);
  const data = await api(client, "auth/sign-in", "POST", { email: account, password });
  if (typeof data.token !== "string" || !text(data.token)) throw invalidResponse("登录信息");
  const value = { account, token: data.token, route: client.route, startedAt: Date.now() };
  await inkleaf.host.kv.set({ key: SESSION_KEY, value }, signal);
  return { ok: true, message: "哔咔登录成功", account };
}

async function checkSession(request, context) {
  try {
    const client = await clientFor(context.signal);
    const profile = await api(client, "users/profile");
    if (!profile.user) throw invalidResponse("用户资料");
    return { signedIn: true, account: client.session.account };
  } catch (error) {
    if (error.code === "AUTH_REQUIRED") return { signedIn: false };
    throw error;
  }
}

const SORT = {
  id: "sort", title: "排序", type: "select",
  options: [
    { id: "dd", title: "最新发布" },
    { id: "da", title: "最早发布" },
    { id: "ld", title: "最多喜欢" },
    { id: "vd", title: "最多浏览" },
  ],
};
const PERIOD = {
  id: "period", title: "周期", type: "select",
  options: [
    { id: "H24", title: "日榜" },
    { id: "D7", title: "周榜" },
    { id: "D30", title: "月榜" },
  ],
};

function describe() {
  return {
    schemaVersion: 1,
    feeds: [
      { id: "catalog", title: "分类", filters: [SORT] },
      { id: "ranking", title: "排行榜", filters: [PERIOD] },
      { id: "random", title: "随机推荐" },
      {
        id: "favorites", title: "账户收藏", filters: [SORT],
        emptyMessage: "还没有收藏。打开漫画详情页，点“收藏”即可加入哔咔收藏。",
      },
    ],
    filters: [SORT],
    settings: [
      { id: "account", title: "账号", type: "text", section: "登录", required: true },
      { id: "password", title: "密码", type: "secret", section: "登录", required: true, secret: true },
      {
        id: "route", title: "接口线路（切换后需重新登录）", type: "radio", section: "线路",
        options: ROUTES, defaultValue: ROUTES[0].id,
      },
      {
        id: "quality", title: "图片质量", type: "radio", section: "阅读",
        options: QUALITIES, defaultValue: QUALITIES[0].id,
      },
    ],
    actions: [
      { id: "login", title: "登录", kind: "login", section: "登录" },
      { id: "logout", title: "退出登录", kind: "clearSession", section: "登录", destructive: true },
      {
        id: "addFavorite", title: "加入账户收藏", scope: "comic", kind: "favorite",
        optionTitle: "收藏位置",
      },
      {
        id: "removeFavorite", title: "移出账户收藏", scope: "comic", kind: "favorite",
        destructive: true,
      },
    ],
  };
}

function label(value, limit = 512) {
  return text(value).replace(/[\x00-\x1f\x7f-\x9f]+/g, " ").trim().slice(0, limit);
}

function recordId(row) {
  const id = text(row._id) || text(row.id);
  return /^[a-zA-Z0-9_-]{1,512}$/.test(id) ? id : "";
}

function comicId(request) {
  const id = recordId({ id: request.sourceId });
  if (!id) throw pluginError("INVALID_ARGUMENT", "缺少有效的哔咔漫画编号。", false);
  return id;
}

function mediaUrl(client, value) {
  const media = asObject(value);
  let server = text(media.fileServer).replace(/\/+$/, "");
  const path = text(media.path).replace(/^\/+/, "");
  if (!/^https?:\/\/[a-z0-9.-]+(?:\/[^?#\s]*)?$/i.test(server) || !path) return null;
  if (client.route === "go2778") {
    server = server.replace(/\.picacomic\.com(?=\/|$)/i, ".go2778.com");
  }
  const separator = /\/static$/i.test(server) || /^static\//i.test(path) ? "/" : "/static/";
  return server + separator + path;
}

function summary(client, value) {
  const row = asObject(value);
  const sourceId = recordId(row);
  const title = label(row.title);
  if (!sourceId || !title) return null;
  const url = mediaUrl(client, row.thumb);
  const tags = asArray(row.categories).concat(asArray(row.tags)).map(text).filter(Boolean);
  return {
    sourceId, title,
    subtitle: text(row.author) || null,
    cover: url ? { url } : null,
    tags: Array.from(new Set(tags)),
  };
}

function pageNumber(cursor) {
  if (!cursor) return 1;
  const page = Number(cursor);
  if (!Number.isSafeInteger(page) || page < 1) {
    throw pluginError("INVALID_ARGUMENT", "哔咔页码无效。", false);
  }
  return page;
}

// PicACG sometimes serializes the current page as a decimal string.
function paginated(value, expected) {
  const node = asObject(value);
  const pages = Number(node.pages);
  if (!Array.isArray(node.docs) || !Number.isSafeInteger(pages) || pages < 0 ||
      (node.page != null && Number(node.page) !== expected)) {
    throw invalidResponse("分页信息");
  }
  return { docs: node.docs, pages, total: node.total == null ? null : Number(node.total) };
}

function comicList(client, rows) {
  if (!Array.isArray(rows)) throw invalidResponse("漫画列表");
  const items = dedupeBy(rows.map(row => summary(client, row)), item => item.sourceId);
  if (rows.length && !items.length) throw invalidResponse("漫画列表");
  return { items, nextCursor: null };
}

function comicPage(client, data, page) {
  const { docs, pages } = paginated(data.comics, page);
  const result = comicList(client, docs);
  if (docs.length && page < pages) result.nextCursor = String(page + 1);
  return result;
}

async function categoryFilters(client) {
  try {
    const data = await api(client, "categories");
    const names = asArray(data.categories)
      .filter(row => row && !row.isWeb && row.active !== false)
      .map(row => label(row.title, 256))
      .filter(Boolean);
    const options = [{ id: "all", title: "全部分类" }];
    for (const title of new Set(names)) {
      if (options.length >= 128) break;
      options.push({ id: "c:" + title, title });
    }
    return options.length > 1 ? [{ id: "category", title: "分类", type: "select", options }] : [];
  } catch (error) {
    // Category metadata is optional. Still show a working catalog if only it failed.
    if (["NETWORK", "HTTP", "NOT_FOUND", "PLUGIN_PROTOCOL"].includes(error.code)) return [];
    throw error;
  }
}

async function browse(request, context) {
  const client = await clientFor(context.signal);
  const page = pageNumber(request.cursor);
  const filters = asObject(request.filters);
  const sort = choice(SORT.options, filters.sort);
  switch (request.feedId) {
    case "catalog": {
      const category = text(filters.category);
      const c = category.startsWith("c:") ? category.slice(2) : "";
      const [data, dynamic] = await Promise.all([
        api(client, "comics?" + queryString({ page, c, s: sort })),
        page === 1 ? categoryFilters(client) : [],
      ]);
      const result = comicPage(client, data, page);
      result.filters = dynamic;
      return result;
    }
    case "ranking": {
      const period = choice(PERIOD.options, filters.period);
      const data = await api(client, "comics/leaderboard?tt=" + period + "&ct=VC");
      return comicList(client, data.comics);
    }
    case "random": {
      const data = await api(client, "comics/random");
      return comicList(client, data.comics);
    }
    case "favorites": {
      const data = await api(client, "users/favourite?" + queryString({ page, s: sort }));
      return comicPage(client, data, page);
    }
    default:
      throw pluginError("INVALID_ARGUMENT", "未知的哔咔栏目。", false);
  }
}

async function search(request, context) {
  const keyword = text(request.query);
  if (!keyword) return browse({ ...request, feedId: "catalog" }, context);
  const client = await clientFor(context.signal);
  const page = pageNumber(request.cursor);
  const sort = choice(SORT.options, asObject(request.filters).sort);
  const data = await api(client, "comics/advanced-search?page=" + page, "POST", { keyword, sort });
  return comicPage(client, data, page);
}

async function loadComic(client, sourceId) {
  const data = await api(client, "comics/" + sourceId);
  const row = asObject(data.comic);
  if (recordId(row) !== sourceId) throw invalidResponse("漫画编号");
  return row;
}

async function detail(request, context) {
  const client = await clientFor(context.signal);
  const row = await loadComic(client, comicId(request));
  const result = summary(client, row);
  if (!result) throw invalidResponse("漫画详情");
  result.description = text(row.description) || null;
  result.status = row.finished === true ? "已完结" : row.finished === false ? "连载中" : null;
  return result;
}

// Inkleaf needs a complete chapter list or image manifest in a single response.
// Keep at most four calls in flight and append in page order, even on slow routes.
async function collectPages(client, path, field, limit, chapterId) {
  async function load(page) {
    const data = await api(client, path + "?page=" + page);
    if (chapterId && recordId(asObject(data.ep)) !== chapterId) {
      throw pluginError("NOT_FOUND", "哔咔章节顺序已变化，请刷新漫画详情。", false);
    }
    return paginated(data[field], page);
  }

  const first = await load(1);
  const rows = first.docs;
  if (first.pages > limit || first.total > limit || rows.length > limit) {
    throw pluginError("QUOTA_EXCEEDED", "哔咔返回的" + (chapterId ? "图片" : "章节") +
      "数量超过 Inkleaf 上限（" + limit + "）。", false);
  }
  for (let start = 2; start <= first.pages; start += 4) {
    const count = Math.min(4, first.pages - start + 1);
    const batch = await Promise.all(Array.from({ length: count }, (_, i) => load(start + i)));
    for (const part of batch) {
      if (part.pages !== first.pages || !part.docs.length || rows.length + part.docs.length > limit) {
        throw invalidResponse("分页信息");
      }
      rows.push(...part.docs);
    }
  }
  if (first.total !== null && first.total !== rows.length) throw invalidResponse("分页总数");
  return rows;
}

async function chapterList(client, sourceId) {
  const rows = await collectPages(client, "comics/" + sourceId + "/eps", "eps", 5000);
  const seen = new Set();
  return rows.map(value => {
    const row = asObject(value);
    const chapterId = recordId(row);
    const order = Number(row.order);
    if (!chapterId || seen.has(chapterId) || !Number.isSafeInteger(order) || order < 1) {
      throw invalidResponse("章节信息");
    }
    seen.add(chapterId);
    // The service addresses pages by order, but reading history must follow the episode id.
    return {
      chapterId, number: order, title: label(row.title) || "第 " + order + " 话",
      revision: text(row.updated_at) || null, opaqueContext: { order },
    };
  }).sort((a, b) => a.number - b.number);
}

async function chapters(request, context) {
  const sourceId = comicId(request);
  const client = await clientFor(context.signal);
  return { sourceId, chapters: await chapterList(client, sourceId) };
}

async function pages(request, context) {
  const sourceId = comicId(request);
  const chapterId = recordId({ id: request.chapterId });
  if (!chapterId) throw pluginError("INVALID_ARGUMENT", "缺少有效的哔咔章节编号。", false);
  const client = await clientFor(context.signal);
  let order = asObject(request.opaqueContext).order;
  let revision = request.revision;
  if (!Number.isSafeInteger(order) || order < 1) {
    // Resuming from history can supply just the stable id, without opaqueContext.
    const list = await chapterList(client, sourceId);
    const chapter = list.find(item => item.chapterId === chapterId);
    if (!chapter) throw pluginError("NOT_FOUND", "该章节已下架，请刷新漫画详情。", false);
    order = chapter.number;
    revision = chapter.revision;
  }
  const path = "comics/" + sourceId + "/order/" + order + "/pages";
  const rows = await collectPages(client, path, "pages", 2000, chapterId);
  if (!rows.length) throw pluginError("NOT_FOUND", "该章节暂无图片。", false);
  const seen = new Set();
  const images = rows.map((value, index) => {
    const row = asObject(value);
    const pageId = recordId(row);
    const url = mediaUrl(client, row.media);
    if (!url || !pageId || seen.has(pageId)) throw invalidResponse("第 " + (index + 1) + " 张图片");
    seen.add(pageId);
    return { pageId, index, url };
  });
  return {
    sourceId, chapterId, revision, pages: images,
    accessScope: [client.route, client.quality, client.session.startedAt].join(":"),
  };
}

async function isFavorite(client, sourceId) {
  const row = await loadComic(client, sourceId);
  if (typeof row.isFavourite !== "boolean") throw invalidResponse("收藏状态");
  return row.isFavourite;
}

async function actionOptions(request, context) {
  if (request.actionId !== "addFavorite") throw pluginError("NOT_FOUND", "未知的哔咔操作。", false);
  const client = await clientFor(context.signal);
  const applied = await isFavorite(client, comicId(asObject(request.input)));
  if (applied) return { applied, options: [] };
  return { applied, options: [{ id: "all", title: "哔咔收藏" }], selected: "all" };
}

async function setFavorite(client, sourceId, wanted) {
  // The POST toggles membership. Re-read before changing it, including on a user retry.
  if (await isFavorite(client, sourceId) !== wanted) {
    const data = await api(client, "comics/" + sourceId + "/favourite", "POST");
    if (data.action !== (wanted ? "favourite" : "un_favourite")) {
      throw pluginError("PLUGIN_ERROR", "哔咔收藏状态有变，请刷新收藏列表后确认。", false);
    }
  }
  return { ok: true, message: wanted ? "已加入哔咔收藏" : "已移出哔咔收藏" };
}

async function invokeAction(request, context) {
  const input = asObject(request.input);
  switch (request.actionId) {
    case "login":
      return login(input, context.signal);
    case "logout":
      await inkleaf.host.kv.delete({ key: SESSION_KEY }, context.signal);
      await inkleaf.host.cookie.clear(context.signal);
      return { ok: true, message: "已退出哔咔登录" };
    case "addFavorite":
    case "removeFavorite":
      return setFavorite(await clientFor(context.signal), comicId(input), request.actionId === "addFavorite");
    default:
      throw pluginError("NOT_FOUND", "未知的哔咔操作。", false);
  }
}

inkleaf.register({
  describe, checkSession, search, browse, detail, chapters, pages, invokeAction, actionOptions,
});
